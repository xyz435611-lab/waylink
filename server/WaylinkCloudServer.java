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
import java.util.concurrent.ConcurrentHashMap;

public final class WaylinkCloudServer extends WebSocketServer {

    private final Map<String, WebSocket> onlineByEmail = new ConcurrentHashMap<>();
    private final Map<WebSocket, String> emailBySocket = new ConcurrentHashMap<>();
    private final Map<Long, WebSocket> socketBySessionId = new ConcurrentHashMap<>();
    private final Map<WebSocket, Long> sessionIdBySocket = new ConcurrentHashMap<>();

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
        server.initDatabase();
        server.start();
        System.out.println("[waylink-cloud] Listening on 0.0.0.0:" + port);
    }

    private void initDatabase() {
        try {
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
                dbUser = System.getenv().getOrDefault("WAYLINK_DB_USER", "postgres");
                dbPass = System.getenv().getOrDefault("WAYLINK_DB_PASS", "postgres");
                jdbcUrl = "jdbc:postgresql://" + host + ":" + port + "/" + db;
            }

            try (Connection conn = getConn(); Statement st = conn.createStatement()) {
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
                        created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                    )
                """);
                st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS avatar_b64 TEXT DEFAULT ''");
                st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS two_factor_enabled BOOLEAN DEFAULT TRUE");
                st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS hide_phone BOOLEAN DEFAULT FALSE");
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
            }
            initJwtSecret();
            System.out.println("[waylink-cloud] PostgreSQL connected.");
        } catch (Exception e) {
            System.err.println("[waylink-cloud] DB init error: " + e.getMessage());
        }
    }

    private Connection getConn() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, dbUser, dbPass);
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {}

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
        Long sid = sessionIdBySocket.remove(conn);
        if (sid != null) {
            socketBySessionId.remove(sid, conn);
        }
        String email = emailBySocket.remove(conn);
        if (email != null) {
            onlineByEmail.remove(email, conn);
            broadcastOnlineList();
        }
    }

    @Override
    public void onMessage(WebSocket conn, String message) {
        if (message == null) return;
        String[] parts = message.split("\\|", 12);
        String cmd = parts[0];

        if ("AUTH".equals(cmd) && parts.length >= 2) {
            String email = parts[1].trim().toLowerCase();
            if (parts.length >= 3 && !parts[2].isBlank()) {
                String rawJwt = parts[2].trim();
                JwtUtil.Claims strictClaims = verifyActiveSessionJwt(rawJwt, false);
                if (strictClaims == null) {
                    JwtUtil.Claims sessionClaims = verifyActiveSessionJwt(rawJwt, true);
                    if (sessionClaims == null) {
                        if (conn.isOpen()) conn.send("SESSION_REVOKED|expired");
                        return;
                    } else {
                        if (conn.isOpen()) conn.send("JWT_REFRESH_REQUIRED");
                        return;
                    }
                }
                long sid = parseLong(strictClaims.sid(), -1L);
                if (sid > 0) {
                    socketBySessionId.put(sid, conn);
                    sessionIdBySocket.put(conn, sid);
                }
            }
            onlineByEmail.put(email, conn);
            emailBySocket.put(conn, email);
            broadcastOnlineList();
        } else if ("GET_ONLINE".equals(cmd)) {
            if (conn.isOpen()) conn.send("ONLINE_LIST|" + String.join(",", onlineByEmail.keySet()));
        } else if ("MSG".equals(cmd) && parts.length >= 6) {
            // MSG|from|to|epoch|msgId|b64Body
            String from = parts[1].trim().toLowerCase();
            String to = parts[2].trim().toLowerCase();
            if (isBlockedBetween(to, from)) return;
            long epoch = parseLong(parts[3], System.currentTimeMillis());
            String msgId = parts[4];
            String body = dec(parts[5]);
            WebSocket target = onlineByEmail.get(to);
            String initialStatus = (target != null && target.isOpen()) ? "DELIVERED" : "SENT";
            saveTextMessage(msgId, from, to, body, epoch, initialStatus);
            if (target != null && target.isOpen()) {
                target.send(message);
                if (conn.isOpen()) conn.send("MSG_STATUS|" + to + "|" + from + "|" + msgId + "|DELIVERED");
            }
        } else if ("MSG_STATUS".equals(cmd) && parts.length >= 5) {
            // MSG_STATUS|fromReader|toSender|msgId|READ
            String toSender = parts[2].trim().toLowerCase();
            String msgId = parts[3];
            String status = parts[4];
            updateMessageStatus(msgId, status);
            WebSocket target = onlineByEmail.get(toSender);
            if (target != null && target.isOpen()) target.send(message);
        } else if ("PRIVATE_MSG".equals(cmd) && parts.length >= 6) {
            // Ephemeral: NEVER saved to PostgreSQL
            String from = parts[1].trim().toLowerCase();
            String to = parts[2].trim().toLowerCase();
            if (isBlockedBetween(to, from)) return;
            WebSocket target = onlineByEmail.get(to);
            if (target != null && target.isOpen()) target.send(message);
        } else if ("PRIVATE_SEEN".equals(cmd) && parts.length >= 4) {
            String to = parts[2].trim().toLowerCase();
            WebSocket target = onlineByEmail.get(to);
            if (target != null && target.isOpen()) target.send(message);
        } else if ("GROUP_MSG".equals(cmd) && parts.length >= 7) {
            // GROUP_MSG|groupId|fromEmail|fromNameB64|epoch|msgId|b64Body
            String groupId = parts[1].trim();
            String from = parts[2].trim().toLowerCase();
            long epoch = parseLong(parts[4], System.currentTimeMillis());
            String msgId = parts[5];
            String body = dec(parts[6]);
            saveTextMessage(msgId, from, "group:" + groupId, body, epoch, "DELIVERED");
            for (String member : getGroupMembers(groupId)) {
                if (!member.equalsIgnoreCase(from)) {
                    WebSocket target = onlineByEmail.get(member.toLowerCase());
                    if (target != null && target.isOpen()) target.send(message);
                }
            }
        } else if ("MEDIA".equals(cmd) && parts.length >= 9) {
            // MEDIA|from|to|epoch|msgId|mediaType|b64Name|size|gzipB64Data
            String from = parts[1].trim().toLowerCase();
            String to = parts[2].trim().toLowerCase();
            if (!to.startsWith("group:") && isBlockedBetween(to, from)) return;
            long epoch = parseLong(parts[3], System.currentTimeMillis());
            String msgId = parts[4];
            saveMediaMeta(msgId, from, to, parts[5], dec(parts[6]), parts[7], epoch);
            if (to.startsWith("group:")) {
                String gid = to.substring("group:".length());
                for (String member : getGroupMembers(gid)) {
                    if (!member.equalsIgnoreCase(from)) {
                        WebSocket target = onlineByEmail.get(member.toLowerCase());
                        if (target != null && target.isOpen()) target.send(message);
                    }
                }
            } else {
                WebSocket target = onlineByEmail.get(to);
                if (target != null && target.isOpen()) {
                    target.send(message);
                    if (conn.isOpen()) conn.send("MSG_STATUS|" + to + "|" + from + "|" + msgId + "|DELIVERED");
                }
            }
        } else if ("TYPING".equals(cmd) && parts.length >= 4) {
            String to = parts[2].trim().toLowerCase();
            WebSocket target = onlineByEmail.get(to);
            if (target != null && target.isOpen()) target.send(message);
        } else if ("PIN_MSG".equals(cmd) && parts.length >= 4) {
            String to = parts[2].trim().toLowerCase();
            if (to.startsWith("group:")) {
                String gid = to.substring("group:".length());
                for (String member : getGroupMembers(gid)) {
                    WebSocket target = onlineByEmail.get(member.toLowerCase());
                    if (target != null && target.isOpen()) target.send(message);
                }
            } else {
                WebSocket target = onlineByEmail.get(to);
                if (target != null && target.isOpen()) target.send(message);
            }
        } else if ("PROFILE_UPDATE".equals(cmd) && parts.length >= 7) {
            for (WebSocket ws : onlineByEmail.values()) {
                if (ws != conn && ws.isOpen()) ws.send(message);
            }
        } else if ("REQ".equals(cmd) && parts.length >= 3) {
            handleRpc(conn, parts);
        }
    }

    private void handleRpc(WebSocket conn, String[] parts) {
        String reqId = parts[1];
        String action = parts[2];
        try {
            switch (action) {
                case "LOGIN" -> {
                    String email = dec(parts[3]).trim().toLowerCase();
                    String pass = dec(parts[4]);
                    String deviceId = parts.length > 5 ? dec(parts[5]).trim() : "default-device";
                    String deviceName = parts.length > 6 ? dec(parts[6]).trim() : "Desktop";
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement("SELECT * FROM users WHERE email = ?")) {
                        ps.setString(1, email);
                        ResultSet rs = ps.executeQuery();
                        if (!rs.next() || !SecurityUtil.verifyPassword(pass, rs.getString("password_hash"))) {
                            sendErr(conn, reqId, "Username or Password invalid");
                            return;
                        }
                        long userId = rs.getLong("id");
                        int ttlDays = rs.getInt("session_ttl_days");
                        if (ttlDays <= 0) ttlDays = 30;
                        boolean verified = rs.getBoolean("verified");
                        boolean twoFactor = rs.getBoolean("two_factor_enabled");
                        String username = rs.getString("username");
                        String serialized = serializeUser(rs, true);
                        boolean needsCode = !verified || twoFactor;
                        if (needsCode && verified && twoFactor && parts.length > 7 && !parts[7].isBlank()) {
                            JwtUtil.Claims existing = verifyActiveSessionJwt(dec(parts[7]).trim(), true);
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
                                "UPDATE users SET verification_code_hash = ?, verification_expires_at = ? WHERE email = ?")) {
                                upd.setString(1, codeHash);
                                upd.setTimestamp(2, exp);
                                upd.setString(3, email);
                                upd.executeUpdate();
                            }
                            EmailService.sendVerificationEmail(email, username, code);
                            sendOk(conn, reqId, "true|" + serialized);
                        } else {
                            String issued = issueOrUpdateSession(conn, c, userId, ttlDays, deviceId, deviceName);
                            sendOk(conn, reqId, "false|" + serialized + "|" + issued);
                        }
                    }
                }
                case "REGISTER" -> {
                    String email = dec(parts[3]).trim().toLowerCase();
                    String pass = dec(parts[4]);
                    String username = dec(parts[5]).trim().toLowerCase();
                    if (!username.startsWith("@")) username = "@" + username;
                    String phone = dec(parts[6]).trim();
                    String country = dec(parts[7]).trim();
                    String bio = dec(parts[8]).trim();
                    String avatarB64 = parts.length > 9 ? parts[9] : "";

                    String strengthErr = SecurityUtil.validatePasswordStrength(pass);
                    if (strengthErr != null) {
                        sendErr(conn, reqId, "Username or Password invalid");
                        return;
                    }

                    String code = SecurityUtil.generateVerificationCode();
                    String codeHash = SecurityUtil.hashToken(code);
                    Timestamp exp = Timestamp.from(Instant.now().plusSeconds(600));
                    String passHash = SecurityUtil.hashPassword(pass);

                    try (Connection c = getConn()) {
                        try (PreparedStatement chk = c.prepareStatement(
                            "SELECT email FROM users WHERE (email = ? OR username = ?) AND verified = TRUE")) {
                            chk.setString(1, email);
                            chk.setString(2, username);
                            if (chk.executeQuery().next()) {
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
                            INSERT INTO users (email, password_hash, first_name, last_name, phone, username, country, bio, avatar_b64, avatar_color, verified, two_factor_enabled, hide_phone, verification_code_hash, verification_expires_at)
                            VALUES (?, ?, ?, '', ?, ?, ?, ?, ?, '#6415D5', FALSE, TRUE, FALSE, ?, ?)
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
                    }
                    EmailService.sendVerificationEmail(email, username, code);
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement("SELECT * FROM users WHERE email = ?")) {
                        ps.setString(1, email);
                        ResultSet rs = ps.executeQuery();
                        if (rs.next()) sendOk(conn, reqId, serializeUser(rs, true));
                    }
                }
                case "VERIFY" -> {
                    String email = dec(parts[3]).trim().toLowerCase();
                    String code = dec(parts[4]).trim();
                    String deviceId = parts.length > 5 ? dec(parts[5]).trim() : "default-device";
                    String deviceName = parts.length > 6 ? dec(parts[6]).trim() : "Desktop";
                    String codeHash = SecurityUtil.hashToken(code);
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement("SELECT * FROM users WHERE email = ?")) {
                        ps.setString(1, email);
                        ResultSet rs = ps.executeQuery();
                        if (!rs.next()) {
                            sendErr(conn, reqId, "Username or Password invalid");
                            return;
                        }
                        long userId = rs.getLong("id");
                        int ttlDays = rs.getInt("session_ttl_days");
                        if (ttlDays <= 0) ttlDays = 30;
                        String expHash = rs.getString("verification_code_hash");
                        Timestamp exp = rs.getTimestamp("verification_expires_at");
                        boolean hashMatch = expHash != null && MessageDigest.isEqual(
                            expHash.getBytes(StandardCharsets.UTF_8),
                            codeHash.getBytes(StandardCharsets.UTF_8)
                        );
                        if (!hashMatch || exp == null || exp.toInstant().isBefore(Instant.now())) {
                            sendErr(conn, reqId, "Invalid or expired verification code.");
                            return;
                        }
                        try (PreparedStatement upd = c.prepareStatement("UPDATE users SET verified = TRUE, verification_code_hash = NULL, verification_expires_at = NULL WHERE email = ?")) {
                            upd.setString(1, email);
                            upd.executeUpdate();
                        }
                        String issued = issueOrUpdateSession(conn, c, userId, ttlDays, deviceId, deviceName);
                        try (PreparedStatement ps2 = c.prepareStatement("SELECT * FROM users WHERE id = ?")) {
                            ps2.setLong(1, userId);
                            ResultSet rs2 = ps2.executeQuery();
                            String serialized = rs2.next() ? serializeUser(rs2, true) : "";
                            sendOk(conn, reqId, "VERIFIED|" + issued + "|" + serialized);
                        }
                    }
                }
                case "RESUME" -> {
                    String accessJwt = dec(parts[3]).trim();
                    String refreshToken = parts.length > 4 ? dec(parts[4]).trim() : "";
                    String deviceId = parts.length > 5 ? dec(parts[5]).trim() : "";
                    String deviceName = parts.length > 6 ? dec(parts[6]).trim() : "Desktop";
                    long nowSec = Instant.now().getEpochSecond();
                    JwtUtil.Claims claims = JwtUtil.verifyAndParse(jwtSecretKey, accessJwt, true, nowSec);
                    if (claims == null || refreshToken.isEmpty()) {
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
                    try (Connection c = getConn();
                         PreparedStatement ps = c.prepareStatement("SELECT * FROM user_sessions WHERE id = ? AND user_id = ?")) {
                        ps.setLong(1, sid);
                        ps.setLong(2, uid);
                        ResultSet srs = ps.executeQuery();
                        if (!srs.next()) {
                            sendErr(conn, reqId, "SESSION_EXPIRED");
                            return;
                        }
                        boolean revoked = srs.getBoolean("revoked");
                        Timestamp expiresAt = srs.getTimestamp("expires_at");
                        String storedDevice = srs.getString("device_id");
                        String storedHash = srs.getString("refresh_token_hash");
                        boolean expired = expiresAt == null || !expiresAt.toInstant().isAfter(Instant.now());
                        boolean tokenValid = storedHash != null && MessageDigest.isEqual(
                            storedHash.getBytes(StandardCharsets.UTF_8),
                            incomingHash.getBytes(StandardCharsets.UTF_8)
                        );
                        boolean deviceValid = deviceId.isEmpty() || deviceId.equals(storedDevice);
                        if (revoked || expired || !tokenValid || !deviceValid) {
                            if (expired && !revoked) {
                                try (PreparedStatement rev = c.prepareStatement("UPDATE user_sessions SET revoked = TRUE WHERE id = ?")) {
                                    rev.setLong(1, sid);
                                    rev.executeUpdate();
                                }
                            }
                            sendErr(conn, reqId, "SESSION_EXPIRED");
                            return;
                        }
                        String newRefresh = SecurityUtil.generateToken();
                        String newRefreshHash = SecurityUtil.hashToken(newRefresh);
                        String ip = extractIp(conn);
                        try (PreparedStatement upd = c.prepareStatement(
                            "UPDATE user_sessions SET refresh_token_hash = ?, ip_address = ?, device_name = ?, last_active_at = CURRENT_TIMESTAMP WHERE id = ?")) {
                            upd.setString(1, newRefreshHash);
                            upd.setString(2, ip);
                            upd.setString(3, deviceName.isEmpty() ? srs.getString("device_name") : deviceName);
                            upd.setLong(4, sid);
                            upd.executeUpdate();
                        }
                        String newJwt = JwtUtil.createAccessToken(jwtSecretKey, String.valueOf(uid), String.valueOf(sid), storedDevice, nowSec);
                        socketBySessionId.put(sid, conn);
                        sessionIdBySocket.put(conn, sid);
                        try (PreparedStatement ups = c.prepareStatement("SELECT * FROM users WHERE id = ?")) {
                            ups.setLong(1, uid);
                            ResultSet urs = ups.executeQuery();
                            if (!urs.next()) {
                                sendErr(conn, reqId, "SESSION_EXPIRED");
                                return;
                            }
                            int ttlDays = urs.getInt("session_ttl_days");
                            if (ttlDays <= 0) ttlDays = 30;
                            String serialized = serializeUser(urs, true);
                            sendOk(conn, reqId, enc(newJwt) + "|" + enc(newRefresh) + "|" + sid + "|" + expiresAt.getTime() + "|" + ttlDays + "|" + serialized);
                        }
                    }
                }
                case "REFRESH_JWT" -> {
                    String accessJwt = dec(parts[3]).trim();
                    String refreshToken = dec(parts[4]).trim();
                    String deviceId = parts.length > 5 ? dec(parts[5]).trim() : "";
                    long nowSec = Instant.now().getEpochSecond();
                    JwtUtil.Claims claims = JwtUtil.verifyAndParse(jwtSecretKey, accessJwt, true, nowSec);
                    if (claims == null || refreshToken.isEmpty()) {
                        sendErr(conn, reqId, "SESSION_EXPIRED");
                        return;
                    }
                    long sid = parseLong(claims.sid(), -1L);
                    long uid = parseLong(claims.sub(), -1L);
                    String incomingHash = SecurityUtil.hashToken(refreshToken);
                    try (Connection c = getConn();
                         PreparedStatement ps = c.prepareStatement("SELECT * FROM user_sessions WHERE id = ? AND user_id = ?")) {
                        ps.setLong(1, sid);
                        ps.setLong(2, uid);
                        ResultSet srs = ps.executeQuery();
                        if (!srs.next()) {
                            sendErr(conn, reqId, "SESSION_EXPIRED");
                            return;
                        }
                        boolean revoked = srs.getBoolean("revoked");
                        Timestamp expiresAt = srs.getTimestamp("expires_at");
                        String storedDevice = srs.getString("device_id");
                        String storedHash = srs.getString("refresh_token_hash");
                        boolean expired = expiresAt == null || !expiresAt.toInstant().isAfter(Instant.now());
                        boolean tokenValid = storedHash != null && MessageDigest.isEqual(
                            storedHash.getBytes(StandardCharsets.UTF_8),
                            incomingHash.getBytes(StandardCharsets.UTF_8)
                        );
                        if (revoked || expired || !tokenValid || (!deviceId.isEmpty() && !deviceId.equals(storedDevice))) {
                            if (expired && !revoked) {
                                try (PreparedStatement rev = c.prepareStatement("UPDATE user_sessions SET revoked = TRUE WHERE id = ?")) {
                                    rev.setLong(1, sid);
                                    rev.executeUpdate();
                                }
                            }
                            sendErr(conn, reqId, "SESSION_EXPIRED");
                            return;
                        }
                        String newRefresh = SecurityUtil.generateToken();
                        String newRefreshHash = SecurityUtil.hashToken(newRefresh);
                        try (PreparedStatement upd = c.prepareStatement(
                            "UPDATE user_sessions SET refresh_token_hash = ?, ip_address = ?, last_active_at = CURRENT_TIMESTAMP WHERE id = ?")) {
                            upd.setString(1, newRefreshHash);
                            upd.setString(2, extractIp(conn));
                            upd.setLong(3, sid);
                            upd.executeUpdate();
                        }
                        String newJwt = JwtUtil.createAccessToken(jwtSecretKey, String.valueOf(uid), String.valueOf(sid), storedDevice, nowSec);
                        socketBySessionId.put(sid, conn);
                        sessionIdBySocket.put(conn, sid);
                        sendOk(conn, reqId, enc(newJwt) + "|" + enc(newRefresh) + "|" + expiresAt.getTime());
                    }
                }
                case "LIST_SESSIONS" -> {
                    JwtUtil.Claims claims = verifyActiveSessionJwt(dec(parts[3]).trim(), false);
                    if (claims == null) {
                        sendErr(conn, reqId, "SESSION_EXPIRED");
                        return;
                    }
                    long callerUid = parseLong(claims.sub(), -1L);
                    long callerSid = parseLong(claims.sid(), -1L);
                    int ttlDays = 30;
                    StringBuilder sb = new StringBuilder();
                    try (Connection c = getConn()) {
                        try (PreparedStatement ups = c.prepareStatement("SELECT session_ttl_days FROM users WHERE id = ?")) {
                            ups.setLong(1, callerUid);
                            ResultSet urs = ups.executeQuery();
                            if (urs.next() && urs.getInt(1) > 0) ttlDays = urs.getInt(1);
                        }
                        try (PreparedStatement ps = c.prepareStatement("""
                            SELECT id, device_id, device_name, ip_address, created_at, last_active_at, expires_at
                            FROM user_sessions
                            WHERE user_id = ? AND revoked = FALSE AND expires_at > CURRENT_TIMESTAMP
                            ORDER BY last_active_at DESC NULLS LAST, id DESC
                        """)) {
                            ps.setLong(1, callerUid);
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
                                  .append(sid == callerSid);
                            }
                        }
                    }
                    sendOk(conn, reqId, ttlDays + "|" + sb);
                }
                case "REVOKE_SESSION" -> {
                    JwtUtil.Claims claims = verifyActiveSessionJwt(dec(parts[3]).trim(), false);
                    if (claims == null) {
                        sendErr(conn, reqId, "SESSION_EXPIRED");
                        return;
                    }
                    long callerUid = parseLong(claims.sub(), -1L);
                    long targetSid = parseLong(dec(parts[4]).trim(), -1L);
                    try (Connection c = getConn();
                         PreparedStatement ps = c.prepareStatement("UPDATE user_sessions SET revoked = TRUE WHERE id = ? AND user_id = ?")) {
                        ps.setLong(1, targetSid);
                        ps.setLong(2, callerUid);
                        ps.executeUpdate();
                    }
                    notifyRevokedSocket(targetSid);
                    sendOk(conn, reqId, "OK");
                }
                case "REVOKE_OTHER_SESSIONS" -> {
                    JwtUtil.Claims claims = verifyActiveSessionJwt(dec(parts[3]).trim(), false);
                    if (claims == null) {
                        sendErr(conn, reqId, "SESSION_EXPIRED");
                        return;
                    }
                    long callerUid = parseLong(claims.sub(), -1L);
                    long callerSid = parseLong(claims.sid(), -1L);
                    List<Long> revokedIds = new ArrayList<>();
                    try (Connection c = getConn();
                         PreparedStatement ps = c.prepareStatement(
                             "UPDATE user_sessions SET revoked = TRUE WHERE user_id = ? AND id <> ? AND revoked = FALSE RETURNING id")) {
                        ps.setLong(1, callerUid);
                        ps.setLong(2, callerSid);
                        ResultSet rs = ps.executeQuery();
                        while (rs.next()) revokedIds.add(rs.getLong(1));
                    }
                    for (Long rid : revokedIds) notifyRevokedSocket(rid);
                    sendOk(conn, reqId, String.valueOf(revokedIds.size()));
                }
                case "SET_SESSION_TTL" -> {
                    JwtUtil.Claims claims = verifyActiveSessionJwt(dec(parts[3]).trim(), false);
                    if (claims == null) {
                        sendErr(conn, reqId, "SESSION_EXPIRED");
                        return;
                    }
                    long callerUid = parseLong(claims.sub(), -1L);
                    long callerSid = parseLong(claims.sid(), -1L);
                    int days = (int) Math.max(1, Math.min(365, parseLong(dec(parts[4]).trim(), 30)));
                    Timestamp newExp = Timestamp.from(Instant.now().plusSeconds(days * 86400L));
                    try (Connection c = getConn()) {
                        try (PreparedStatement u1 = c.prepareStatement("UPDATE users SET session_ttl_days = ? WHERE id = ?")) {
                            u1.setInt(1, days);
                            u1.setLong(2, callerUid);
                            u1.executeUpdate();
                        }
                        try (PreparedStatement u2 = c.prepareStatement("UPDATE user_sessions SET expires_at = ?, last_active_at = CURRENT_TIMESTAMP WHERE id = ? AND user_id = ?")) {
                            u2.setTimestamp(1, newExp);
                            u2.setLong(2, callerSid);
                            u2.setLong(3, callerUid);
                            u2.executeUpdate();
                        }
                    }
                    sendOk(conn, reqId, newExp.getTime() + "|" + days);
                }
                case "LOGOUT" -> {
                    String arg = dec(parts[3]).trim();
                    JwtUtil.Claims claims = JwtUtil.verifyAndParse(jwtSecretKey, arg, true, Instant.now().getEpochSecond());
                    if (claims != null) {
                        long sid = parseLong(claims.sid(), -1L);
                        long uid = parseLong(claims.sub(), -1L);
                        try (Connection c = getConn();
                             PreparedStatement ps = c.prepareStatement("UPDATE user_sessions SET revoked = TRUE WHERE id = ? AND user_id = ?")) {
                            ps.setLong(1, sid);
                            ps.setLong(2, uid);
                            ps.executeUpdate();
                        }
                        socketBySessionId.remove(sid);
                    } else {
                        Long sid = sessionIdBySocket.remove(conn);
                        if (sid != null) {
                            try (Connection c = getConn();
                                 PreparedStatement ps = c.prepareStatement("UPDATE user_sessions SET revoked = TRUE WHERE id = ?")) {
                                ps.setLong(1, sid);
                                ps.executeUpdate();
                            }
                            socketBySessionId.remove(sid);
                        }
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "RESEND" -> {
                    String email = dec(parts[3]).trim().toLowerCase();
                    String code = SecurityUtil.generateVerificationCode();
                    String codeHash = SecurityUtil.hashToken(code);
                    Timestamp exp = Timestamp.from(Instant.now().plusSeconds(600));
                    String username = email;
                    try (Connection c = getConn()) {
                        try (PreparedStatement ps = c.prepareStatement("SELECT username FROM users WHERE email = ?")) {
                            ps.setString(1, email);
                            ResultSet rs = ps.executeQuery();
                            if (rs.next()) username = rs.getString("username");
                        }
                        try (PreparedStatement upd = c.prepareStatement("UPDATE users SET verification_code_hash = ?, verification_expires_at = ? WHERE email = ?")) {
                            upd.setString(1, codeHash);
                            upd.setTimestamp(2, exp);
                            upd.setString(3, email);
                            upd.executeUpdate();
                        }
                    }
                    EmailService.sendVerificationEmail(email, username, code);
                    sendOk(conn, reqId, "SENT");
                }
                case "FIND_USER" -> {
                    String q = dec(parts[3]).trim().toLowerCase();
                    String excl = dec(parts[4]).trim().toLowerCase();
                    String uq = q.startsWith("@") ? q : "@" + q;
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement("SELECT * FROM users WHERE (email = ? OR username = ?) AND email <> ? AND verified = TRUE")) {
                        ps.setString(1, q);
                        ps.setString(2, uq);
                        ps.setString(3, excl);
                        ResultSet rs = ps.executeQuery();
                        if (rs.next()) sendOk(conn, reqId, serializeUser(rs, false));
                        else sendErr(conn, reqId, "NOT_FOUND");
                    }
                }
                case "ADD_CONTACT" -> {
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement("INSERT INTO user_contacts (owner_email, contact_email) VALUES (?, ?) ON CONFLICT DO NOTHING")) {
                        ps.setString(1, dec(parts[3]).toLowerCase());
                        ps.setString(2, dec(parts[4]).toLowerCase());
                        ps.executeUpdate();
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "REMOVE_CONTACT" -> {
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement("DELETE FROM user_contacts WHERE owner_email = ? AND contact_email = ?")) {
                        ps.setString(1, dec(parts[3]).toLowerCase());
                        ps.setString(2, dec(parts[4]).toLowerCase());
                        ps.executeUpdate();
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "LOAD_CONTACTS" -> {
                    String owner = dec(parts[3]).toLowerCase();
                    StringBuilder sb = new StringBuilder();
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement("""
                        SELECT u.*,
                               EXISTS(SELECT 1 FROM blocked_users bu WHERE LOWER(bu.owner_email) = ? AND LOWER(bu.blocked_email) = LOWER(u.email)) AS is_blocked
                        FROM users u INNER JOIN user_contacts uc ON LOWER(u.email) = LOWER(uc.contact_email)
                        WHERE LOWER(uc.owner_email) = ? ORDER BY u.first_name, u.username
                    """)) {
                        ps.setString(1, owner);
                        ps.setString(2, owner);
                        ResultSet rs = ps.executeQuery();
                        while (rs.next()) {
                            if (sb.length() > 0) sb.append(";");
                            sb.append(serializeUser(rs, false)).append(",").append(rs.getBoolean("is_blocked"));
                        }
                    }
                    sendOk(conn, reqId, sb.toString());
                }
                case "LOAD_MESSAGES" -> {
                    String uA = dec(parts[3]).toLowerCase();
                    String uB = dec(parts[4]).toLowerCase();
                    StringBuilder sb = new StringBuilder();
                    try (Connection c = getConn()) {
                        PreparedStatement ps;
                        if (uB.startsWith("group:")) {
                            ps = c.prepareStatement("""
                                SELECT msg_id, sender_email, body, sent_epoch, status, media_type, media_name, media_size
                                FROM messages WHERE recipient_email = ? ORDER BY id ASC
                            """);
                            ps.setString(1, uB);
                        } else {
                            ps = c.prepareStatement("""
                                SELECT msg_id, sender_email, body, sent_epoch, status, media_type, media_name, media_size FROM messages
                                WHERE (sender_email = ? AND recipient_email = ?) OR (sender_email = ? AND recipient_email = ?)
                                ORDER BY id ASC
                            """);
                            ps.setString(1, uA);
                            ps.setString(2, uB);
                            ps.setString(3, uB);
                            ps.setString(4, uA);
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
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement("""
                        UPDATE users SET first_name = ?, last_name = ?, phone = ?, username = ?, country = ?, bio = ?, avatar_b64 = ? WHERE email = ?
                    """)) {
                        ps.setString(1, dec(parts[4]));
                        ps.setString(2, dec(parts[5]));
                        ps.setString(3, dec(parts[6]));
                        ps.setString(4, dec(parts[7]));
                        ps.setString(5, dec(parts[8]));
                        ps.setString(6, dec(parts[9]));
                        ps.setString(7, parts.length > 10 ? parts[10] : "");
                        ps.setString(8, dec(parts[3]).toLowerCase());
                        ps.executeUpdate();
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "UPDATE_PRIVACY" -> {
                    String email = dec(parts[3]).toLowerCase();
                    boolean twoFa = Boolean.parseBoolean(parts[4]);
                    boolean hidePhone = Boolean.parseBoolean(parts[5]);
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement(
                        "UPDATE users SET two_factor_enabled = ?, hide_phone = ? WHERE email = ?")) {
                        ps.setBoolean(1, twoFa);
                        ps.setBoolean(2, hidePhone);
                        ps.setString(3, email);
                        ps.executeUpdate();
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "BLOCK_USER" -> {
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO blocked_users (owner_email, blocked_email) VALUES (?, ?) ON CONFLICT DO NOTHING")) {
                        ps.setString(1, dec(parts[3]).toLowerCase());
                        ps.setString(2, dec(parts[4]).toLowerCase());
                        ps.executeUpdate();
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "UNBLOCK_USER" -> {
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM blocked_users WHERE owner_email = ? AND blocked_email = ?")) {
                        ps.setString(1, dec(parts[3]).toLowerCase());
                        ps.setString(2, dec(parts[4]).toLowerCase());
                        ps.executeUpdate();
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "LOAD_BLOCKED" -> {
                    String owner = dec(parts[3]).toLowerCase();
                    StringBuilder sb = new StringBuilder();
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement("""
                        SELECT u.* FROM users u INNER JOIN blocked_users bu ON LOWER(u.email) = LOWER(bu.blocked_email)
                        WHERE LOWER(bu.owner_email) = ?
                    """)) {
                        ps.setString(1, owner);
                        ResultSet rs = ps.executeQuery();
                        while (rs.next()) {
                            if (sb.length() > 0) sb.append(";");
                            sb.append(serializeUser(rs, false));
                        }
                    }
                    sendOk(conn, reqId, sb.toString());
                }
                case "CREATE_GROUP" -> {
                    String owner = dec(parts[3]).toLowerCase();
                    String name = dec(parts[4]).trim();
                    String[] members = dec(parts[5]).split(",");
                    String gid = UUID.randomUUID().toString().substring(0, 8);
                    try (Connection c = getConn()) {
                        try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO chat_groups (id, name, created_by) VALUES (?, ?, ?)")) {
                            ps.setString(1, gid);
                            ps.setString(2, name);
                            ps.setString(3, owner);
                            ps.executeUpdate();
                        }
                        try (PreparedStatement pm = c.prepareStatement(
                            "INSERT INTO group_members (group_id, member_email) VALUES (?, ?) ON CONFLICT DO NOTHING")) {
                            pm.setString(1, gid);
                            pm.setString(2, owner);
                            pm.executeUpdate();
                            for (String m : members) {
                                if (!m.isBlank()) {
                                    pm.setString(1, gid);
                                    pm.setString(2, m.trim().toLowerCase());
                                    pm.executeUpdate();
                                }
                            }
                        }
                    }
                    sendOk(conn, reqId, gid);
                }
                case "ADD_GROUP_MEMBER" -> {
                    String gid = dec(parts[3]).trim();
                    String member = dec(parts[4]).trim().toLowerCase();
                    try (Connection c = getConn(); PreparedStatement pm = c.prepareStatement(
                        "INSERT INTO group_members (group_id, member_email) VALUES (?, ?) ON CONFLICT DO NOTHING")) {
                        pm.setString(1, gid);
                        pm.setString(2, member);
                        pm.executeUpdate();
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "LEAVE_GROUP" -> {
                    String gid = dec(parts[3]).trim();
                    String member = dec(parts[4]).trim().toLowerCase();
                    try (Connection c = getConn(); PreparedStatement pm = c.prepareStatement(
                        "DELETE FROM group_members WHERE group_id = ? AND LOWER(member_email) = ?")) {
                        pm.setString(1, gid);
                        pm.setString(2, member);
                        pm.executeUpdate();
                    }
                    sendOk(conn, reqId, "OK");
                }
                case "LOAD_GROUPS" -> {
                    String email = dec(parts[3]).toLowerCase();
                    StringBuilder sb = new StringBuilder();
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement("""
                        SELECT g.id, g.name FROM chat_groups g
                        INNER JOIN group_members gm ON g.id = gm.group_id
                        WHERE LOWER(gm.member_email) = ?
                    """)) {
                        ps.setString(1, email);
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
            }
        } catch (Exception e) {
            sendErr(conn, reqId, e.getMessage() == null ? "Server error" : e.getMessage());
        }
    }

    private void initJwtSecret() {
        String envSecret = System.getenv("WAYLINK_JWT_SECRET");
        if (envSecret != null && envSecret.trim().length() >= 32) {
            jwtSecretKey = envSecret.trim().getBytes(StandardCharsets.UTF_8);
            return;
        }
        try (Connection c = getConn()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT secret_b64 FROM server_secrets WHERE key_name = 'jwt_hs256'")) {
                ResultSet rs = ps.executeQuery();
                if (rs.next()) {
                    jwtSecretKey = Base64.getDecoder().decode(rs.getString(1));
                    return;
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
                    jwtSecretKey = Base64.getDecoder().decode(rs.getString(1));
                    return;
                }
            }
            jwtSecretKey = generated;
        } catch (Exception e) {
            byte[] fallback = new byte[32];
            new SecureRandom().nextBytes(fallback);
            jwtSecretKey = fallback;
        }
    }

    private String extractIp(WebSocket conn) {
        try {
            if (conn != null && conn.getRemoteSocketAddress() != null && conn.getRemoteSocketAddress().getAddress() != null) {
                return conn.getRemoteSocketAddress().getAddress().getHostAddress();
            }
        } catch (Exception ignored) {}
        return "0.0.0.0";
    }

    private String issueOrUpdateSession(WebSocket conn, Connection c, long userId, int ttlDays, String rawDeviceId, String rawDeviceName) throws SQLException {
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
        socketBySessionId.put(sessionId, conn);
        sessionIdBySocket.put(conn, sessionId);
        return enc(accessJwt) + "|" + enc(refreshToken) + "|" + sessionId + "|" + expiresAt.getTime() + "|" + days;
    }

    private JwtUtil.Claims verifyActiveSessionJwt(String jwt, boolean allowExpired) {
        long nowSec = Instant.now().getEpochSecond();
        JwtUtil.Claims claims = JwtUtil.verifyAndParse(jwtSecretKey, jwt, allowExpired, nowSec);
        if (claims == null) return null;
        long sid = parseLong(claims.sid(), -1L);
        long uid = parseLong(claims.sub(), -1L);
        if (sid <= 0 || uid <= 0) return null;
        try (Connection c = getConn();
             PreparedStatement ps = c.prepareStatement(
                 "SELECT revoked, expires_at FROM user_sessions WHERE id = ? AND user_id = ?")) {
            ps.setLong(1, sid);
            ps.setLong(2, uid);
            ResultSet rs = ps.executeQuery();
            if (!rs.next()) return null;
            boolean revoked = rs.getBoolean("revoked");
            Timestamp exp = rs.getTimestamp("expires_at");
            if (revoked || exp == null || !exp.toInstant().isAfter(Instant.now())) {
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
            sessionIdBySocket.remove(ws, sid);
            if (ws.isOpen()) {
                ws.send("SESSION_REVOKED|" + sid);
            }
        }
    }

    private boolean isBlockedBetween(String owner, String sender) {
        try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement(
            "SELECT 1 FROM blocked_users WHERE owner_email = ? AND blocked_email = ?")) {
            ps.setString(1, owner);
            ps.setString(2, sender);
            return ps.executeQuery().next();
        } catch (SQLException e) {
            return false;
        }
    }

    private List<String> getGroupMembers(String groupId) {
        List<String> list = new ArrayList<>();
        try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement(
            "SELECT member_email FROM group_members WHERE group_id = ?")) {
            ps.setString(1, groupId);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) list.add(rs.getString("member_email"));
        } catch (SQLException ignored) {}
        return list;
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

    private void saveTextMessage(String msgId, String from, String to, String body, long epoch, String status) {
        try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement(
            "INSERT INTO messages (msg_id, sender_email, recipient_email, body, sent_epoch, status) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, msgId);
            ps.setString(2, from);
            ps.setString(3, to);
            ps.setString(4, body);
            ps.setLong(5, epoch);
            ps.setString(6, status);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    private void saveMediaMeta(String msgId, String from, String to, String mType, String mName, String mSize, long epoch) {
        try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement(
            "INSERT INTO messages (msg_id, sender_email, recipient_email, body, sent_epoch, status, media_type, media_name, media_size) VALUES (?, ?, ?, '', ?, 'DELIVERED', ?, ?, ?)")) {
            ps.setString(1, msgId);
            ps.setString(2, from);
            ps.setString(3, to);
            ps.setLong(4, epoch);
            ps.setString(5, mType);
            ps.setString(6, mName);
            ps.setString(7, mSize);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    private void updateMessageStatus(String msgId, String status) {
        if (msgId == null || msgId.isBlank()) return;
        try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement(
            "UPDATE messages SET status = ? WHERE msg_id = ?")) {
            ps.setString(1, status);
            ps.setString(2, msgId);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    private void sendOk(WebSocket conn, String reqId, String payload) {
        if (conn.isOpen()) conn.send("RES|" + reqId + "|OK|" + payload);
    }

    private void sendErr(WebSocket conn, String reqId, String msg) {
        if (conn.isOpen()) conn.send("RES|" + reqId + "|ERR|" + enc(msg));
    }

    private void broadcastOnlineList() {
        String payload = "ONLINE_LIST|" + String.join(",", onlineByEmail.keySet());
        for (WebSocket ws : onlineByEmail.values()) {
            if (ws.isOpen()) ws.send(payload);
        }
    }

    private String enc(String s) {
        return Base64.getEncoder().encodeToString((s == null ? "" : s).getBytes(StandardCharsets.UTF_8));
    }

    private String dec(String s) {
        if (s == null || s.isEmpty()) return "";
        return new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
    }

    private long parseLong(String s, long fallback) {
        try { return Long.parseLong(s); } catch (Exception e) { return fallback; }
    }

    @Override
    public void onError(WebSocket conn, Exception ex) {}

    @Override
    public void onStart() {
        System.out.println("[waylink-cloud] WebSocket server started.");
    }
}
