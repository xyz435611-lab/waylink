package chatapp;

import javafx.scene.paint.Color;

import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public class DatabaseManager {

    private static final String HOST = System.getenv().getOrDefault("WAYLINK_DB_HOST", "localhost");
    private static final String PORT = System.getenv().getOrDefault("WAYLINK_DB_PORT", "5432");
    private static final String DB_NAME = System.getenv().getOrDefault("WAYLINK_DB_NAME", "waylink");
    private static final String DB_USER = System.getenv().getOrDefault("WAYLINK_DB_USER", "postgres");
    private static final String DB_PASS = System.getenv().getOrDefault("WAYLINK_DB_PASS", "");

    private static boolean dbAvailable = false;

    public static boolean isDbAvailable() {
        return dbAvailable;
    }

    public static void init() {
        try {
            Class.forName("org.postgresql.Driver");
            ensureDatabaseExists();
            try (Connection conn = getConnection(); Statement st = conn.createStatement()) {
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
                        avatar_path TEXT DEFAULT '',
                        avatar_color VARCHAR(16) DEFAULT '#6415D5',
                        verified BOOLEAN DEFAULT FALSE,
                        verification_code_hash VARCHAR(128),
                        verification_expires_at TIMESTAMP,
                        created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                    )
                """);

                // Migrate columns if upgrading from an earlier schema
                st.execute("ALTER TABLE users ALTER COLUMN password_hash TYPE VARCHAR(256)");
                st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS country VARCHAR(100) DEFAULT ''");
                st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS avatar_path TEXT DEFAULT ''");
                st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS verified BOOLEAN DEFAULT FALSE");
                st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS verification_code_hash VARCHAR(128)");
                st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS verification_expires_at TIMESTAMP");
                st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS verification_attempts INT DEFAULT 0");

                // Remove any old seeded demo accounts so only real users exist
                st.execute("""
                    DELETE FROM users
                    WHERE email IN ('jacob@waylink.io', 'martha@waylink.io', 'alex@waylink.io', 'sophia@waylink.io')
                      AND verified = FALSE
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
                    CREATE TABLE IF NOT EXISTS messages (
                        id SERIAL PRIMARY KEY,
                        sender_email VARCHAR(255) NOT NULL,
                        recipient_email VARCHAR(255) NOT NULL,
                        body TEXT NOT NULL,
                        sent_time VARCHAR(32) DEFAULT '',
                        sent_epoch BIGINT DEFAULT 0,
                        created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                    )
                """);
                st.execute("ALTER TABLE messages ADD COLUMN IF NOT EXISTS sent_epoch BIGINT DEFAULT 0");
                st.execute("ALTER TABLE messages ADD COLUMN IF NOT EXISTS media_type VARCHAR(20) DEFAULT ''");
                st.execute("ALTER TABLE messages ADD COLUMN IF NOT EXISTS media_name VARCHAR(255) DEFAULT ''");
                st.execute("ALTER TABLE messages ADD COLUMN IF NOT EXISTS media_size VARCHAR(50) DEFAULT ''");
                st.execute("ALTER TABLE messages ADD COLUMN IF NOT EXISTS media_path TEXT DEFAULT ''");
                st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS verification_attempts INT DEFAULT 0");
                st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS session_ttl_days INT DEFAULT 30");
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
            }
            dbAvailable = true;
        } catch (Exception e) {
            dbAvailable = false;
            System.err.println("[waylink-db] PostgreSQL error: " + e.getMessage());
        }
    }

    private static void ensureDatabaseExists() throws SQLException {
        if (!DB_NAME.matches("^[a-zA-Z0-9_]{1,63}$")) {
            throw new SQLException("Invalid database identifier.");
        }
        String adminUrl = "jdbc:postgresql://" + HOST + ":" + PORT + "/postgres";
        try (Connection conn = DriverManager.getConnection(adminUrl, DB_USER, DB_PASS);
             PreparedStatement check = conn.prepareStatement("SELECT 1 FROM pg_database WHERE datname = ?")) {
            check.setString(1, DB_NAME);
            ResultSet rs = check.executeQuery();
            if (!rs.next()) {
                try (Statement st = conn.createStatement()) {
                    st.executeUpdate("CREATE DATABASE \"" + DB_NAME + "\"");
                }
            }
        }
    }

    public static Connection getConnection() throws SQLException {
        String url = "jdbc:postgresql://" + HOST + ":" + PORT + "/" + DB_NAME;
        return DriverManager.getConnection(url, DB_USER, DB_PASS);
    }

    public static Models.UserProfile registerUser(String email, String password, String username,
                                                  String phone, String country, String bio,
                                                  String avatarPath) throws Exception {
        if (!dbAvailable) {
            throw new IllegalStateException("PostgreSQL database is not connected.");
        }
        String normEmail = email.trim().toLowerCase();
        String normUsername = username.trim().startsWith("@") ? username.trim().toLowerCase() : "@" + username.trim().toLowerCase();

        String strengthErr = SecurityUtil.validatePasswordStrength(password);
        if (strengthErr != null) {
            throw new IllegalArgumentException(strengthErr);
        }

        String code = SecurityUtil.generateVerificationCode();
        String codeHash = SecurityUtil.hashToken(code);
        Timestamp expiresAt = Timestamp.from(Instant.now().plusSeconds(600));
        String passHash = SecurityUtil.hashPassword(password);

        try (Connection conn = getConnection()) {
            try (PreparedStatement check = conn.prepareStatement("SELECT email, username FROM users WHERE email = ? OR username = ?")) {
                check.setString(1, normEmail);
                check.setString(2, normUsername);
                ResultSet rs = check.executeQuery();
                if (rs.next()) {
                    if (normEmail.equalsIgnoreCase(rs.getString("email"))) {
                        throw new IllegalArgumentException("An account with this email already exists.");
                    }
                    throw new IllegalArgumentException("That username is already taken.");
                }
            }

            String displayFirst = normUsername.replace("@", "");
            if (!displayFirst.isEmpty()) {
                displayFirst = Character.toUpperCase(displayFirst.charAt(0)) + displayFirst.substring(1);
            }

            try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO users (email, password_hash, first_name, last_name, phone, username, country, bio, avatar_path, avatar_color, verified, verification_code_hash, verification_expires_at)
                VALUES (?, ?, ?, '', ?, ?, ?, ?, ?, '#6415D5', FALSE, ?, ?)
            """)) {
                ps.setString(1, normEmail);
                ps.setString(2, passHash);
                ps.setString(3, displayFirst);
                ps.setString(4, phone.trim());
                ps.setString(5, normUsername);
                ps.setString(6, country.trim());
                ps.setString(7, bio == null ? "" : bio.trim());
                ps.setString(8, avatarPath == null ? "" : avatarPath);
                ps.setString(9, codeHash);
                ps.setTimestamp(10, expiresAt);
                ps.executeUpdate();
            }
        }

        EmailService.sendVerificationEmail(normEmail, normUsername, code);
        return getUserByEmail(normEmail);
    }

    public static void resendVerificationCode(String email) throws Exception {
        if (!dbAvailable) throw new IllegalStateException("PostgreSQL database is not connected.");
        String normEmail = email.trim().toLowerCase();
        String code = SecurityUtil.generateVerificationCode();
        String codeHash = SecurityUtil.hashToken(code);
        Timestamp expiresAt = Timestamp.from(Instant.now().plusSeconds(600));
        String username = normEmail;

        try (Connection conn = getConnection()) {
            try (PreparedStatement sel = conn.prepareStatement("SELECT username FROM users WHERE email = ?")) {
                sel.setString(1, normEmail);
                ResultSet rs = sel.executeQuery();
                if (rs.next()) {
                    username = rs.getString("username");
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE users SET verification_code_hash = ?, verification_expires_at = ?, verification_attempts = 0 WHERE email = ?")) {
                ps.setString(1, codeHash);
                ps.setTimestamp(2, expiresAt);
                ps.setString(3, normEmail);
                ps.executeUpdate();
            }
        }
        EmailService.sendVerificationEmail(normEmail, username, code);
    }

    public static boolean verifyEmailCode(String email, String code) throws SQLException {
        if (!dbAvailable || email == null || code == null) return false;
        String normEmail = email.trim().toLowerCase();
        String codeHash = SecurityUtil.hashToken(code.trim());
        try (Connection conn = getConnection()) {
            try (PreparedStatement upd = conn.prepareStatement("""
                UPDATE users
                SET verified = TRUE,
                    verification_code_hash = NULL,
                    verification_expires_at = NULL,
                    verification_attempts = 0
                WHERE email = ?
                  AND verification_code_hash = ?
                  AND verification_expires_at > CURRENT_TIMESTAMP
                  AND COALESCE(verification_attempts, 0) < 5
            """)) {
                upd.setString(1, normEmail);
                upd.setString(2, codeHash);
                if (upd.executeUpdate() == 1) {
                    return true;
                }
            }
            try (PreparedStatement fail = conn.prepareStatement("""
                UPDATE users
                SET verification_attempts = COALESCE(verification_attempts, 0) + 1,
                    verification_code_hash = CASE WHEN COALESCE(verification_attempts, 0) + 1 >= 5 THEN NULL ELSE verification_code_hash END
                WHERE email = ? AND verification_code_hash IS NOT NULL
            """)) {
                fail.setString(1, normEmail);
                fail.executeUpdate();
            }
            return false;
        }
    }

    public static Models.UserProfile authenticate(String email, String password) throws IllegalArgumentException {
        if (!dbAvailable) {
            throw new IllegalArgumentException("Database is unavailable.");
        }
        String normEmail = email.trim().toLowerCase();
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT * FROM users WHERE email = ?")) {
            ps.setString(1, normEmail);
            ResultSet rs = ps.executeQuery();
            if (!rs.next()) {
                throw new IllegalArgumentException("Incorrect email or password.");
            }
            String storedHash = rs.getString("password_hash");
            if (!SecurityUtil.verifyPassword(password, storedHash)) {
                throw new IllegalArgumentException("Incorrect email or password.");
            }
            if (SecurityUtil.needsRehash(storedHash)) {
                try (PreparedStatement rehash = conn.prepareStatement("UPDATE users SET password_hash = ? WHERE email = ?")) {
                    rehash.setString(1, SecurityUtil.hashPassword(password));
                    rehash.setString(2, normEmail);
                    rehash.executeUpdate();
                }
            }
            return mapUser(rs);
        } catch (SQLException e) {
            System.err.println("[waylink-db] Authentication query error: " + e.getMessage());
            throw new IllegalArgumentException("Authentication service temporarily unavailable.");
        }
    }

    public static Models.UserProfile getUserByEmail(String email) throws SQLException {
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT * FROM users WHERE email = ?")) {
            ps.setString(1, email.trim().toLowerCase());
            ResultSet rs = ps.executeQuery();
            if (rs.next()) {
                return mapUser(rs);
            }
            return null;
        }
    }

    public static void updateUserProfile(Models.UserProfile user) {
        if (!dbAvailable) return;
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                 UPDATE users SET first_name = ?, last_name = ?, phone = ?, username = ?, country = ?, bio = ?, avatar_path = ?
                 WHERE email = ?
             """)) {
            ps.setString(1, user.firstName);
            ps.setString(2, user.lastName);
            ps.setString(3, user.phone);
            ps.setString(4, user.username);
            ps.setString(5, user.country);
            ps.setString(6, user.bio);
            ps.setString(7, user.avatarPath == null ? "" : user.avatarPath);
            ps.setString(8, user.email.toLowerCase());
            ps.executeUpdate();
        } catch (SQLException e) {
            System.err.println("[waylink-db] Failed to update profile: " + e.getMessage());
        }
    }

    public static Models.Contact findRegisteredUser(String query, String excludeEmail) {
        if (!dbAvailable || query == null || query.isBlank()) return null;
        String q = query.trim().toLowerCase();
        String uq = q.startsWith("@") ? q : "@" + q;
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                 SELECT * FROM users
                 WHERE (email = ? OR username = ?) AND email <> ? AND verified = TRUE
             """)) {
            ps.setString(1, q);
            ps.setString(2, uq);
            ps.setString(3, excludeEmail.toLowerCase());
            ResultSet rs = ps.executeQuery();
            if (rs.next()) {
                return mapContact(rs);
            }
        } catch (SQLException e) {
            System.err.println("[waylink-db] Search failed: " + e.getMessage());
        }
        return null;
    }

    public static void addContactForUser(String ownerEmail, String contactEmail) {
        if (!dbAvailable) return;
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                 INSERT INTO user_contacts (owner_email, contact_email)
                 VALUES (?, ?) ON CONFLICT DO NOTHING
             """)) {
            ps.setString(1, ownerEmail.toLowerCase());
            ps.setString(2, contactEmail.toLowerCase());
            ps.executeUpdate();
        } catch (SQLException e) {
            System.err.println("[waylink-db] Failed to add contact: " + e.getMessage());
        }
    }

    public static void removeContactForUser(String ownerEmail, String contactEmail) {
        if (!dbAvailable) return;
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(
                 "DELETE FROM user_contacts WHERE owner_email = ? AND contact_email = ?")) {
            ps.setString(1, ownerEmail.toLowerCase());
            ps.setString(2, contactEmail.toLowerCase());
            ps.executeUpdate();
        } catch (SQLException e) {
            System.err.println("[waylink-db] Failed to remove contact: " + e.getMessage());
        }
    }

    public static List<Models.Contact> loadUserContacts(String ownerEmail) {
        List<Models.Contact> list = new ArrayList<>();
        if (!dbAvailable) return list;
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                 SELECT u.* FROM users u
                 INNER JOIN user_contacts uc ON LOWER(u.email) = LOWER(uc.contact_email)
                 WHERE LOWER(uc.owner_email) = ?
                 ORDER BY u.first_name, u.username
             """)) {
            ps.setString(1, ownerEmail.toLowerCase());
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                list.add(mapContact(rs));
            }
        } catch (SQLException e) {
            System.err.println("[waylink-db] Failed to load contacts: " + e.getMessage());
        }
        return list;
    }

    public static void saveMessage(String senderEmail, String recipientEmail, String body, long epochMillis) {
        if (!dbAvailable) return;
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                 INSERT INTO messages (sender_email, recipient_email, body, sent_time, sent_epoch)
                 VALUES (?, ?, ?, '', ?)
             """)) {
            ps.setString(1, senderEmail.toLowerCase());
            ps.setString(2, recipientEmail.toLowerCase());
            ps.setString(3, body);
            ps.setLong(4, epochMillis);
            ps.executeUpdate();
        } catch (SQLException e) {
            System.err.println("[waylink-db] Failed to save message: " + e.getMessage());
        }
    }

    public static void saveMediaMessage(String senderEmail, String recipientEmail, String mediaType,
                                        String mediaName, String mediaSize, String mediaPath, long epochMillis) {
        if (!dbAvailable) return;
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                 INSERT INTO messages (sender_email, recipient_email, body, sent_time, sent_epoch, media_type, media_name, media_size, media_path)
                 VALUES (?, ?, '', '', ?, ?, ?, ?, ?)
             """)) {
            ps.setString(1, senderEmail.toLowerCase());
            ps.setString(2, recipientEmail.toLowerCase());
            ps.setLong(3, epochMillis);
            ps.setString(4, mediaType);
            ps.setString(5, mediaName);
            ps.setString(6, mediaSize);
            ps.setString(7, mediaPath);
            ps.executeUpdate();
        } catch (SQLException e) {
            System.err.println("[waylink-db] Failed to save media message: " + e.getMessage());
        }
    }

    public static List<Models.Message> loadConversation(String userA, String userB) {
        List<Models.Message> msgs = new ArrayList<>();
        if (!dbAvailable) return msgs;
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                 SELECT sender_email, body, sent_epoch, media_type, media_name, media_size, media_path FROM messages
                 WHERE (sender_email = ? AND recipient_email = ?)
                    OR (sender_email = ? AND recipient_email = ?)
                 ORDER BY id ASC
             """)) {
            ps.setString(1, userA.toLowerCase());
            ps.setString(2, userB.toLowerCase());
            ps.setString(3, userB.toLowerCase());
            ps.setString(4, userA.toLowerCase());
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                boolean outgoing = rs.getString("sender_email").equalsIgnoreCase(userA);
                long epoch = rs.getLong("sent_epoch");
                if (epoch <= 0) epoch = System.currentTimeMillis();
                String mediaType = rs.getString("media_type");
                if (mediaType != null && !mediaType.isBlank()) {
                    msgs.add(Models.Message.media(
                        null,
                        mediaType,
                        rs.getString("media_name"),
                        rs.getString("media_size"),
                        rs.getString("media_path"),
                        epoch, outgoing, Models.DeliveryStatus.READ, Color.web("#6415D5")
                    ));
                } else {
                    msgs.add(new Models.Message(rs.getString("body"), epoch, outgoing, Models.DeliveryStatus.READ));
                }
            }
        } catch (SQLException e) {
            System.err.println("[waylink-db] Failed to load messages: " + e.getMessage());
        }
        return msgs;
    }

    private static Models.UserProfile mapUser(ResultSet rs) throws SQLException {
        String colorHex = rs.getString("avatar_color");
        Color c = colorHex != null && colorHex.startsWith("#") ? Color.web(colorHex) : Color.web("#6415D5");
        return new Models.UserProfile(
            rs.getString("first_name"),
            rs.getString("last_name"),
            rs.getString("email"),
            rs.getString("phone"),
            rs.getString("username"),
            rs.getString("country"),
            rs.getString("bio"),
            rs.getString("avatar_path"),
            c,
            rs.getBoolean("verified")
        );
    }

    private static Models.Contact mapContact(ResultSet rs) throws SQLException {
        String colorHex = rs.getString("avatar_color");
        Color c = colorHex != null && colorHex.startsWith("#") ? Color.web(colorHex) : Color.web("#6415D5");
        return new Models.Contact(
            rs.getString("email"),
            rs.getString("first_name"),
            rs.getString("last_name"),
            rs.getString("phone"),
            rs.getString("phone"),
            rs.getString("country"),
            rs.getString("bio"),
            rs.getString("username"),
            rs.getString("avatar_path"),
            "offline",
            false,
            0,
            c
        );
    }
}
