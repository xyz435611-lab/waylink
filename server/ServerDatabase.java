package server;

import chatapp.JwtUtil;

import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.*;
import java.util.Base64;
import java.util.Properties;
import java.util.concurrent.ArrayBlockingQueue;

/**
 * Manages PostgreSQL configuration, bounded connection pooling, schema migrations,
 * and persistent HS256 JWT signing key initialization.
 */
final class ServerDatabase {

    private static final int MAX_POOL_SIZE = 10;

    private final ArrayBlockingQueue<Connection> pool = new ArrayBlockingQueue<>(MAX_POOL_SIZE);
    private String jdbcUrl;
    private String dbUser;
    private String dbPass;
    private byte[] jwtSecretKey;

    void initialize() throws Exception {
        Class.forName("org.postgresql.Driver");
        configureConnectionDetails();
        runSchemaMigrations();
        jwtSecretKey = loadOrCreateJwtSecret();
        System.out.println("[waylink-cloud] PostgreSQL connected and initialized.");
    }

    byte[] jwtSecretKey() {
        return jwtSecretKey;
    }

    Connection borrow() throws SQLException {
        Connection pooled = pool.poll();
        if (pooled != null) {
            try {
                if (!pooled.isClosed() && pooled.isValid(2)) {
                    return wrapPooled(pooled);
                }
            } catch (SQLException ignored) {}
            try { pooled.close(); } catch (SQLException ignored) {}
        }
        return wrapPooled(createRawConnection());
    }

    private void configureConnectionDetails() throws Exception {
        String databaseUrl = System.getenv("DATABASE_URL");
        if (databaseUrl != null && !databaseUrl.isBlank()) {
            URI uri = new URI(databaseUrl.replaceFirst("^postgres://", "postgresql://"));
            String userInfo = uri.getUserInfo();
            if (userInfo != null && userInfo.contains(":")) {
                String[] creds = userInfo.split(":", 2);
                dbUser = creds[0];
                dbPass = creds[1];
            }
            int pgPort = uri.getPort() > 0 ? uri.getPort() : 5432;
            String defaultSsl = System.getenv().getOrDefault("WAYLINK_DB_SSLMODE",
                (System.getenv("PGSSLROOTCERT") != null && !System.getenv("PGSSLROOTCERT").isBlank()) ? "verify-full" : "require");
            String query = uri.getQuery() != null ? "?" + uri.getQuery() : "?sslmode=" + defaultSsl;
            jdbcUrl = "jdbc:postgresql://" + uri.getHost() + ":" + pgPort + uri.getPath() + query;
            return;
        }

        String host = System.getenv().getOrDefault("WAYLINK_DB_HOST", "localhost");
        String port = System.getenv().getOrDefault("WAYLINK_DB_PORT", "5432");
        String dbName = System.getenv().getOrDefault("WAYLINK_DB_NAME", "waylink");
        dbUser = System.getenv().getOrDefault("WAYLINK_DB_USER", "waylink");
        dbPass = System.getenv("WAYLINK_DB_PASS");
        if (dbPass == null || dbPass.isBlank()) {
            throw new IllegalStateException("DATABASE_URL or WAYLINK_DB_PASS must be configured.");
        }
        boolean isLocal = "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "::1".equals(host);
        String defaultSsl = isLocal ? "prefer"
            : ((System.getenv("PGSSLROOTCERT") != null && !System.getenv("PGSSLROOTCERT").isBlank()) ? "verify-full" : "require");
        String sslMode = System.getenv().getOrDefault("WAYLINK_DB_SSLMODE", defaultSsl);
        jdbcUrl = "jdbc:postgresql://" + host + ":" + port + "/" + dbName + "?sslmode=" + sslMode;
    }

    private Connection createRawConnection() throws SQLException {
        Properties props = new Properties();
        props.setProperty("user", dbUser);
        props.setProperty("password", dbPass);
        props.setProperty("connectTimeout", "5");
        props.setProperty("socketTimeout", "15");
        return DriverManager.getConnection(jdbcUrl, props);
    }

    private Connection wrapPooled(Connection raw) {
        return (Connection) Proxy.newProxyInstance(
            Connection.class.getClassLoader(),
            new Class<?>[]{Connection.class},
            (proxy, method, args) -> {
                if ("close".equals(method.getName())) {
                    try {
                        if (!raw.isClosed()) {
                            if (!raw.getAutoCommit()) raw.setAutoCommit(true);
                            if (pool.offer(raw)) return null;
                        }
                    } catch (SQLException ignored) {}
                    raw.close();
                    return null;
                }
                return method.invoke(raw, args);
            }
        );
    }

    private void runSchemaMigrations() throws SQLException {
        try (Connection conn = borrow(); Statement st = conn.createStatement()) {
            st.execute("""
                CREATE TABLE IF NOT EXISTS users (
                    id SERIAL PRIMARY KEY,
                    email VARCHAR(255) UNIQUE NOT NULL,
                    password_hash VARCHAR(256) NOT NULL,
                    first_name VARCHAR(100) DEFAULT '',
                    last_name VARCHAR(100) DEFAULT '',
                    phone VARCHAR(50) DEFAULT '',
                    username VARCHAR(100) UNIQUE,
                    country VARCHAR(100) DEFAULT '',
                    bio TEXT DEFAULT '',
                    avatar_b64 TEXT DEFAULT '',
                    avatar_color VARCHAR(16) DEFAULT '#6415D5',
                    verified BOOLEAN DEFAULT FALSE,
                    two_factor_enabled BOOLEAN DEFAULT TRUE,
                    hide_phone BOOLEAN DEFAULT FALSE,
                    verification_code_hash VARCHAR(128),
                    verification_expires_at TIMESTAMP,
                    verification_attempts INT DEFAULT 0,
                    session_ttl_days INT DEFAULT 30,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
            """);
            st.execute("ALTER TABLE users ALTER COLUMN password_hash TYPE VARCHAR(256)");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS avatar_b64 TEXT DEFAULT ''");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS two_factor_enabled BOOLEAN DEFAULT TRUE");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS hide_phone BOOLEAN DEFAULT FALSE");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS session_ttl_days INT DEFAULT 30");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS verification_attempts INT DEFAULT 0");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS reset_token_hash VARCHAR(128)");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS reset_token_expires_at TIMESTAMP");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS secret_chat_ttl_sec INT DEFAULT 300");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS verification_purpose VARCHAR(24) DEFAULT ''");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS login_challenge_hash VARCHAR(128)");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS login_challenge_expires_at TIMESTAMP");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS e2ee_public_key TEXT DEFAULT ''");

            st.execute("""
                CREATE TABLE IF NOT EXISTS user_sessions (
                    id BIGSERIAL PRIMARY KEY,
                    user_id BIGINT NOT NULL,
                    device_id VARCHAR(255) NOT NULL,
                    refresh_token_hash TEXT NOT NULL,
                    ip_address VARCHAR(45),
                    device_name VARCHAR(255),
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    last_active_at TIMESTAMP,
                    expires_at TIMESTAMP,
                    revoked BOOLEAN DEFAULT FALSE
                )
            """);
            st.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_user_sessions_user_device ON user_sessions (user_id, device_id)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_user_sessions_user_id ON user_sessions (user_id)");
            st.execute("ALTER TABLE user_sessions ADD COLUMN IF NOT EXISTS location VARCHAR(255) DEFAULT ''");

            st.execute("""
                CREATE TABLE IF NOT EXISTS server_secrets (
                    key_name VARCHAR(64) PRIMARY KEY,
                    secret_b64 TEXT NOT NULL
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS user_contacts (
                    owner_email VARCHAR(255) NOT NULL,
                    contact_email VARCHAR(255) NOT NULL,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    PRIMARY KEY (owner_email, contact_email)
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS blocked_users (
                    owner_email VARCHAR(255) NOT NULL,
                    blocked_email VARCHAR(255) NOT NULL,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    PRIMARY KEY (owner_email, blocked_email)
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS chat_groups (
                    id VARCHAR(64) PRIMARY KEY,
                    name VARCHAR(150) NOT NULL,
                    created_by VARCHAR(255) NOT NULL,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
            """);
            st.execute("""
                CREATE TABLE IF NOT EXISTS group_members (
                    group_id VARCHAR(64) NOT NULL,
                    member_email VARCHAR(255) NOT NULL,
                    role VARCHAR(20) DEFAULT 'MEMBER',
                    PRIMARY KEY (group_id, member_email)
                )
            """);
            st.execute("ALTER TABLE group_members ADD COLUMN IF NOT EXISTS role VARCHAR(20) DEFAULT 'MEMBER'");
            st.execute("""
                CREATE TABLE IF NOT EXISTS group_left_members (
                    group_id VARCHAR(64) NOT NULL,
                    member_email VARCHAR(255) NOT NULL,
                    left_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    PRIMARY KEY (group_id, member_email)
                )
            """);

            st.execute("""
                CREATE TABLE IF NOT EXISTS messages (
                    id SERIAL PRIMARY KEY,
                    msg_id VARCHAR(64) DEFAULT '',
                    sender_email VARCHAR(255) NOT NULL,
                    recipient_email VARCHAR(255) NOT NULL,
                    body TEXT NOT NULL,
                    sent_epoch BIGINT DEFAULT 0,
                    status VARCHAR(16) DEFAULT 'SENT',
                    media_type VARCHAR(20) DEFAULT '',
                    media_name VARCHAR(255) DEFAULT '',
                    media_size VARCHAR(50) DEFAULT '',
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
            """);
            st.execute("ALTER TABLE messages ADD COLUMN IF NOT EXISTS msg_id VARCHAR(64) DEFAULT ''");
            st.execute("ALTER TABLE messages ADD COLUMN IF NOT EXISTS status VARCHAR(16) DEFAULT 'SENT'");
            st.execute("ALTER TABLE messages ADD COLUMN IF NOT EXISTS edited BOOLEAN DEFAULT FALSE");
            st.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_messages_msg_id_unique ON messages (msg_id) WHERE msg_id <> ''");
            st.execute("CREATE INDEX IF NOT EXISTS idx_messages_pair ON messages (sender_email, recipient_email, id)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_messages_recipient ON messages (recipient_email, id)");

            st.execute("""
                CREATE TABLE IF NOT EXISTS call_history (
                    id BIGSERIAL PRIMARY KEY,
                    call_id VARCHAR(64) NOT NULL,
                    caller_email VARCHAR(255) NOT NULL,
                    callee_email VARCHAR(255) NOT NULL,
                    call_type VARCHAR(16) NOT NULL,
                    outcome VARCHAR(16) NOT NULL,
                    started_at BIGINT NOT NULL,
                    duration_sec INT DEFAULT 0,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
            """);
            st.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_call_history_call_id ON call_history (call_id)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_call_history_users ON call_history (caller_email, callee_email, started_at DESC)");
            st.execute("ALTER TABLE call_history ADD COLUMN IF NOT EXISTS caller_cleared BOOLEAN DEFAULT FALSE");
            st.execute("ALTER TABLE call_history ADD COLUMN IF NOT EXISTS callee_cleared BOOLEAN DEFAULT FALSE");

            st.execute("""
                CREATE TABLE IF NOT EXISTS secret_messages (
                    id BIGSERIAL PRIMARY KEY,
                    msg_id VARCHAR(64) NOT NULL,
                    sender_email VARCHAR(255) NOT NULL,
                    recipient_email VARCHAR(255) NOT NULL,
                    body TEXT NOT NULL,
                    sent_epoch BIGINT DEFAULT 0,
                    expires_at TIMESTAMP NOT NULL,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
            """);
            st.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_secret_messages_msg_id ON secret_messages (msg_id)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_secret_messages_pair ON secret_messages (sender_email, recipient_email, id)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_secret_messages_expires ON secret_messages (expires_at)");
            st.execute("ALTER TABLE secret_messages ADD COLUMN IF NOT EXISTS edited BOOLEAN DEFAULT FALSE");

            st.execute("""
                CREATE TABLE IF NOT EXISTS secret_chat_sessions (
                    pair_key VARCHAR(512) PRIMARY KEY,
                    user_a VARCHAR(255) NOT NULL,
                    user_b VARCHAR(255) NOT NULL,
                    active BOOLEAN DEFAULT FALSE,
                    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
            """);

            st.execute("""
                CREATE TABLE IF NOT EXISTS pending_media_queue (
                    id BIGSERIAL PRIMARY KEY,
                    msg_id VARCHAR(64) NOT NULL,
                    sender_email VARCHAR(255) NOT NULL,
                    recipient_email VARCHAR(255) NOT NULL,
                    chat_key VARCHAR(255) NOT NULL,
                    media_type VARCHAR(20) NOT NULL,
                    file_name VARCHAR(255) NOT NULL,
                    file_size VARCHAR(50) NOT NULL,
                    sent_epoch BIGINT NOT NULL,
                    is_private BOOLEAN DEFAULT FALSE,
                    encrypted_payload BYTEA NOT NULL,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
            """);
            st.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_pending_media_msg_recip ON pending_media_queue (msg_id, recipient_email)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_pending_media_recip ON pending_media_queue (recipient_email, id)");

            st.execute("""
                DO $$ BEGIN
                    ALTER TABLE user_sessions
                        ADD CONSTRAINT fk_user_sessions_user
                        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE NOT VALID;
                EXCEPTION WHEN duplicate_object THEN NULL; END $$;
            """);
            st.execute("""
                DO $$ BEGIN
                    ALTER TABLE group_members
                        ADD CONSTRAINT fk_group_members_group
                        FOREIGN KEY (group_id) REFERENCES chat_groups(id) ON DELETE CASCADE NOT VALID;
                EXCEPTION WHEN duplicate_object THEN NULL; END $$;
            """);
        }
    }

    private byte[] loadOrCreateJwtSecret() throws Exception {
        String envSecret = System.getenv("WAYLINK_JWT_SECRET");
        if (envSecret != null && !envSecret.isBlank()) {
            byte[] keyBytes = envSecret.trim().getBytes(StandardCharsets.UTF_8);
            if (keyBytes.length < JwtUtil.MIN_KEY_BYTES) {
                throw new IllegalStateException("WAYLINK_JWT_SECRET must be at least 32 bytes.");
            }
            return keyBytes;
        }

        if ("true".equalsIgnoreCase(System.getenv("WAYLINK_REQUIRE_ENV_JWT_SECRET"))) {
            throw new IllegalStateException("WAYLINK_JWT_SECRET environment variable is required when WAYLINK_REQUIRE_ENV_JWT_SECRET=true.");
        }
        System.err.println("[waylink-cloud] WARNING: WAYLINK_JWT_SECRET env var not set; using PostgreSQL server_secrets fallback. Set WAYLINK_JWT_SECRET in production.");
        try (Connection conn = borrow()) {
            byte[] existing = readStoredSecret(conn);
            if (existing != null) return existing;

            byte[] generated = new byte[32];
            new SecureRandom().nextBytes(generated);
            try (PreparedStatement ins = conn.prepareStatement(
                "INSERT INTO server_secrets (key_name, secret_b64) VALUES ('jwt_hs256', ?) ON CONFLICT (key_name) DO NOTHING")) {
                ins.setString(1, Base64.getEncoder().encodeToString(generated));
                ins.executeUpdate();
            }
            byte[] loaded = readStoredSecret(conn);
            if (loaded != null) return loaded;
        }
        throw new IllegalStateException("Unable to initialize persistent JWT signing key.");
    }

    private byte[] readStoredSecret(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT secret_b64 FROM server_secrets WHERE key_name = 'jwt_hs256'")) {
            ResultSet rs = ps.executeQuery();
            if (rs.next()) {
                byte[] decoded = Base64.getDecoder().decode(rs.getString(1));
                if (decoded.length >= JwtUtil.MIN_KEY_BYTES) return decoded;
            }
        }
        return null;
    }
}
