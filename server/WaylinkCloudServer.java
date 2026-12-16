package server;

import chatapp.EmailService;
import chatapp.SecurityUtil;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Standalone Waylink Cloud Server:
 * Handles WebSocket real-time chat, presence, typing, media relay,
 * PostgreSQL persistence, and Gmail verification.
 */
public class WaylinkCloudServer extends WebSocketServer {

    private final Map<String, WebSocket> onlineByEmail = new ConcurrentHashMap<>();
    private final Map<WebSocket, String> emailBySocket = new ConcurrentHashMap<>();

    private String jdbcUrl;
    private String dbUser;
    private String dbPass;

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
                // Convert postgresql://user:pass@host:port/db into JDBC URL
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
                        verification_code_hash VARCHAR(128),
                        verification_expires_at TIMESTAMP,
                        created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                    )
                """);
                st.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS avatar_b64 TEXT DEFAULT ''");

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
                        sent_epoch BIGINT DEFAULT 0,
                        media_type VARCHAR(20) DEFAULT '',
                        media_name VARCHAR(255) DEFAULT '',
                        media_size VARCHAR(50) DEFAULT '',
                        created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                    )
                """);
            }
            System.out.println("[waylink-cloud] PostgreSQL connected.");
        } catch (Exception e) {
            System.err.println("[waylink-cloud] DB init error: " + e.getMessage());
        }
    }

    private Connection getConn() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, dbUser, dbPass);
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
    }

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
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
            onlineByEmail.put(email, conn);
            emailBySocket.put(conn, email);
            broadcastOnlineList();
        } else if ("GET_ONLINE".equals(cmd)) {
            if (conn.isOpen()) conn.send("ONLINE_LIST|" + String.join(",", onlineByEmail.keySet()));
        } else if ("MSG".equals(cmd) && parts.length >= 5) {
            String from = parts[1].trim().toLowerCase();
            String to = parts[2].trim().toLowerCase();
            long epoch = parseLong(parts[3], System.currentTimeMillis());
            String body = dec(parts[4]);
            saveTextMessage(from, to, body, epoch);
            WebSocket target = onlineByEmail.get(to);
            if (target != null && target.isOpen()) target.send(message);
        } else if ("MEDIA".equals(cmd) && parts.length >= 8) {
            String from = parts[1].trim().toLowerCase();
            String to = parts[2].trim().toLowerCase();
            long epoch = parseLong(parts[3], System.currentTimeMillis());
            saveMediaMeta(from, to, parts[4], dec(parts[5]), parts[6], epoch);
            WebSocket target = onlineByEmail.get(to);
            if (target != null && target.isOpen()) target.send(message);
        } else if ("TYPING".equals(cmd) && parts.length >= 4) {
            String to = parts[2].trim().toLowerCase();
            WebSocket target = onlineByEmail.get(to);
            if (target != null && target.isOpen()) target.send(message);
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
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement("SELECT * FROM users WHERE email = ?")) {
                        ps.setString(1, email);
                        ResultSet rs = ps.executeQuery();
                        if (!rs.next()) {
                            sendErr(conn, reqId, "No account found for that email. Please Sign Up first.");
                            return;
                        }
                        if (!SecurityUtil.verifyPassword(pass, rs.getString("password_hash"))) {
                            sendErr(conn, reqId, "Incorrect email or password.");
                            return;
                        }
                        boolean verified = rs.getBoolean("verified");
                        String username = rs.getString("username");
                        String serialized = serializeUser(rs);
                        if (!verified) {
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
                        }
                        sendOk(conn, reqId, serialized);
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
                        sendErr(conn, reqId, strengthErr);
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
                                sendErr(conn, reqId, "Email or username is already registered.");
                                return;
                            }
                        }
                        // Clean up any incomplete/unverified sign-up attempt for this email or username
                        try (PreparedStatement del = c.prepareStatement(
                            "DELETE FROM users WHERE (email = ? OR username = ?) AND verified = FALSE")) {
                            del.setString(1, email);
                            del.setString(2, username);
                            del.executeUpdate();
                        }
                        String first = username.replace("@", "");
                        if (!first.isEmpty()) first = Character.toUpperCase(first.charAt(0)) + first.substring(1);

                        try (PreparedStatement ins = c.prepareStatement("""
                            INSERT INTO users (email, password_hash, first_name, last_name, phone, username, country, bio, avatar_b64, avatar_color, verified, verification_code_hash, verification_expires_at)
                            VALUES (?, ?, ?, '', ?, ?, ?, ?, ?, '#6415D5', FALSE, ?, ?)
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
                        if (rs.next()) sendOk(conn, reqId, serializeUser(rs));
                    }
                }
                case "VERIFY" -> {
                    String email = dec(parts[3]).trim().toLowerCase();
                    String code = dec(parts[4]).trim();
                    String codeHash = SecurityUtil.hashToken(code);
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement("SELECT verification_code_hash, verification_expires_at FROM users WHERE email = ?")) {
                        ps.setString(1, email);
                        ResultSet rs = ps.executeQuery();
                        if (!rs.next()) {
                            sendErr(conn, reqId, "User not found.");
                            return;
                        }
                        String expHash = rs.getString("verification_code_hash");
                        Timestamp exp = rs.getTimestamp("verification_expires_at");
                        if (expHash == null || exp == null || exp.toInstant().isBefore(Instant.now()) || !expHash.equals(codeHash)) {
                            sendErr(conn, reqId, "Invalid or expired verification code.");
                            return;
                        }
                        try (PreparedStatement upd = c.prepareStatement("UPDATE users SET verified = TRUE, verification_code_hash = NULL, verification_expires_at = NULL WHERE email = ?")) {
                            upd.setString(1, email);
                            upd.executeUpdate();
                        }
                        sendOk(conn, reqId, "VERIFIED");
                    }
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
                        if (rs.next()) sendOk(conn, reqId, serializeUser(rs));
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
                        SELECT u.* FROM users u INNER JOIN user_contacts uc ON LOWER(u.email) = LOWER(uc.contact_email)
                        WHERE LOWER(uc.owner_email) = ? ORDER BY u.first_name, u.username
                    """)) {
                        ps.setString(1, owner);
                        ResultSet rs = ps.executeQuery();
                        while (rs.next()) {
                            if (sb.length() > 0) sb.append(";");
                            sb.append(serializeUser(rs));
                        }
                    }
                    sendOk(conn, reqId, sb.toString());
                }
                case "LOAD_MESSAGES" -> {
                    String uA = dec(parts[3]).toLowerCase();
                    String uB = dec(parts[4]).toLowerCase();
                    StringBuilder sb = new StringBuilder();
                    try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement("""
                        SELECT sender_email, body, sent_epoch, media_type, media_name, media_size FROM messages
                        WHERE (sender_email = ? AND recipient_email = ?) OR (sender_email = ? AND recipient_email = ?)
                        ORDER BY id ASC
                    """)) {
                        ps.setString(1, uA);
                        ps.setString(2, uB);
                        ps.setString(3, uB);
                        ps.setString(4, uA);
                        ResultSet rs = ps.executeQuery();
                        while (rs.next()) {
                            if (sb.length() > 0) sb.append(";");
                            sb.append(enc(rs.getString("sender_email"))).append(",")
                              .append(enc(rs.getString("body"))).append(",")
                              .append(rs.getLong("sent_epoch")).append(",")
                              .append(enc(rs.getString("media_type"))).append(",")
                              .append(enc(rs.getString("media_name"))).append(",")
                              .append(enc(rs.getString("media_size")));
                        }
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
            }
        } catch (Exception e) {
            sendErr(conn, reqId, e.getMessage() == null ? "Server error" : e.getMessage());
        }
    }

    private String serializeUser(ResultSet rs) throws SQLException {
        return String.join(",",
            enc(rs.getString("email")),
            enc(rs.getString("first_name")),
            enc(rs.getString("last_name")),
            enc(rs.getString("phone")),
            enc(rs.getString("username")),
            enc(rs.getString("country")),
            enc(rs.getString("bio")),
            enc(rs.getString("avatar_color")),
            String.valueOf(rs.getBoolean("verified")),
            rs.getString("avatar_b64") == null ? "" : rs.getString("avatar_b64")
        );
    }

    private void saveTextMessage(String from, String to, String body, long epoch) {
        try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement(
            "INSERT INTO messages (sender_email, recipient_email, body, sent_epoch) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, from);
            ps.setString(2, to);
            ps.setString(3, body);
            ps.setLong(4, epoch);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    private void saveMediaMeta(String from, String to, String mType, String mName, String mSize, long epoch) {
        try (Connection c = getConn(); PreparedStatement ps = c.prepareStatement(
            "INSERT INTO messages (sender_email, recipient_email, body, sent_epoch, media_type, media_name, media_size) VALUES (?, ?, '', ?, ?, ?, ?)")) {
            ps.setString(1, from);
            ps.setString(2, to);
            ps.setLong(3, epoch);
            ps.setString(4, mType);
            ps.setString(5, mName);
            ps.setString(6, mSize);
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
