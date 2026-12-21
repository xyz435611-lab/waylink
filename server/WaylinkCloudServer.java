package server;

import chatapp.EmailService;
import chatapp.JwtUtil;
import chatapp.SecurityUtil;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

public final class WaylinkCloudServer extends WebSocketServer {

    private static final int MAX_WS_FRAME_CHARS = 36 * 1024 * 1024;
    private static final int MAX_TEXT_FRAME_CHARS = 128 * 1024;
    private static final int MAX_AVATAR_B64_CHARS = 4 * 1024 * 1024 + 128;
    private static final int MAX_POOL_SIZE = 10;
    private static final int MAX_OTP_ATTEMPTS = 5;
    private static final Set<String> ALLOWED_MEDIA_TYPES = Set.of("IMAGE", "AUDIO", "VIDEO", "FILE");
    private static final Set<String> BLOCKED_EXTENSIONS = Set.of(
        ".exe", ".bat", ".cmd", ".ps1", ".vbs", ".vbe", ".js", ".jse", ".wsf", ".wsh",
        ".msi", ".msp", ".scr", ".com", ".pif", ".lnk", ".hta", ".jar", ".reg", ".dll", ".cpl"
    );

    private record Principal(long userId, String email, long sessionId, String deviceId) {}

    private static final class ProtocolException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        ProtocolException(String msg) { super(msg); }
    }

    /** Sliding-window per-key rate limiter for auth/OTP/message flood protection. */
    private static final class RateLimiter {
        private final ConcurrentHashMap<String, Deque<Long>> buckets = new ConcurrentHashMap<>();

        boolean allow(String key, int maxHits, long windowMs) {
            long now = System.currentTimeMillis();
            if (buckets.size() > 10000) {
                buckets.entrySet().removeIf(e -> {
                    Deque<Long> d = e.getValue();
                    synchronized (d) {
                        while (!d.isEmpty() && now - d.peekFirst() > windowMs) d.pollFirst();
                        return d.isEmpty();
                    }
                });
            }
            Deque<Long> q = buckets.computeIfAbsent(key, k -> new ArrayDeque<>());
            synchronized (q) {
                while (!q.isEmpty() && now - q.peekFirst() > windowMs) {
                    q.pollFirst();
                }
                if (q.size() >= maxHits) {
                    return false;
                }
                q.addLast(now);
                return true;
            }
        }
    }

    private final Map<String, WebSocket> onlineByEmail = new ConcurrentHashMap<>();
    private final Map<WebSocket, String> emailBySocket = new ConcurrentHashMap<>();
    private final Map<WebSocket, Principal> principalBySocket = new ConcurrentHashMap<>();
    private final Map<Long, WebSocket> socketBySessionId = new ConcurrentHashMap<>();
    private final Map<WebSocket, Long> sessionIdBySocket = new ConcurrentHashMap<>();

    private final RateLimiter authLimiter = new RateLimiter();
    private final RateLimiter otpLimiter = new RateLimiter();
    private final RateLimiter resendLimiter = new RateLimiter();
    private final RateLimiter frameLimiter = new RateLimiter();

    private final ArrayBlockingQueue<Connection> connPool = new ArrayBlockingQueue<>(MAX_POOL_SIZE);

    private String jdbcUrl;
    private String dbUser;
    private String dbPass;
    private byte[] jwtSecretKey;

    public WaylinkCloudServer(int port) {
        super(new InetSocketAddress("0.0.0.0", port));
        setReuseAddr(true);
    }

    public static void main(String[] args) {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8887"));
        WaylinkCloudServer server = new WaylinkCloudServer(port);
        try {
            server.initDatabase();
        } catch (Exception e) {
            System.err.println("[waylink-cloud] FATAL startup failure: " + e.getMessage());
            System.exit(1);
            return;
        }
        server.start();
        System.out.println("[waylink-cloud] Listening on 0.0.0.0:" + port);
    }

    private void initDatabase() throws Exception {
        Class.forName("org.postgresql.Driver");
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
            String query = uri.getQuery() != null ? "?" + uri.getQuery() : "?sslmode=require";
            jdbcUrl = "jdbc:postgresql://" + uri.getHost() + ":" + pgPort + uri.getPath() + query;
        } else {
            String host = System.getenv().getOrDefault("WAYLINK_DB_HOST", "localhost");
            String port = System.getenv().getOrDefault("WAYLINK_DB_PORT", "5432");
            String db = System.getenv().getOrDefault("WAYLINK_DB_NAME", "waylink");
            dbUser = System.getenv().getOrDefault("WAYLINK_DB_USER", "waylink");
            dbPass = System.getenv("WAYLINK_DB_PASS");
            if (dbPass == null || dbPass.isBlank()) {
                throw new IllegalStateException("DATABASE_URL or WAYLINK_DB_PASS must be configured.");
            }
            boolean isLocal = "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "::1".equals(host);
            String sslMode = System.getenv().getOrDefault("WAYLINK_DB_SSLMODE", isLocal ? "prefer" : "require");
            jdbcUrl = "jdbc:postgresql://" + host + ":" + port + "/" + db + "?sslmode=" + sslMode;
        }

        try (Connection conn = borrowConn(); Statement st = conn.createStatement()) {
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
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS avatar_b64 TEXT DEFAULT ''");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS two_factor_enabled BOOLEAN DEFAULT TRUE");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS hide_phone BOOLEAN DEFAULT FALSE");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS session_ttl_days INT DEFAULT 30");
            st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS verification_attempts INT DEFAULT 0");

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
            st.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_messages_msg_id_unique ON messages (msg_id) WHERE msg_id <> ''");
            st.execute("CREATE INDEX IF NOT EXISTS idx_messages_pair ON messages (sender_email, recipient_email, id)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_messages_recipient ON messages (recipient_email, id)");

            // Add foreign keys safely if existing rows permit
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
        initJwtSecret();
        System.out.println("[waylink-cloud] PostgreSQL connected and initialized.");
    }

    private Connection createRawConnection() throws SQLException {
        Properties props = new Properties();
        props.setProperty("user", dbUser);
        props.setProperty("password", dbPass);
        props.setProperty("connectTimeout", "5");
        props.setProperty("socketTimeout", "15");
        return DriverManager.getConnection(jdbcUrl, props);
    }

    private Connection borrowConn() throws SQLException {
        Connection pooled = connPool.poll();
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

    private Connection wrapPooled(Connection raw) {
        return (Connection) java.lang.reflect.Proxy.newProxyInstance(
            Connection.class.getClassLoader(),
            new Class<?>[]{Connection.class},
            (proxy, method, args) -> {
                if ("close".equals(method.getName())) {
                    try {
                        if (!raw.isClosed()) {
                            if (!raw.getAutoCommit()) raw.setAutoCommit(true);
                            if (connPool.offer(raw)) return null;
                        }
                    } catch (SQLException ignored) {}
                    raw.close();
                    return null;
                }
                return method.invoke(raw, args);
            }
        );
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {}

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
        unbindSocket(conn, true);
    }

    private void unbindSocket(WebSocket conn, boolean broadcastPresence) {
        if (conn == null) return;
        principalBySocket.remove(conn);
        Long sid = sessionIdBySocket.remove(conn);
        if (sid != null) {
            socketBySessionId.remove(sid, conn);
        }
        String email = emailBySocket.remove(conn);
        if (email != null) {
            onlineByEmail.remove(email, conn);
            if (broadcastPresence) {
                broadcastOnlineList();
            }
        }
    }

    @Override
    public void onMessage(WebSocket conn, String message) {
        if (conn == null || message == null) return;
        if (message.length() > MAX_WS_FRAME_CHARS) {
            conn.close(1009, "Message too large");
            return;
        }
        String ip = extractIp(conn);
        if (!frameLimiter.allow("ws:" + ip, 150, 10_000L)) {
            return;
        }

        String[] parts = message.split("\\|", 12);
        String cmd = parts[0];

        boolean allowsLargeFrame = "MEDIA".equals(cmd)
            || ("REQ".equals(cmd) && parts.length >= 3 && ("REGISTER".equals(parts[2]) || "UPDATE_PROFILE".equals(parts[2])));
        if (!allowsLargeFrame && message.length() > MAX_TEXT_FRAME_CHARS) {
            if ("REQ".equals(cmd) && parts.length >= 2) {
                sendErr(conn, parts[1], "Request payload too large");
            }
            return;
        }

        try {
            if ("AUTH".equals(cmd)) {
                handleAuth(conn, parts);
            } else if ("GET_ONLINE".equals(cmd)) {
                Principal p = principalBySocket.get(conn);
                if (p == null) return;
                sendFilteredOnlineList(conn, p.email());
            } else if ("MSG".equals(cmd) && parts.length == 6) {
                Principal p = principalBySocket.get(conn);
                if (p == null) return;
                String claimedFrom = parts[1].trim().toLowerCase();
                if (!p.email().equals(claimedFrom)) return;
                String to = parts[2].trim().toLowerCase();
                if (to.isEmpty() || to.length() > 255) return;
                if (isBlockedBetween(to, p.email())) return;
                long epoch = parseLong(parts[3], System.currentTimeMillis());
                String msgId = sanitizeId(parts[4], 64);
                String body = decStrict(parts[5], 32768);
                WebSocket target = onlineByEmail.get(to);
                String initialStatus = (target != null && target.isOpen()) ? "DELIVERED" : "SENT";
                if (!saveTextMessage(msgId, p.email(), to, body, epoch, initialStatus)) {
                    return;
                }
                if (target != null && target.isOpen()) {
                    target.send("MSG|" + p.email() + "|" + to + "|" + epoch + "|" + msgId + "|" + enc(body));
                    if (conn.isOpen()) conn.send("MSG_STATUS|" + to + "|" + p.email() + "|" + msgId + "|DELIVERED");
                }
            } else if ("MSG_STATUS".equals(cmd) && parts.length == 5) {
                Principal p = principalBySocket.get(conn);
                if (p == null) return;
                String claimedReader = parts[1].trim().toLowerCase();
                if (!p.email().equals(claimedReader)) return;
                String toSender = parts[2].trim().toLowerCase();
                String msgId = sanitizeId(parts[3], 64);
                String status = parts[4].trim().toUpperCase();
                if (!"DELIVERED".equals(status) && !"READ".equals(status)) return;
                if (updateMessageStatusForRecipient(msgId, p.email(), status)) {
                    WebSocket target = onlineByEmail.get(toSender);
                    if (target != null && target.isOpen()) {
                        target.send("MSG_STATUS|" + p.email() + "|" + toSender + "|" + msgId + "|" + status);
                    }
                }
            } else if ("PRIVATE_MSG".equals(cmd) && parts.length == 6) {
                Principal p = principalBySocket.get(conn);
                if (p == null) return;
                String claimedFrom = parts[1].trim().toLowerCase();
                if (!p.email().equals(claimedFrom)) return;
                String to = parts[2].trim().toLowerCase();
                if (isBlockedBetween(to, p.email())) return;
                long epoch = parseLong(parts[3], System.currentTimeMillis());
                String msgId = sanitizeId(parts[4], 64);
                String body = decStrict(parts[5], 32768);
                WebSocket target = onlineByEmail.get(to);
                if (target != null && target.isOpen()) {
                    target.send("PRIVATE_MSG|" + p.email() + "|" + to + "|" + epoch + "|" + msgId + "|" + enc(body));
                }
            } else if ("PRIVATE_SEEN".equals(cmd) && parts.length == 4) {
                Principal p = principalBySocket.get(conn);
                if (p == null) return;
                if (!p.email().equals(parts[1].trim().toLowerCase())) return;
                String to = parts[2].trim().toLowerCase();
                String msgId = sanitizeId(parts[3], 64);
                WebSocket target = onlineByEmail.get(to);
                if (target != null && target.isOpen()) {
                    target.send("PRIVATE_SEEN|" + p.email() + "|" + to + "|" + msgId);
                }
            } else if ("GROUP_MSG".equals(cmd) && parts.length == 7) {
                Principal p = principalBySocket.get(conn);
                if (p == null) return;
                String groupId = sanitizeId(parts[1], 64);
                if (!p.email().equals(parts[2].trim().toLowerCase())) return;
                if (!isGroupMember(groupId, p.email())) return;
                String fromName = decStrict(parts[3], 256);
                long epoch = parseLong(parts[4], System.currentTimeMillis());
                String msgId = sanitizeId(parts[5], 64);
                String body = decStrict(parts[6], 32768);
                if (!saveTextMessage(msgId, p.email(), "group:" + groupId, body, epoch, "DELIVERED")) {
                    return;
                }
                String outbound = "GROUP_MSG|" + groupId + "|" + p.email() + "|" + enc(fromName) + "|" + epoch + "|" + msgId + "|" + enc(body);
                for (String member : getGroupMembers(groupId)) {
                    if (!member.equalsIgnoreCase(p.email())) {
                        WebSocket target = onlineByEmail.get(member.toLowerCase());
                        if (target != null && target.isOpen()) target.send(outbound);
                    }
                }
            } else if ("MEDIA".equals(cmd) && parts.length == 9) {
                Principal p = principalBySocket.get(conn);
                if (p == null) return;
                if (!p.email().equals(parts[1].trim().toLowerCase())) return;
                String to = parts[2].trim().toLowerCase();
                long epoch = parseLong(parts[3], System.currentTimeMillis());
                String msgId = sanitizeId(parts[4], 64);
                String mediaType = parts[5].trim().toUpperCase();
                if (!ALLOWED_MEDIA_TYPES.contains(mediaType)) return;
                String fileName = sanitizeMediaFilename(decStrict(parts[6], 512));
                if (fileName == null) return;
                String b64Data = parts[8];
                if (b64Data == null || b64Data.length() > 35 * 1024 * 1024) return;
                byte[] decodedData = Base64.getDecoder().decode(b64Data);
                if (decodedData.length > 26 * 1024 * 1024) return;
                String serverSize = formatByteSize(decodedData.length);

                if (to.startsWith("group:")) {
                    String gid = sanitizeId(to.substring("group:".length()), 64);
                    if (!isGroupMember(gid, p.email())) return;
                    if (!saveMediaMeta(msgId, p.email(), to, mediaType, fileName, serverSize, epoch)) return;
                    String outbound = "MEDIA|" + p.email() + "|" + to + "|" + epoch + "|" + msgId + "|" + mediaType + "|" + enc(fileName) + "|" + serverSize + "|" + b64Data;
                    for (String member : getGroupMembers(gid)) {
                        if (!member.equalsIgnoreCase(p.email())) {
                            WebSocket target = onlineByEmail.get(member.toLowerCase());
                            if (target != null && target.isOpen()) target.send(outbound);
                        }
                    }
                } else {
                    if (isBlockedBetween(to, p.email())) return;
                    if (!saveMediaMeta(msgId, p.email(), to, mediaType, fileName, serverSize, epoch)) return;
                    String outbound = "MEDIA|" + p.email() + "|" + to + "|" + epoch + "|" + msgId + "|" + mediaType + "|" + enc(fileName) + "|" + serverSize + "|" + b64Data;
                    WebSocket target = onlineByEmail.get(to);
                    if (target != null && target.isOpen()) {
                        target.send(outbound);
                        if (conn.isOpen()) conn.send("MSG_STATUS|" + to + "|" + p.email() + "|" + msgId + "|DELIVERED");
                    }
                }
            } else if ("TYPING".equals(cmd) && parts.length == 4) {
                Principal p = principalBySocket.get(conn);
                if (p == null) return;
                if (!p.email().equals(parts[1].trim().toLowerCase())) return;
                String to = parts[2].trim().toLowerCase();
                if (isBlockedBetween(to, p.email())) return;
                boolean typing = Boolean.parseBoolean(parts[3]);
                WebSocket target = onlineByEmail.get(to);
                if (target != null && target.isOpen()) {
                    target.send("TYPING|" + p.email() + "|" + to + "|" + typing);
                }
            } else if ("PIN_MSG".equals(cmd) && parts.length == 4) {
                Principal p = principalBySocket.get(conn);
                if (p == null) return;
                if (!p.email().equals(parts[1].trim().toLowerCase())) return;
                String to = parts[2].trim().toLowerCase();
                String preview = decStrict(parts[3], 2048);
                String outbound = "PIN_MSG|" + p.email() + "|" + to + "|" + enc(preview);
                if (to.startsWith("group:")) {
                    String gid = sanitizeId(to.substring("group:".length()), 64);
                    if (!isGroupMember(gid, p.email())) return;
                    for (String member : getGroupMembers(gid)) {
                        WebSocket target = onlineByEmail.get(member.toLowerCase());
                        if (target != null && target.isOpen()) target.send(outbound);
                    }
                } else {
                    if (isBlockedBetween(to, p.email())) return;
                    WebSocket target = onlineByEmail.get(to);
                    if (target != null && target.isOpen()) target.send(outbound);
                }
            } else if ("REQ".equals(cmd) && parts.length >= 3) {
                handleRpc(conn, parts);
            }
        } catch (ProtocolException pe) {
            if ("REQ".equals(cmd) && parts.length >= 2) {
                sendErr(conn, parts[1], "Malformed request");
            }
        } catch (Exception e) {
            System.err.println("[waylink-cloud] Frame error: " + e.getClass().getSimpleName());
        }
    }

    private void handleAuth(WebSocket conn, String[] parts) {
        if (parts.length < 3 || parts[2] == null || parts[2].isBlank()) {
            if (conn.isOpen()) conn.send("SESSION_REVOKED|unauthorized");
            return;
        }
        String claimedEmail = parts[1].trim().toLowerCase();
        String rawJwt = parts[2].trim();
        JwtUtil.Claims strictClaims = verifyActiveSessionJwt(rawJwt, false);
        if (strictClaims == null) {
            JwtUtil.Claims sessionClaims = verifyActiveSessionJwt(rawJwt, true);
            if (sessionClaims == null) {
                if (conn.isOpen()) conn.send("SESSION_REVOKED|expired");
            } else {
                if (conn.isOpen()) conn.send("JWT_REFRESH_REQUIRED");
            }
            return;
        }

        long uid = parseLong(strictClaims.sub(), -1L);
        long sid = parseLong(strictClaims.sid(), -1L);
        String dbEmail = lookupVerifiedEmail(uid);
        if (dbEmail == null || (!claimedEmail.isEmpty() && !claimedEmail.equals(dbEmail))) {
            if (conn.isOpen()) conn.send("SESSION_REVOKED|unauthorized");
            return;
        }

        bindPrincipal(conn, new Principal(uid, dbEmail, sid, strictClaims.deviceId()));
        broadcastOnlineList();
    }

    private void bindPrincipal(WebSocket conn, Principal p) {
        principalBySocket.put(conn, p);
        onlineByEmail.put(p.email(), conn);
        emailBySocket.put(conn, p.email());
        socketBySessionId.put(p.sessionId(), conn);
        sessionIdBySocket.put(conn, p.sessionId());
    }

    private String lookupVerifiedEmail(long userId) {
        if (userId <= 0) return null;
        try (Connection c = borrowConn();
             PreparedStatement ps = c.prepareStatement("SELECT email FROM users WHERE id = ? AND verified = TRUE")) {
            ps.setLong(1, userId);
            ResultSet rs = ps.executeQuery();
            return rs.next() ? rs.getString(1).trim().toLowerCase() : null;
        } catch (SQLException e) {
            return null;
        }
    }

    private void handleRpc(WebSocket conn, String[] parts) {
        String reqId = sanitizeId(parts[1], 32);
        String action = parts[2];
        String ip = extractIp(conn);
        try {
            switch (action) {
                case "LOGIN" -> {
                    requireMinArgs(parts, 5);
                    String email = decStrict(parts[3], 255).trim().toLowerCase();
                    String pass = decStrict(parts[4], SecurityUtil.MAX_PASSWORD_LENGTH);
                    String deviceId = parts.length > 5 ? decStrict(parts[5], 255).trim() : "";
                    String deviceName = parts.length > 6 ? decStrict(parts[6], 255).trim() : "Desktop";
                    if (deviceId.isEmpty()) deviceId = "DEVICE-" + UUID.randomUUID();
                    if (!authLimiter.allow("login-ip:" + ip, 12, 300_000L)
                        || !authLimiter.allow("login-acct:" + email, 10, 300_000L)) {
                        sendErr(conn, reqId, "Too many login attempts. Please wait a few minutes.");
                        return;
                    }
                    try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement("SELECT * FROM users WHERE email = ?")) {
                        ps.setString(1, email);
                        ResultSet rs = ps.executeQuery();
                        if (!rs.next() || !SecurityUtil.verifyPassword(pass, rs.getString("password_hash"))) {
                            sendErr(conn, reqId, "Username or Password invalid");
                            return;
                        }
                        long userId = rs.getLong("id");
                        String storedHash = rs.getString("password_hash");
                        if (SecurityUtil.needsRehash(storedHash)) {
                            String upgraded = SecurityUtil.hashPassword(pass);
                            try (PreparedStatement uh = c.prepareStatement("UPDATE users SET password_hash = ? WHERE id = ?")) {
                                uh.setString(1, upgraded);
                                uh.setLong(2, userId);
                                uh.executeUpdate();
                            }
                        }

                        int ttlDays = rs.getInt("session_ttl_days");
                        if (ttlDays <= 0) ttlDays = 30;
                        boolean verified = rs.getBoolean("verified");
                        boolean twoFactor = rs.getBoolean("two_factor_enabled");
                        String username = rs.getString("username");
                        String serialized = serializeUser(rs, true);
                        boolean needsCode = !verified || twoFactor;
                        if (needsCode && verified && twoFactor && parts.length > 7 && !parts[7].isBlank()) {
                            String existingJwt = decStrict(parts[7], JwtUtil.MAX_JWT_LENGTH).trim();
                            JwtUtil.Claims existing = verifyActiveSessionJwt(existingJwt, false);
                            if (existing != null
                                && parseLong(existing.sub(), -1L) == userId
                                && deviceId.equals(existing.deviceId())) {
                                needsCode = false;
                            }
                        }
                        if (needsCode) {
                            String code = SecurityUtil.generateVerificationCode();
                            String codeHash = SecurityUtil.hashToken(code);
                            Timestamp exp = Timestamp.from(Instant.now().plusSeconds(600));
                            try (PreparedStatement upd = c.prepareStatement(
                                "UPDATE users SET verification_code_hash = ?, verification_expires_at = ?, verification_attempts = 0 WHERE id = ?")) {
                                upd.setString(1, codeHash);
                                upd.setTimestamp(2, exp);
                                upd.setLong(3, userId);
                                upd.executeUpdate();
                            }
                            EmailService.sendVerificationEmail(email, username, code);
                            sendOk(conn, reqId, "true|" + serialized);
                        } else {
                            String issued = issueOrUpdateSession(conn, c, userId, email, ttlDays, deviceId, deviceName);
                            sendOk(conn, reqId, "false|" + serialized + "|" + issued);
                        }
                    }
                }
                case "REGISTER" -> {
                    requireMinArgs(parts, 9);
                    if (!authLimiter.allow("reg-ip:" + ip, 6, 600_000L)) {
                        sendErr(conn, reqId, "Too many registration attempts. Please try again later.");
                        return;
                    }
                    String email = decStrict(parts[3], 255).trim().toLowerCase();
                    String pass = decStrict(parts[4], SecurityUtil.MAX_PASSWORD_LENGTH);
                    String username = decStrict(parts[5], 100).trim().toLowerCase();
                    if (!username.startsWith("@")) username = "@" + username;
                    String phone = decStrict(parts[6], 50).trim();
                    String country = decStrict(parts[7], 100).trim();
                    String bio = decStrict(parts[8], 500).trim();
                    String avatarB64 = parts.length > 9 ? parts[9] : "";
                    if (avatarB64.length() > MAX_AVATAR_B64_CHARS) {
                        sendErr(conn, reqId, "Avatar exceeds size limit.");
                        return;
                    }
                    if (!email.contains("@") || email.length() < 5) {
                        sendErr(conn, reqId, "Username or Password invalid");
                        return;
                    }
                    String strengthErr = SecurityUtil.validatePasswordStrength(pass);
                    if (strengthErr != null) {
                        sendErr(conn, reqId, "Username or Password invalid");
                        return;
                    }

                    String code = SecurityUtil.generateVerificationCode();
                    String codeHash = SecurityUtil.hashToken(code);
                    Timestamp exp = Timestamp.from(Instant.now().plusSeconds(600));
                    String passHash = SecurityUtil.hashPassword(pass);

                    try (Connection c = borrowConn()) {
                        c.setAutoCommit(false);
                        try {
                            try (PreparedStatement chk = c.prepareStatement(
                                "SELECT email FROM users WHERE (email = ? OR username = ?) AND verified = TRUE")) {
                                chk.setString(1, email);
                                chk.setString(2, username);
                                if (chk.executeQuery().next()) {
                                    c.rollback();
                                    sendErr(conn, reqId, "Username or Password invalid");
                                    return;
                                }
                            }
                            try (PreparedStatement del = c.prepareStatement(
                                "DELETE FROM users WHERE (email = ? OR username = ?) AND verified = FALSE")) {
                                del.setString(1, email);
                                del.setString(2, username);
                                del.executeUpdate();
                            }
                            String first = username.replace("@", "");
                            if (!first.isEmpty()) first = Character.toUpperCase(first.charAt(0)) + first.substring(1);

                            try (PreparedStatement ins = c.prepareStatement("""
                                INSERT INTO users (email, password_hash, first_name, last_name, phone, username, country, bio, avatar_b64, avatar_color, verified, two_factor_enabled, hide_phone, verification_code_hash, verification_expires_at, verification_attempts)
                                VALUES (?, ?, ?, '', ?, ?, ?, ?, ?, '#6415D5', FALSE, TRUE, FALSE, ?, ?, 0)
                            """)) {
                                ins.setString(1, email);
                                ins.setString(2, passHash);
                                ins.setString(3, first);
                                ins.setString(4, phone);
                                ins.setString(5, username);
                                ins.setString(6, country);
                                ins.setString(7, bio);
                                ins.setString(8, avatarB64);
                                ins.setString(9, codeHash);
                                ins.setTimestamp(10, exp);
                                ins.executeUpdate();
                            }
                            c.commit();
                        } catch (Exception ex) {
                            c.rollback();
                            throw ex;
                        } finally {
                            c.setAutoCommit(true);
                        }
                    }
                    EmailService.sendVerificationEmail(email, username, code);
                    try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement("SELECT * FROM users WHERE email = ?")) {
                        ps.setString(1, email);
                        ResultSet rs = ps.executeQuery();
                        if (rs.next()) sendOk(conn, reqId, serializeUser(rs, true));
                    }
                }
                case "VERIFY" -> {
                    requireMinArgs(parts, 5);
                    String email = decStrict(parts[3], 255).trim().toLowerCase();
                    String code = decStrict(parts[4], 16).trim();
                    String deviceId = parts.length > 5 ? decStrict(parts[5], 255).trim() : "";
                    String deviceName = parts.length > 6 ? decStrict(parts[6], 255).trim() : "Desktop";
                    if (deviceId.isEmpty()) deviceId = "DEVICE-" + UUID.randomUUID();
                    if (!otpLimiter.allow("otp-ip:" + ip, 10, 600_000L)
                        || !otpLimiter.allow("otp-acct:" + email, 8, 600_000L)) {
                        sendErr(conn, reqId, "Too many verification attempts. Please request a new code.");
                        return;
                    }
                    String codeHash = SecurityUtil.hashToken(code);
                    try (Connection c = borrowConn()) {
                        long userId = -1L;
                        int ttlDays = 30;
                        // Atomic one-time verification code consumption
                        try (PreparedStatement upd = c.prepareStatement("""
                            UPDATE users
                            SET verified = TRUE,
                                verification_code_hash = NULL,
                                verification_expires_at = NULL,
                                verification_attempts = 0
                            WHERE email = ?
                              AND verification_code_hash = ?
                              AND verification_expires_at > CURRENT_TIMESTAMP
                              AND verification_attempts < ?
                            RETURNING id, session_ttl_days
                        """)) {
                            upd.setString(1, email);
                            upd.setString(2, codeHash);
                            upd.setInt(3, MAX_OTP_ATTEMPTS);
                            ResultSet rs = upd.executeQuery();
                            if (rs.next()) {
                                userId = rs.getLong("id");
                                ttlDays = rs.getInt("session_ttl_days");
                                if (ttlDays <= 0) ttlDays = 30;
                            }
                        }

                        if (userId <= 0) {
                            // Increment failure counter & invalidate challenge if threshold reached
                            try (PreparedStatement failUpd = c.prepareStatement("""
                                UPDATE users
                                SET verification_attempts = verification_attempts + 1,
                                    verification_code_hash = CASE WHEN verification_attempts + 1 >= ? THEN NULL ELSE verification_code_hash END
                                WHERE email = ?
                            """)) {
                                failUpd.setInt(1, MAX_OTP_ATTEMPTS);
                                failUpd.setString(2, email);
                                failUpd.executeUpdate();
                            }
                            sendErr(conn, reqId, "Invalid or expired verification code.");
                            return;
                        }

                        String issued = issueOrUpdateSession(conn, c, userId, email, ttlDays, deviceId, deviceName);
                        try (PreparedStatement ps2 = c.prepareStatement("SELECT * FROM users WHERE id = ?")) {
                            ps2.setLong(1, userId);
                            ResultSet rs2 = ps2.executeQuery();
                            String serialized = rs2.next() ? serializeUser(rs2, true) : "";
                            sendOk(conn, reqId, "VERIFIED|" + issued + "|" + serialized);
                        }
                    }
                }
                case "RESUME" -> {
                    requireMinArgs(parts, 6);
                    String accessJwt = decStrict(parts[3], JwtUtil.MAX_JWT_LENGTH).trim();
                    String refreshToken = decStrict(parts[4], 256).trim();
                    String deviceId = decStrict(parts[5], 255).trim();
                    String deviceName = parts.length > 6 ? decStrict(parts[6], 255).trim() : "Desktop";
                    long nowSec = Instant.now().getEpochSecond();
                    JwtUtil.Claims claims = JwtUtil.verifyAndParse(jwtSecretKey, accessJwt, true, nowSec);
                    if (claims == null || refreshToken.isEmpty() || deviceId.isEmpty() || !deviceId.equals(claims.deviceId())) {
                        sendErr(conn, reqId, "SESSION_EXPIRED");
                        return;
                    }
                    long sid = parseLong(claims.sid(), -1L);
                    long uid = parseLong(claims.sub(), -1L);
                    if (sid <= 0 || uid <= 0) {
                        sendErr(conn, reqId, "SESSION_EXPIRED");
                        return;
                    }
                    String incomingHash = SecurityUtil.hashToken(refreshToken);
                    String newRefresh = SecurityUtil.generateToken();
                    String newRefreshHash = SecurityUtil.hashToken(newRefresh);
                    try (Connection c = borrowConn()) {
                        Timestamp expiresAt = null;
                        try (PreparedStatement upd = c.prepareStatement("""
                            UPDATE user_sessions
                            SET refresh_token_hash = ?,
                                ip_address = ?,
                                device_name = CASE WHEN ? <> '' THEN ? ELSE device_name END,
                                last_active_at = CURRENT_TIMESTAMP
                            WHERE id = ?
                              AND user_id = ?
                              AND device_id = ?
                              AND revoked = FALSE
                              AND expires_at > CURRENT_TIMESTAMP
                              AND refresh_token_hash = ?
                            RETURNING expires_at
                        """)) {
                            upd.setString(1, newRefreshHash);
                            upd.setString(2, ip);
                            upd.setString(3, deviceName);
                            upd.setString(4, deviceName);
                            upd.setLong(5, sid);
                            upd.setLong(6, uid);
                            upd.setString(7, deviceId);
                            upd.setString(8, incomingHash);
                            ResultSet rs = upd.executeQuery();
                            if (rs.next()) {
                                expiresAt = rs.getTimestamp(1);
                            }
                        }

                        if (expiresAt == null) {
                            try (PreparedStatement rev = c.prepareStatement(
                                "UPDATE user_sessions SET revoked = TRUE WHERE id = ? AND user_id = ?")) {
                                rev.setLong(1, sid);
                                rev.setLong(2, uid);
                                rev.executeUpdate();
                            }
                            sendErr(conn, reqId, "SESSION_EXPIRED");
                            return;
                        }

                        try (PreparedStatement ups = c.prepareStatement("SELECT * FROM users WHERE id = ? AND verified = TRUE")) {
                            ups.setLong(1, uid);
                            ResultSet urs = ups.executeQuery();
                            if (!urs.next()) {
                                sendErr(conn, reqId, "SESSION_EXPIRED");
                                return;
                            }
                            String dbEmail = urs.getString("email").trim().toLowerCase();
                            int ttlDays = urs.getInt("session_ttl_days");
                            if (ttlDays <= 0) ttlDays = 30;
                            String newJwt = JwtUtil.createAccessToken(jwtSecretKey, String.valueOf(uid), String.valueOf(sid), deviceId, nowSec);
                            bindPrincipal(conn, new Principal(uid, dbEmail, sid, deviceId));
                            String serialized = serializeUser(urs, true);
                            sendOk(conn, reqId, enc(newJwt) + "|" + enc(newRefresh) + "|" + sid + "|" + expiresAt.getTime() + "|" + ttlDays + "|" + serialized);
                        }
                    }
                }
                case "REFRESH_JWT" -> {
                    requireMinArgs(parts, 6);
                    String accessJwt = decStrict(parts[3], JwtUtil.MAX_JWT_LENGTH).trim();
                    String refreshToken = decStrict(parts[4], 256).trim();
                    String deviceId = decStrict(parts[5], 255).trim();
                    long nowSec = Instant.now().getEpochSecond();
                    JwtUtil.Claims claims = JwtUtil.verifyAndParse(jwtSecretKey, accessJwt, true, nowSec);
                    if (claims == null || refreshToken.isEmpty() || deviceId.isEmpty() || !deviceId.equals(claims.deviceId())) {
                        sendErr(conn, reqId, "SESSION_EXPIRED");
                        return;
                    }
                    long sid = parseLong(claims.sid(), -1L);
                    long uid = parseLong(claims.sub(), -1L);
                    if (sid <= 0 || uid <= 0) {
                        sendErr(conn, reqId, "SESSION_EXPIRED");
                        return;
                    }
                    String incomingHash = SecurityUtil.hashToken(refreshToken);
                    String newRefresh = SecurityUtil.generateToken();
                    String newRefreshHash = SecurityUtil.hashToken(newRefresh);
                    try (Connection c = borrowConn()) {
                        Timestamp expiresAt = null;
                        try (PreparedStatement upd = c.prepareStatement("""
                            UPDATE user_sessions
                            SET refresh_token_hash = ?,
                                ip_address = ?,
                                last_active_at = CURRENT_TIMESTAMP
                            WHERE id = ?
                              AND user_id = ?
                              AND device_id = ?
                              AND revoked = FALSE
                              AND expires_at > CURRENT_TIMESTAMP
                              AND refresh_token_hash = ?
                            RETURNING expires_at
                        """)) {
                            upd.setString(1, newRefreshHash);
                            upd.setString(2, ip);
                            upd.setLong(3, sid);
                            upd.setLong(4, uid);
                            upd.setString(5, deviceId);
                            upd.setString(6, incomingHash);
                            ResultSet rs = upd.executeQuery();
                            if (rs.next()) {
                                expiresAt = rs.getTimestamp(1);
                            }
                        }
                        if (expiresAt == null) {
                            try (PreparedStatement rev = c.prepareStatement(
                                "UPDATE user_sessions SET revoked = TRUE WHERE id = ? AND user_id = ?")) {
                                rev.setLong(1, sid);
                                rev.setLong(2, uid);
                                rev.executeUpdate();
                            }
                            sendErr(conn, reqId, "SESSION_EXPIRED");
                            return;
                        }
                        String dbEmail = lookupVerifiedEmail(uid);
                        if (dbEmail == null) {
                            sendErr(conn, reqId, "SESSION_EXPIRED");
                            return;
                        }
                        String newJwt = JwtUtil.createAccessToken(jwtSecretKey, String.valueOf(uid), String.valueOf(sid), deviceId, nowSec);
                        bindPrincipal(conn, new Principal(uid, dbEmail, sid, deviceId));
                        sendOk(conn, reqId, enc(newJwt) + "|" + enc(newRefresh) + "|" + expiresAt.getTime());
                    }
                }
                case "RESEND" -> {
                    requireMinArgs(parts, 4);
                    String email = decStrict(parts[3], 255).trim().toLowerCase();
                    if (!resendLimiter.allow("resend-acct:" + email, 1, 60_000L)
                        || !resendLimiter.allow("resend-ip:" + ip, 5, 3600_000L)) {
                        sendErr(conn, reqId, "Please wait before requesting another code.");
                        return;
                    }
                    String code = SecurityUtil.generateVerificationCode();
                    String codeHash = SecurityUtil.hashToken(code);
                    Timestamp exp = Timestamp.from(Instant.now().plusSeconds(600));
                    String username = null;
                    try (Connection c = borrowConn();
                         PreparedStatement upd = c.prepareStatement(
                             "UPDATE users SET verification_code_hash = ?, verification_expires_at = ?, verification_attempts = 0 WHERE email = ? RETURNING username")) {
                        upd.setString(1, codeHash);
                        upd.setTimestamp(2, exp);
                        upd.setString(3, email);
                        ResultSet rs = upd.executeQuery();
                        if (rs.next()) username = rs.getString("username");
                    }
                    if (username != null) {
                        EmailService.sendVerificationEmail(email, username, code);
                    }
                    sendOk(conn, reqId, "SENT");
                }
                case "LOGOUT" -> {
                    Principal p = principalBySocket.get(conn);
                    if (p != null) {
                        try (Connection c = borrowConn();
                             PreparedStatement ps = c.prepareStatement("UPDATE user_sessions SET revoked = TRUE WHERE id = ? AND user_id = ?")) {
                            ps.setLong(1, p.sessionId());
                            ps.setLong(2, p.userId());
                            ps.executeUpdate();
                        }
                        unbindSocket(conn, true);
                    } else if (parts.length > 3 && !parts[3].isBlank()) {
                        String arg = decStrict(parts[3], JwtUtil.MAX_JWT_LENGTH).trim();
                        JwtUtil.Claims claims = verifyActiveSessionJwt(arg, true);
                        if (claims != null) {
                            long sid = parseLong(claims.sid(), -1L);
                            long uid = parseLong(claims.sub(), -1L);
                            try (Connection c = borrowConn();
                                 PreparedStatement ps = c.prepareStatement("UPDATE user_sessions SET revoked = TRUE WHERE id = ? AND user_id = ?")) {
                                ps.setLong(1, sid);
                                ps.setLong(2, uid);
                                ps.executeUpdate();
                            }
                            WebSocket bound = socketBySessionId.remove(sid);
                            if (bound != null) unbindSocket(bound, true);
                        }
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "LIST_SESSIONS" -> {
                    Principal p = requirePrincipal(conn);
                    int ttlDays = 30;
                    StringBuilder sb = new StringBuilder();
                    try (Connection c = borrowConn()) {
                        try (PreparedStatement ups = c.prepareStatement("SELECT session_ttl_days FROM users WHERE id = ?")) {
                            ups.setLong(1, p.userId());
                            ResultSet urs = ups.executeQuery();
                            if (urs.next() && urs.getInt(1) > 0) ttlDays = urs.getInt(1);
                        }
                        try (PreparedStatement ps = c.prepareStatement("""
                            SELECT id, device_id, device_name, ip_address, created_at, last_active_at, expires_at
                            FROM user_sessions
                            WHERE user_id = ? AND revoked = FALSE AND expires_at > CURRENT_TIMESTAMP
                            ORDER BY last_active_at DESC NULLS LAST, id DESC
                        """)) {
                            ps.setLong(1, p.userId());
                            ResultSet rs = ps.executeQuery();
                            while (rs.next()) {
                                long sid = rs.getLong("id");
                                if (sb.length() > 0) sb.append(";");
                                Timestamp ca = rs.getTimestamp("created_at");
                                Timestamp la = rs.getTimestamp("last_active_at");
                                Timestamp ea = rs.getTimestamp("expires_at");
                                sb.append(sid).append(",")
                                  .append(enc(rs.getString("device_id"))).append(",")
                                  .append(enc(rs.getString("device_name"))).append(",")
                                  .append(enc(rs.getString("ip_address"))).append(",")
                                  .append(ca != null ? ca.getTime() : 0L).append(",")
                                  .append(la != null ? la.getTime() : 0L).append(",")
                                  .append(ea != null ? ea.getTime() : 0L).append(",")
                                  .append(sid == p.sessionId());
                            }
                        }
                    }
                    sendOk(conn, reqId, ttlDays + "|" + sb);
                }
                case "REVOKE_SESSION" -> {
                    Principal p = requirePrincipal(conn);
                    requireMinArgs(parts, 5);
                    long targetSid = parseLong(decStrict(parts[4], 32).trim(), -1L);
                    if (targetSid <= 0) {
                        sendErr(conn, reqId, "Invalid session");
                        return;
                    }
                    try (Connection c = borrowConn();
                         PreparedStatement ps = c.prepareStatement("UPDATE user_sessions SET revoked = TRUE WHERE id = ? AND user_id = ?")) {
                        ps.setLong(1, targetSid);
                        ps.setLong(2, p.userId());
                        ps.executeUpdate();
                    }
                    notifyRevokedSocket(targetSid);
                    sendOk(conn, reqId, "OK");
                }
                case "REVOKE_OTHER_SESSIONS" -> {
                    Principal p = requirePrincipal(conn);
                    List<Long> revokedIds = new ArrayList<>();
                    try (Connection c = borrowConn();
                         PreparedStatement ps = c.prepareStatement(
                             "UPDATE user_sessions SET revoked = TRUE WHERE user_id = ? AND id <> ? AND revoked = FALSE RETURNING id")) {
                        ps.setLong(1, p.userId());
                        ps.setLong(2, p.sessionId());
                        ResultSet rs = ps.executeQuery();
                        while (rs.next()) revokedIds.add(rs.getLong(1));
                    }
                    for (Long rid : revokedIds) notifyRevokedSocket(rid);
                    sendOk(conn, reqId, String.valueOf(revokedIds.size()));
                }
                case "SET_SESSION_TTL" -> {
                    Principal p = requirePrincipal(conn);
                    requireMinArgs(parts, 5);
                    int days = (int) Math.max(1, Math.min(365, parseLong(decStrict(parts[4], 16).trim(), 30)));
                    Timestamp newExp = Timestamp.from(Instant.now().plusSeconds(days * 86400L));
                    try (Connection c = borrowConn()) {
                        c.setAutoCommit(false);
                        try {
                            try (PreparedStatement u1 = c.prepareStatement("UPDATE users SET session_ttl_days = ? WHERE id = ?")) {
                                u1.setInt(1, days);
                                u1.setLong(2, p.userId());
                                u1.executeUpdate();
                            }
                            try (PreparedStatement u2 = c.prepareStatement(
                                "UPDATE user_sessions SET expires_at = ?, last_active_at = CURRENT_TIMESTAMP WHERE id = ? AND user_id = ? AND revoked = FALSE")) {
                                u2.setTimestamp(1, newExp);
                                u2.setLong(2, p.sessionId());
                                u2.setLong(3, p.userId());
                                u2.executeUpdate();
                            }
                            c.commit();
                        } catch (Exception ex) {
                            c.rollback();
                            throw ex;
                        } finally {
                            c.setAutoCommit(true);
                        }
                    }
                    sendOk(conn, reqId, newExp.getTime() + "|" + days);
                }
                case "FIND_USER" -> {
                    Principal p = requirePrincipal(conn);
                    requireMinArgs(parts, 4);
                    String q = decStrict(parts[3], 255).trim().toLowerCase();
                    if (q.isEmpty()) {
                        sendErr(conn, reqId, "NOT_FOUND");
                        return;
                    }
                    String uq = q.startsWith("@") ? q : "@" + q;
                    try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement(
                        "SELECT * FROM users WHERE (email = ? OR username = ?) AND email <> ? AND verified = TRUE")) {
                        ps.setString(1, q);
                        ps.setString(2, uq);
                        ps.setString(3, p.email());
                        ResultSet rs = ps.executeQuery();
                        if (rs.next()) sendOk(conn, reqId, serializeUser(rs, false));
                        else sendErr(conn, reqId, "NOT_FOUND");
                    }
                }
                case "ADD_CONTACT" -> {
                    Principal p = requirePrincipal(conn);
                    requireMinArgs(parts, 5);
                    String target = decStrict(parts[4], 255).trim().toLowerCase();
                    if (target.isEmpty() || target.equals(p.email())) {
                        sendErr(conn, reqId, "Invalid contact");
                        return;
                    }
                    try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO user_contacts (owner_email, contact_email) VALUES (?, ?) ON CONFLICT DO NOTHING")) {
                        ps.setString(1, p.email());
                        ps.setString(2, target);
                        ps.executeUpdate();
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "REMOVE_CONTACT" -> {
                    Principal p = requirePrincipal(conn);
                    requireMinArgs(parts, 5);
                    String target = decStrict(parts[4], 255).trim().toLowerCase();
                    try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM user_contacts WHERE owner_email = ? AND contact_email = ?")) {
                        ps.setString(1, p.email());
                        ps.setString(2, target);
                        ps.executeUpdate();
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "LOAD_CONTACTS" -> {
                    Principal p = requirePrincipal(conn);
                    StringBuilder sb = new StringBuilder();
                    try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement("""
                        SELECT u.*,
                               EXISTS(SELECT 1 FROM blocked_users bu WHERE LOWER(bu.owner_email) = ? AND LOWER(bu.blocked_email) = LOWER(u.email)) AS is_blocked
                        FROM users u INNER JOIN user_contacts uc ON LOWER(u.email) = LOWER(uc.contact_email)
                        WHERE LOWER(uc.owner_email) = ? ORDER BY u.first_name, u.username
                    """)) {
                        ps.setString(1, p.email());
                        ps.setString(2, p.email());
                        ResultSet rs = ps.executeQuery();
                        while (rs.next()) {
                            if (sb.length() > 0) sb.append(";");
                            sb.append(serializeUser(rs, false)).append(",").append(rs.getBoolean("is_blocked"));
                        }
                    }
                    sendOk(conn, reqId, sb.toString());
                }
                case "LOAD_MESSAGES" -> {
                    Principal p = requirePrincipal(conn);
                    requireMinArgs(parts, 5);
                    String peer = decStrict(parts[4], 255).trim().toLowerCase();
                    StringBuilder sb = new StringBuilder();
                    try (Connection c = borrowConn()) {
                        PreparedStatement ps;
                        if (peer.startsWith("group:")) {
                            String gid = sanitizeId(peer.substring("group:".length()), 64);
                            if (!isGroupMember(gid, p.email())) {
                                sendErr(conn, reqId, "FORBIDDEN");
                                return;
                            }
                            ps = c.prepareStatement("""
                                SELECT msg_id, sender_email, body, sent_epoch, status, media_type, media_name, media_size
                                FROM (
                                    SELECT id, msg_id, sender_email, body, sent_epoch, status, media_type, media_name, media_size
                                    FROM messages WHERE recipient_email = ? ORDER BY id DESC LIMIT 500
                                ) sub ORDER BY id ASC
                            """);
                            ps.setString(1, "group:" + gid);
                        } else {
                            ps = c.prepareStatement("""
                                SELECT msg_id, sender_email, body, sent_epoch, status, media_type, media_name, media_size
                                FROM (
                                    SELECT id, msg_id, sender_email, body, sent_epoch, status, media_type, media_name, media_size
                                    FROM messages
                                    WHERE (sender_email = ? AND recipient_email = ?) OR (sender_email = ? AND recipient_email = ?)
                                    ORDER BY id DESC LIMIT 500
                                ) sub ORDER BY id ASC
                            """);
                            ps.setString(1, p.email());
                            ps.setString(2, peer);
                            ps.setString(3, peer);
                            ps.setString(4, p.email());
                        }
                        ResultSet rs = ps.executeQuery();
                        while (rs.next()) {
                            if (sb.length() > 0) sb.append(";");
                            sb.append(enc(rs.getString("msg_id"))).append(",")
                              .append(enc(rs.getString("sender_email"))).append(",")
                              .append(enc(rs.getString("body"))).append(",")
                              .append(rs.getLong("sent_epoch")).append(",")
                              .append(enc(rs.getString("status"))).append(",")
                              .append(enc(rs.getString("media_type"))).append(",")
                              .append(enc(rs.getString("media_name"))).append(",")
                              .append(enc(rs.getString("media_size")));
                        }
                        ps.close();
                    }
                    sendOk(conn, reqId, sb.toString());
                }
                case "UPDATE_PROFILE" -> {
                    Principal p = requirePrincipal(conn);
                    requireMinArgs(parts, 10);
                    String first = decStrict(parts[4], 100);
                    String last = decStrict(parts[5], 100);
                    String phone = decStrict(parts[6], 50);
                    String username = decStrict(parts[7], 100).trim().toLowerCase();
                    if (!username.isEmpty() && !username.startsWith("@")) username = "@" + username;
                    String country = decStrict(parts[8], 100);
                    String bio = decStrict(parts[9], 500);
                    String avatarB64 = parts.length > 10 ? parts[10] : "";
                    if (avatarB64.length() > MAX_AVATAR_B64_CHARS) {
                        sendErr(conn, reqId, "Avatar exceeds size limit.");
                        return;
                    }
                    try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement("""
                        UPDATE users SET first_name = ?, last_name = ?, phone = ?, username = ?, country = ?, bio = ?, avatar_b64 = ?
                        WHERE id = ?
                    """)) {
                        ps.setString(1, first);
                        ps.setString(2, last);
                        ps.setString(3, phone);
                        ps.setString(4, username);
                        ps.setString(5, country);
                        ps.setString(6, bio);
                        ps.setString(7, avatarB64);
                        ps.setLong(8, p.userId());
                        ps.executeUpdate();
                    }
                    String broadcastFrame = "PROFILE_UPDATE|" + p.email() + "|" + enc(first) + "|" + enc(last)
                        + "|" + enc(username) + "|" + enc(bio) + "|" + avatarB64;
                    for (Map.Entry<String, WebSocket> entry : onlineByEmail.entrySet()) {
                        WebSocket ws = entry.getValue();
                        if (ws != conn && ws.isOpen() && sharesPresence(p.email(), entry.getKey())) {
                            ws.send(broadcastFrame);
                        }
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "UPDATE_PRIVACY" -> {
                    Principal p = requirePrincipal(conn);
                    requireMinArgs(parts, 6);
                    boolean twoFa = Boolean.parseBoolean(parts[4]);
                    boolean hidePhone = Boolean.parseBoolean(parts[5]);
                    try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement(
                        "UPDATE users SET two_factor_enabled = ?, hide_phone = ? WHERE id = ?")) {
                        ps.setBoolean(1, twoFa);
                        ps.setBoolean(2, hidePhone);
                        ps.setLong(3, p.userId());
                        ps.executeUpdate();
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "BLOCK_USER" -> {
                    Principal p = requirePrincipal(conn);
                    requireMinArgs(parts, 5);
                    String target = decStrict(parts[4], 255).trim().toLowerCase();
                    if (target.isEmpty() || target.equals(p.email())) {
                        sendErr(conn, reqId, "Invalid target");
                        return;
                    }
                    try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO blocked_users (owner_email, blocked_email) VALUES (?, ?) ON CONFLICT DO NOTHING")) {
                        ps.setString(1, p.email());
                        ps.setString(2, target);
                        ps.executeUpdate();
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "UNBLOCK_USER" -> {
                    Principal p = requirePrincipal(conn);
                    requireMinArgs(parts, 5);
                    String target = decStrict(parts[4], 255).trim().toLowerCase();
                    try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM blocked_users WHERE owner_email = ? AND blocked_email = ?")) {
                        ps.setString(1, p.email());
                        ps.setString(2, target);
                        ps.executeUpdate();
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "LOAD_BLOCKED" -> {
                    Principal p = requirePrincipal(conn);
                    StringBuilder sb = new StringBuilder();
                    try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement("""
                        SELECT u.* FROM users u INNER JOIN blocked_users bu ON LOWER(u.email) = LOWER(bu.blocked_email)
                        WHERE LOWER(bu.owner_email) = ?
                    """)) {
                        ps.setString(1, p.email());
                        ResultSet rs = ps.executeQuery();
                        while (rs.next()) {
                            if (sb.length() > 0) sb.append(";");
                            sb.append(serializeUser(rs, false));
                        }
                    }
                    sendOk(conn, reqId, sb.toString());
                }
                case "CREATE_GROUP" -> {
                    Principal p = requirePrincipal(conn);
                    requireMinArgs(parts, 6);
                    String name = decStrict(parts[4], 150).trim();
                    if (name.isEmpty()) {
                        sendErr(conn, reqId, "Group name required");
                        return;
                    }
                    String[] members = decStrict(parts[5], 8192).split(",");
                    String gid = UUID.randomUUID().toString();
                    try (Connection c = borrowConn()) {
                        c.setAutoCommit(false);
                        try {
                            try (PreparedStatement ps = c.prepareStatement(
                                "INSERT INTO chat_groups (id, name, created_by) VALUES (?, ?, ?)")) {
                                ps.setString(1, gid);
                                ps.setString(2, name);
                                ps.setString(3, p.email());
                                ps.executeUpdate();
                            }
                            try (PreparedStatement pm = c.prepareStatement(
                                "INSERT INTO group_members (group_id, member_email, role) VALUES (?, ?, ?) ON CONFLICT DO NOTHING")) {
                                pm.setString(1, gid);
                                pm.setString(2, p.email());
                                pm.setString(3, "OWNER");
                                pm.executeUpdate();
                                for (String m : members) {
                                    String mem = m.trim().toLowerCase();
                                    if (!mem.isEmpty() && !mem.equals(p.email())) {
                                        pm.setString(1, gid);
                                        pm.setString(2, mem);
                                        pm.setString(3, "MEMBER");
                                        pm.executeUpdate();
                                    }
                                }
                            }
                            c.commit();
                        } catch (Exception ex) {
                            c.rollback();
                            throw ex;
                        } finally {
                            c.setAutoCommit(true);
                        }
                    }
                    sendOk(conn, reqId, gid);
                }
                case "ADD_GROUP_MEMBER" -> {
                    Principal p = requirePrincipal(conn);
                    requireMinArgs(parts, 5);
                    String gid = sanitizeId(decStrict(parts[3], 64).trim(), 64);
                    String member = decStrict(parts[4], 255).trim().toLowerCase();
                    if (!isGroupAdminOrOwner(gid, p.email())) {
                        sendErr(conn, reqId, "FORBIDDEN");
                        return;
                    }
                    try (Connection c = borrowConn(); PreparedStatement pm = c.prepareStatement(
                        "INSERT INTO group_members (group_id, member_email, role) VALUES (?, ?, 'MEMBER') ON CONFLICT DO NOTHING")) {
                        pm.setString(1, gid);
                        pm.setString(2, member);
                        pm.executeUpdate();
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "LEAVE_GROUP" -> {
                    Principal p = requirePrincipal(conn);
                    requireMinArgs(parts, 4);
                    String gid = sanitizeId(decStrict(parts[3], 64).trim(), 64);
                    try (Connection c = borrowConn(); PreparedStatement pm = c.prepareStatement(
                        "DELETE FROM group_members WHERE group_id = ? AND LOWER(member_email) = ?")) {
                        pm.setString(1, gid);
                        pm.setString(2, p.email());
                        pm.executeUpdate();
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "LOAD_GROUPS" -> {
                    Principal p = requirePrincipal(conn);
                    StringBuilder sb = new StringBuilder();
                    try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement("""
                        SELECT g.id, g.name FROM chat_groups g
                        INNER JOIN group_members gm ON g.id = gm.group_id
                        WHERE LOWER(gm.member_email) = ?
                    """)) {
                        ps.setString(1, p.email());
                        ResultSet rs = ps.executeQuery();
                        while (rs.next()) {
                            String gid = rs.getString("id");
                            String gname = rs.getString("name");
                            List<String> mems = getGroupMembers(gid);
                            if (sb.length() > 0) sb.append(";");
                            sb.append(enc(gid)).append(",").append(enc(gname)).append(",").append(enc(String.join(",", mems)));
                        }
                    }
                    sendOk(conn, reqId, sb.toString());
                }
                default -> sendErr(conn, reqId, "Unsupported action");
            }
        } catch (ProtocolException pe) {
            if ("UNAUTHORIZED".equals(pe.getMessage())) {
                sendErr(conn, reqId, "UNAUTHORIZED");
            } else {
                sendErr(conn, reqId, "Invalid request");
            }
        } catch (Exception e) {
            String errRef = UUID.randomUUID().toString().substring(0, 8);
            System.err.println("[waylink-cloud] RPC " + action + " failed [" + errRef + "]: " + e.getClass().getSimpleName());
            sendErr(conn, reqId, "Server error (" + errRef + ")");
        }
    }

    private Principal requirePrincipal(WebSocket conn) {
        Principal p = principalBySocket.get(conn);
        if (p == null) {
            throw new ProtocolException("UNAUTHORIZED");
        }
        return p;
    }

    private static void requireMinArgs(String[] parts, int min) {
        if (parts == null || parts.length < min) {
            throw new ProtocolException("Missing arguments");
        }
    }

    private void initJwtSecret() throws Exception {
        String envSecret = System.getenv("WAYLINK_JWT_SECRET");
        if (envSecret != null && !envSecret.isBlank()) {
            byte[] keyBytes = envSecret.trim().getBytes(StandardCharsets.UTF_8);
            if (keyBytes.length < JwtUtil.MIN_KEY_BYTES) {
                throw new IllegalStateException("WAYLINK_JWT_SECRET must be at least 32 bytes.");
            }
            jwtSecretKey = keyBytes;
            return;
        }
        try (Connection c = borrowConn()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT secret_b64 FROM server_secrets WHERE key_name = 'jwt_hs256'")) {
                ResultSet rs = ps.executeQuery();
                if (rs.next()) {
                    byte[] loaded = Base64.getDecoder().decode(rs.getString(1));
                    if (loaded.length >= JwtUtil.MIN_KEY_BYTES) {
                        jwtSecretKey = loaded;
                        return;
                    }
                }
            }
            byte[] generated = new byte[32];
            new SecureRandom().nextBytes(generated);
            String b64 = Base64.getEncoder().encodeToString(generated);
            try (PreparedStatement ins = c.prepareStatement(
                "INSERT INTO server_secrets (key_name, secret_b64) VALUES ('jwt_hs256', ?) ON CONFLICT (key_name) DO NOTHING")) {
                ins.setString(1, b64);
                ins.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT secret_b64 FROM server_secrets WHERE key_name = 'jwt_hs256'")) {
                ResultSet rs = ps.executeQuery();
                if (rs.next()) {
                    byte[] loaded = Base64.getDecoder().decode(rs.getString(1));
                    if (loaded.length >= JwtUtil.MIN_KEY_BYTES) {
                        jwtSecretKey = loaded;
                        return;
                    }
                }
            }
        }
        throw new IllegalStateException("Unable to initialize persistent JWT signing key.");
    }

    private String extractIp(WebSocket conn) {
        try {
            if (conn != null && conn.getRemoteSocketAddress() != null && conn.getRemoteSocketAddress().getAddress() != null) {
                return conn.getRemoteSocketAddress().getAddress().getHostAddress();
            }
        } catch (Exception ignored) {}
        return "0.0.0.0";
    }

    private String issueOrUpdateSession(WebSocket conn, Connection c, long userId, String email,
                                        int ttlDays, String rawDeviceId, String rawDeviceName) throws SQLException {
        String deviceId = (rawDeviceId == null || rawDeviceId.isBlank()) ? "DEVICE-" + UUID.randomUUID() : rawDeviceId;
        String deviceName = (rawDeviceName == null || rawDeviceName.isBlank()) ? "Desktop Client" : rawDeviceName;
        String refreshToken = SecurityUtil.generateToken();
        String refreshHash = SecurityUtil.hashToken(refreshToken);
        String ip = extractIp(conn);
        int days = Math.max(1, Math.min(365, ttlDays));
        Timestamp expiresAt = Timestamp.from(Instant.now().plusSeconds(days * 86400L));

        long sessionId;
        try (PreparedStatement ps = c.prepareStatement("""
            INSERT INTO user_sessions (user_id, device_id, refresh_token_hash, ip_address, device_name, created_at, last_active_at, expires_at, revoked)
            VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?, FALSE)
            ON CONFLICT (user_id, device_id) DO UPDATE SET
                refresh_token_hash = EXCLUDED.refresh_token_hash,
                ip_address = EXCLUDED.ip_address,
                device_name = EXCLUDED.device_name,
                last_active_at = CURRENT_TIMESTAMP,
                expires_at = EXCLUDED.expires_at,
                revoked = FALSE
            RETURNING id
        """)) {
            ps.setLong(1, userId);
            ps.setString(2, deviceId);
            ps.setString(3, refreshHash);
            ps.setString(4, ip);
            ps.setString(5, deviceName);
            ps.setTimestamp(6, expiresAt);
            ResultSet rs = ps.executeQuery();
            rs.next();
            sessionId = rs.getLong(1);
        }

        long nowSec = Instant.now().getEpochSecond();
        String accessJwt = JwtUtil.createAccessToken(jwtSecretKey, String.valueOf(userId), String.valueOf(sessionId), deviceId, nowSec);
        bindPrincipal(conn, new Principal(userId, email.toLowerCase(), sessionId, deviceId));
        return enc(accessJwt) + "|" + enc(refreshToken) + "|" + sessionId + "|" + expiresAt.getTime() + "|" + days;
    }

    private JwtUtil.Claims verifyActiveSessionJwt(String jwt, boolean allowExpired) {
        long nowSec = Instant.now().getEpochSecond();
        JwtUtil.Claims claims = JwtUtil.verifyAndParse(jwtSecretKey, jwt, allowExpired, nowSec);
        if (claims == null) return null;
        long sid = parseLong(claims.sid(), -1L);
        long uid = parseLong(claims.sub(), -1L);
        if (sid <= 0 || uid <= 0) return null;
        try (Connection c = borrowConn();
             PreparedStatement ps = c.prepareStatement(
                 "SELECT revoked, expires_at, device_id FROM user_sessions WHERE id = ? AND user_id = ?")) {
            ps.setLong(1, sid);
            ps.setLong(2, uid);
            ResultSet rs = ps.executeQuery();
            if (!rs.next()) return null;
            boolean revoked = rs.getBoolean("revoked");
            Timestamp exp = rs.getTimestamp("expires_at");
            String storedDevice = rs.getString("device_id");
            if (revoked || exp == null || !exp.toInstant().isAfter(Instant.now()) || !claims.deviceId().equals(storedDevice)) {
                if (!revoked && exp != null && !exp.toInstant().isAfter(Instant.now())) {
                    try (PreparedStatement rev = c.prepareStatement("UPDATE user_sessions SET revoked = TRUE WHERE id = ?")) {
                        rev.setLong(1, sid);
                        rev.executeUpdate();
                    }
                }
                return null;
            }
            return claims;
        } catch (SQLException e) {
            return null;
        }
    }

    private void notifyRevokedSocket(long sid) {
        WebSocket ws = socketBySessionId.remove(sid);
        if (ws != null) {
            unbindSocket(ws, true);
            if (ws.isOpen()) {
                ws.send("SESSION_REVOKED|" + sid);
            }
        }
    }

    /** Fail-closed: returns true on DB errors so blocked users cannot bypass blocks during outages. */
    private boolean isBlockedBetween(String owner, String sender) {
        try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement(
            "SELECT 1 FROM blocked_users WHERE LOWER(owner_email) = ? AND LOWER(blocked_email) = ?")) {
            ps.setString(1, owner.toLowerCase());
            ps.setString(2, sender.toLowerCase());
            return ps.executeQuery().next();
        } catch (SQLException e) {
            System.err.println("[waylink-cloud] Block check error (failing closed): " + e.getMessage());
            return true;
        }
    }

    private boolean isGroupMember(String groupId, String email) {
        try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement(
            "SELECT 1 FROM group_members WHERE group_id = ? AND LOWER(member_email) = ?")) {
            ps.setString(1, groupId);
            ps.setString(2, email.toLowerCase());
            return ps.executeQuery().next();
        } catch (SQLException e) {
            return false;
        }
    }

    private boolean isGroupAdminOrOwner(String groupId, String email) {
        try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement("""
            SELECT 1 FROM group_members gm
            JOIN chat_groups g ON g.id = gm.group_id
            WHERE gm.group_id = ?
              AND LOWER(gm.member_email) = ?
              AND (gm.role IN ('OWNER', 'ADMIN') OR LOWER(g.created_by) = ?)
        """)) {
            ps.setString(1, groupId);
            ps.setString(2, email.toLowerCase());
            ps.setString(3, email.toLowerCase());
            return ps.executeQuery().next();
        } catch (SQLException e) {
            return false;
        }
    }

    private List<String> getGroupMembers(String groupId) {
        List<String> list = new ArrayList<>();
        try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement(
            "SELECT member_email FROM group_members WHERE group_id = ?")) {
            ps.setString(1, groupId);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) list.add(rs.getString("member_email"));
        } catch (SQLException e) {
            System.err.println("[waylink-cloud] getGroupMembers error: " + e.getMessage());
        }
        return list;
    }

    private Set<String> getAuthorizedOnlineEmails(String viewerEmail) {
        Set<String> visible = new HashSet<>();
        try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement("""
            SELECT LOWER(contact_email) AS peer FROM user_contacts WHERE LOWER(owner_email) = ?
            UNION
            SELECT LOWER(owner_email) AS peer FROM user_contacts WHERE LOWER(contact_email) = ?
            UNION
            SELECT LOWER(gm2.member_email) AS peer
            FROM group_members gm1
            JOIN group_members gm2 ON gm1.group_id = gm2.group_id
            WHERE LOWER(gm1.member_email) = ?
        """)) {
            ps.setString(1, viewerEmail);
            ps.setString(2, viewerEmail);
            ps.setString(3, viewerEmail);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                String peer = rs.getString(1);
                if (peer != null && onlineByEmail.containsKey(peer) && !isBlockedBetween(peer, viewerEmail)) {
                    visible.add(peer);
                }
            }
        } catch (SQLException ignored) {}
        return visible;
    }

    private boolean sharesPresence(String a, String b) {
        if (a.equalsIgnoreCase(b)) return true;
        return getAuthorizedOnlineEmails(b).contains(a.toLowerCase());
    }

    private void sendFilteredOnlineList(WebSocket conn, String viewerEmail) {
        if (!conn.isOpen()) return;
        Set<String> visible = getAuthorizedOnlineEmails(viewerEmail);
        conn.send("ONLINE_LIST|" + String.join(",", visible));
    }

    private void broadcastOnlineList() {
        for (Map.Entry<WebSocket, Principal> entry : principalBySocket.entrySet()) {
            WebSocket ws = entry.getKey();
            if (ws.isOpen()) {
                sendFilteredOnlineList(ws, entry.getValue().email());
            }
        }
    }

    private String serializeUser(ResultSet rs, boolean isSelf) throws SQLException {
        boolean hidePhone = rs.getBoolean("hide_phone");
        String phone = (!isSelf && hidePhone) ? "Hidden" : rs.getString("phone");
        return String.join(",",
            enc(rs.getString("email")),
            enc(rs.getString("first_name")),
            enc(rs.getString("last_name")),
            enc(phone),
            enc(rs.getString("username")),
            enc(rs.getString("country")),
            enc(rs.getString("bio")),
            enc(rs.getString("avatar_color")),
            String.valueOf(rs.getBoolean("verified")),
            String.valueOf(rs.getBoolean("two_factor_enabled")),
            String.valueOf(hidePhone),
            rs.getString("avatar_b64") == null ? "" : rs.getString("avatar_b64")
        );
    }

    private boolean saveTextMessage(String msgId, String from, String to, String body, long epoch, String status) {
        try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement(
            "INSERT INTO messages (msg_id, sender_email, recipient_email, body, sent_epoch, status) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, msgId);
            ps.setString(2, from);
            ps.setString(3, to);
            ps.setString(4, body);
            ps.setLong(5, epoch);
            ps.setString(6, status);
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            System.err.println("[waylink-cloud] saveTextMessage failed: " + e.getMessage());
            return false;
        }
    }

    private boolean saveMediaMeta(String msgId, String from, String to, String mType, String mName, String mSize, long epoch) {
        try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement(
            "INSERT INTO messages (msg_id, sender_email, recipient_email, body, sent_epoch, status, media_type, media_name, media_size) VALUES (?, ?, ?, '', ?, 'DELIVERED', ?, ?, ?)")) {
            ps.setString(1, msgId);
            ps.setString(2, from);
            ps.setString(3, to);
            ps.setLong(4, epoch);
            ps.setString(5, mType);
            ps.setString(6, mName);
            ps.setString(7, mSize);
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            System.err.println("[waylink-cloud] saveMediaMeta failed: " + e.getMessage());
            return false;
        }
    }

    private boolean updateMessageStatusForRecipient(String msgId, String readerEmail, String status) {
        if (msgId == null || msgId.isBlank()) return false;
        try (Connection c = borrowConn(); PreparedStatement ps = c.prepareStatement("""
            UPDATE messages
            SET status = ?
            WHERE msg_id = ?
              AND LOWER(recipient_email) = ?
              AND status <> 'READ'
        """)) {
            ps.setString(1, status);
            ps.setString(2, msgId);
            ps.setString(3, readerEmail.toLowerCase());
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.err.println("[waylink-cloud] updateMessageStatus failed: " + e.getMessage());
            return false;
        }
    }

    private void sendOk(WebSocket conn, String reqId, String payload) {
        if (conn.isOpen()) conn.send("RES|" + reqId + "|OK|" + payload);
    }

    private void sendErr(WebSocket conn, String reqId, String msg) {
        if (conn.isOpen()) conn.send("RES|" + reqId + "|ERR|" + enc(msg));
    }

    private String enc(String s) {
        return Base64.getEncoder().encodeToString((s == null ? "" : s).getBytes(StandardCharsets.UTF_8));
    }

    private String decStrict(String b64, int maxDecodedBytes) {
        if (b64 == null || b64.isEmpty()) return "";
        if (b64.length() > (maxDecodedBytes * 4L / 3L) + 16) {
            throw new ProtocolException("Field too large");
        }
        try {
            byte[] raw = Base64.getDecoder().decode(b64);
            if (raw.length > maxDecodedBytes) {
                throw new ProtocolException("Decoded field too large");
            }
            return new String(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new ProtocolException("Invalid Base64");
        }
    }

    private static String sanitizeId(String raw, int maxLen) {
        if (raw == null) throw new ProtocolException("Missing identifier");
        String t = raw.trim();
        if (t.isEmpty() || t.length() > maxLen || !t.matches("^[a-zA-Z0-9._:-]+$")) {
            throw new ProtocolException("Invalid identifier");
        }
        return t;
    }

    private static String sanitizeMediaFilename(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String cleaned = raw.replace('\\', '/');
        int slash = cleaned.lastIndexOf('/');
        if (slash >= 0) cleaned = cleaned.substring(slash + 1);
        cleaned = cleaned.replaceAll("[\\p{Cntrl}]", "_").trim();
        while (cleaned.startsWith(".")) cleaned = cleaned.substring(1);
        if (cleaned.isEmpty() || cleaned.length() > 255) return null;
        String lower = cleaned.toLowerCase();
        for (String ext : BLOCKED_EXTENSIONS) {
            if (lower.endsWith(ext)) return null;
        }
        return cleaned;
    }

    private static String formatByteSize(int bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes / 1024) + " KB";
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private long parseLong(String s, long fallback) {
        try { return Long.parseLong(s); } catch (Exception e) { return fallback; }
    }

    @Override
    public void onError(WebSocket conn, Exception ex) {
        String ip = conn != null ? extractIp(conn) : "server";
        String type = ex != null ? ex.getClass().getSimpleName() : "UnknownError";
        System.err.println("[waylink-cloud] WebSocket error (" + ip + "): " + type);
    }

    @Override
    public void onStart() {
        System.out.println("[waylink-cloud] WebSocket server started.");
    }
}
