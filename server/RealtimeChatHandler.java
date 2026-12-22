package server;

import chatapp.JwtUtil;
import chatapp.SecurityUtil;
import org.java_websocket.WebSocket;
import server.ServerProtocol.Frame;
import server.ServerProtocol.RateLimiter;
import server.ServerProtocol.RequestException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static server.ServerProtocol.*;

/**
 * Manages authenticated socket principals (multi-socket per session & user),
 * active-socket JWT expiry enforcement, session revocation fan-out, presence filtering,
 * synced secret chats, chunked E2EE media relay + offline DB queue, and group/block queries.
 */
final class RealtimeChatHandler {

    record Principal(long userId, String email, long sessionId, String deviceId, long jwtExpEpochSec) {}

    private static final int CHUNK_STREAM_BYTES = 2 * 1024 * 1024; // 2 MB streaming chunks
    private static final int MAX_ACTIVE_TRANSFERS_PER_USER = 2;
    private static final long TRANSFER_STALE_MS = 10 * 60_000L;
    private static final int MAX_PENDING_FILES_PER_RECIPIENT = 30;
    private static final long MAX_PENDING_BYTES_PER_RECIPIENT = 300L * 1024 * 1024;

    private static final class IncomingTransfer {
        final String msgId;
        final String senderEmail;
        final String target;
        final long timestamp;
        final String mediaType;
        final String fileName;
        final long rawSizeBytes;
        final long expectedEncBytes;
        final int totalChunks;
        final boolean isPrivate;
        final Path tempFile;
        final long createdAtMs = System.currentTimeMillis();
        long receivedBytes = 0L;
        int receivedChunks = 0;

        IncomingTransfer(String msgId, String senderEmail, String target, long timestamp,
                         String mediaType, String fileName, long rawSizeBytes, long expectedEncBytes,
                         int totalChunks, boolean isPrivate, Path tempFile) {
            this.msgId = msgId;
            this.senderEmail = senderEmail;
            this.target = target;
            this.timestamp = timestamp;
            this.mediaType = mediaType;
            this.fileName = fileName;
            this.rawSizeBytes = rawSizeBytes;
            this.expectedEncBytes = expectedEncBytes;
            this.totalChunks = totalChunks;
            this.isPrivate = isPrivate;
            this.tempFile = tempFile;
        }
    }

    private final ServerDatabase db;
    private final Map<String, Set<WebSocket>> onlineByEmail = new ConcurrentHashMap<>();
    private final Map<WebSocket, Principal> principalBySocket = new ConcurrentHashMap<>();
    private final Map<Long, Set<WebSocket>> socketsBySessionId = new ConcurrentHashMap<>();
    private final Map<String, IncomingTransfer> activeTransfers = new ConcurrentHashMap<>();
    private final Set<WebSocket> pendingDeliveryInFlight = ConcurrentHashMap.newKeySet();
    private final RateLimiter mediaLimiter = new RateLimiter();
    private final RateLimiter rtcInviteLimiter = new RateLimiter();
    private final ThreadPoolExecutor geoExecutor = new ThreadPoolExecutor(
        1, 2, 30L, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(64),
        r -> {
            Thread t = new Thread(r, "waylink-geo-worker");
            t.setDaemon(true);
            return t;
        },
        new ThreadPoolExecutor.DiscardPolicy()
    );

    RealtimeChatHandler(ServerDatabase db) {
        this.db = db;
    }

    // ==================== SESSION & PRINCIPAL STATE ====================

    void bindPrincipal(WebSocket socket, Principal principal) {
        Principal previous = principalBySocket.put(socket, principal);
        if (previous != null) {
            removeFromSocketSets(socket, previous);
        }
        onlineByEmail.computeIfAbsent(principal.email(), k -> ConcurrentHashMap.newKeySet()).add(socket);
        socketsBySessionId.computeIfAbsent(principal.sessionId(), k -> ConcurrentHashMap.newKeySet()).add(socket);
    }

    private void removeFromSocketSets(WebSocket socket, Principal p) {
        Set<WebSocket> userSet = onlineByEmail.get(p.email());
        if (userSet != null) {
            userSet.remove(socket);
            if (userSet.isEmpty()) onlineByEmail.remove(p.email(), userSet);
        }
        Set<WebSocket> sessSet = socketsBySessionId.get(p.sessionId());
        if (sessSet != null) {
            sessSet.remove(socket);
            if (sessSet.isEmpty()) socketsBySessionId.remove(p.sessionId(), sessSet);
        }
    }

    void unbindSocket(WebSocket socket, boolean notifyPeers) {
        if (socket == null) return;
        pendingDeliveryInFlight.remove(socket);
        Principal removed = principalBySocket.remove(socket);
        if (removed != null) {
            removeFromSocketSets(socket, removed);
            String prefix = removed.email() + "|";
            activeTransfers.entrySet().removeIf(entry -> {
                if (entry.getKey().startsWith(prefix)) {
                    try { Files.deleteIfExists(entry.getValue().tempFile); } catch (IOException ignored) {}
                    return true;
                }
                return false;
            });
            if (notifyPeers) broadcastPresence();
        }
    }

    Principal getPrincipal(WebSocket socket) {
        return principalBySocket.get(socket);
    }

    /** Enforces both authentication and active Access JWT expiration on every RPC. */
    Principal requirePrincipal(WebSocket socket) {
        Principal actor = principalBySocket.get(socket);
        if (actor == null) throw new RequestException("UNAUTHORIZED");
        if (Instant.now().getEpochSecond() >= actor.jwtExpEpochSec()) {
            if (socket.isOpen()) socket.send("JWT_REFRESH_REQUIRED");
            throw new RequestException("SESSION_EXPIRED");
        }
        return actor;
    }

    /** Revokes and closes ALL sockets associated with a revoked sessionId (SA-01). */
    void notifySessionRevoked(long sessionId) {
        Set<WebSocket> targets = new HashSet<>();
        Set<WebSocket> tracked = socketsBySessionId.remove(sessionId);
        if (tracked != null) targets.addAll(tracked);
        // Failsafe scan to guarantee zero orphaned sockets survive
        for (Map.Entry<WebSocket, Principal> entry : principalBySocket.entrySet()) {
            if (entry.getValue().sessionId() == sessionId) {
                targets.add(entry.getKey());
            }
        }
        boolean anyUnbound = false;
        for (WebSocket socket : targets) {
            Principal removed = principalBySocket.remove(socket);
            if (removed != null) {
                removeFromSocketSets(socket, removed);
                anyUnbound = true;
            }
            if (socket != null && socket.isOpen()) {
                try { socket.send("SESSION_REVOKED|" + sessionId); } catch (Exception ignored) {}
                try { socket.close(4001, "Session revoked"); } catch (Exception ignored) {}
            }
        }
        if (anyUnbound) broadcastPresence();
    }

    void handleAuth(WebSocket socket, Frame frame) {
        if (frame.size() < 3 || frame.trimmed(2).isEmpty()) {
            if (socket.isOpen()) socket.send("SESSION_REVOKED|unauthorized");
            return;
        }
        String claimedEmail = frame.lower(1);
        String rawJwt = frame.trimmed(2);

        JwtUtil.Claims activeClaims = verifyActiveSessionJwt(rawJwt, false);
        if (activeClaims == null) {
            boolean refreshable = verifyActiveSessionJwt(rawJwt, true) != null;
            if (socket.isOpen()) {
                socket.send(refreshable ? "JWT_REFRESH_REQUIRED" : "SESSION_REVOKED|expired");
            }
            return;
        }

        long userId = parseLong(activeClaims.sub(), -1L);
        long sessionId = parseLong(activeClaims.sid(), -1L);
        String verifiedEmail = lookupVerifiedEmail(userId);
        if (verifiedEmail == null || (!claimedEmail.isEmpty() && !claimedEmail.equals(verifiedEmail))) {
            if (socket.isOpen()) socket.send("SESSION_REVOKED|unauthorized");
            return;
        }

        bindPrincipal(socket, new Principal(userId, verifiedEmail, sessionId, activeClaims.deviceId(), activeClaims.exp()));
        broadcastPresence();
    }

    String issueOrUpdateSession(WebSocket socket, Connection conn, long userId, String email,
                                int ttlDays, String rawDeviceId, String rawDeviceName) throws SQLException {
        String deviceId = (rawDeviceId == null || rawDeviceId.isBlank()) ? "DEVICE-" + UUID.randomUUID() : rawDeviceId;
        String deviceName = (rawDeviceName == null || rawDeviceName.isBlank()) ? "Desktop Client" : rawDeviceName;
        String refreshToken = SecurityUtil.generateToken();
        String refreshHash = SecurityUtil.hashToken(refreshToken);
        int boundedDays = Math.max(1, Math.min(365, ttlDays));
        Timestamp expiresAt = Timestamp.from(Instant.now().plusSeconds(boundedDays * 86400L));

        String clientIp = extractIp(socket);
        String initialLocation = isPrivateOrLoopbackIp(clientIp) ? "Local Network" : "";
        long sessionId;
        try (PreparedStatement ps = conn.prepareStatement("""
            INSERT INTO user_sessions (user_id, device_id, refresh_token_hash, ip_address, location, device_name, created_at, last_active_at, expires_at, revoked)
            VALUES (?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?, FALSE)
            ON CONFLICT (user_id, device_id) DO UPDATE SET
                refresh_token_hash = EXCLUDED.refresh_token_hash,
                ip_address = EXCLUDED.ip_address,
                location = CASE WHEN EXCLUDED.location <> '' THEN EXCLUDED.location ELSE user_sessions.location END,
                device_name = EXCLUDED.device_name,
                last_active_at = CURRENT_TIMESTAMP,
                expires_at = EXCLUDED.expires_at,
                revoked = FALSE
            RETURNING id
        """)) {
            ps.setLong(1, userId);
            ps.setString(2, deviceId);
            ps.setString(3, refreshHash);
            ps.setString(4, clientIp);
            ps.setString(5, initialLocation);
            ps.setString(6, deviceName);
            ps.setTimestamp(7, expiresAt);
            ResultSet rs = ps.executeQuery();
            rs.next();
            sessionId = rs.getLong(1);
        }

        if (initialLocation.isEmpty()) {
            resolveLocationAsync(sessionId, clientIp);
        }

        long nowSec = Instant.now().getEpochSecond();
        long expSec = nowSec + JwtUtil.ACCESS_TTL_SECONDS;
        String accessJwt = JwtUtil.createAccessToken(db.jwtSecretKey(), String.valueOf(userId), String.valueOf(sessionId), deviceId, nowSec);
        bindPrincipal(socket, new Principal(userId, email.toLowerCase(), sessionId, deviceId, expSec));
        return encode(accessJwt) + "|" + encode(refreshToken) + "|" + sessionId + "|" + expiresAt.getTime() + "|" + boundedDays;
    }

    /** Offloads IP geolocation lookup onto a bounded async pool so login & WS worker threads never block (SA-03). */
    void resolveLocationAsync(long sessionId, String ip) {
        if (sessionId <= 0 || !isValidIpLiteral(ip) || isPrivateOrLoopbackIp(ip)) return;
        geoExecutor.execute(() -> {
            String loc = resolveLocation(ip);
            if (loc != null && !loc.isEmpty()) {
                try (Connection conn = db.borrow();
                     PreparedStatement ps = conn.prepareStatement("UPDATE user_sessions SET location = ? WHERE id = ?")) {
                    ps.setString(1, loc);
                    ps.setLong(2, sessionId);
                    ps.executeUpdate();
                } catch (SQLException ignored) {}
            }
        });
    }

    JwtUtil.Claims verifyActiveSessionJwt(String jwt, boolean allowExpired) {
        long nowSec = Instant.now().getEpochSecond();
        JwtUtil.Claims claims = JwtUtil.verifyAndParse(db.jwtSecretKey(), jwt, allowExpired, nowSec);
        if (claims == null) return null;

        long sessionId = parseLong(claims.sid(), -1L);
        long userId = parseLong(claims.sub(), -1L);
        if (sessionId <= 0 || userId <= 0) return null;

        try (Connection conn = db.borrow();
             PreparedStatement ps = conn.prepareStatement(
                 "SELECT revoked, expires_at, device_id FROM user_sessions WHERE id = ? AND user_id = ?")) {
            ps.setLong(1, sessionId);
            ps.setLong(2, userId);
            ResultSet rs = ps.executeQuery();
            if (!rs.next()) return null;

            boolean revoked = rs.getBoolean("revoked");
            Timestamp expiresAt = rs.getTimestamp("expires_at");
            String storedDevice = rs.getString("device_id");
            boolean expired = expiresAt == null || !expiresAt.toInstant().isAfter(Instant.now());
            if (revoked || expired || !claims.deviceId().equals(storedDevice)) {
                if (!revoked && expired) {
                    try (PreparedStatement rev = conn.prepareStatement("UPDATE user_sessions SET revoked = TRUE WHERE id = ?")) {
                        rev.setLong(1, sessionId);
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

    String lookupVerifiedEmail(long userId) {
        if (userId <= 0) return null;
        try (Connection conn = db.borrow();
             PreparedStatement ps = conn.prepareStatement("SELECT email FROM users WHERE id = ? AND verified = TRUE")) {
            ps.setLong(1, userId);
            ResultSet rs = ps.executeQuery();
            return rs.next() ? rs.getString(1).trim().toLowerCase() : null;
        } catch (SQLException e) {
            return null;
        }
    }

    private String lookupDisplayName(long userId, String fallbackEmail) {
        try (Connection conn = db.borrow();
             PreparedStatement ps = conn.prepareStatement("SELECT first_name, last_name, username FROM users WHERE id = ?")) {
            ps.setLong(1, userId);
            ResultSet rs = ps.executeQuery();
            if (rs.next()) {
                String u = rs.getString("username");
                if (u != null && !u.isBlank()) return u.replace("@", "").trim();
                String full = ((rs.getString("first_name") == null ? "" : rs.getString("first_name"))
                    + " " + (rs.getString("last_name") == null ? "" : rs.getString("last_name"))).trim();
                if (!full.isEmpty()) return full;
            }
        } catch (SQLException ignored) {}
        int at = fallbackEmail.indexOf('@');
        return at > 0 ? fallbackEmail.substring(0, at) : fallbackEmail;
    }

    private boolean isUserOnline(String email) {
        Set<WebSocket> sockets = onlineByEmail.get(email.toLowerCase());
        if (sockets == null || sockets.isEmpty()) return false;
        for (WebSocket ws : sockets) {
            if (ws.isOpen()) return true;
        }
        return false;
    }

    boolean sendToUser(String email, String payload) {
        Set<WebSocket> sockets = onlineByEmail.get(email.toLowerCase());
        if (sockets == null || sockets.isEmpty()) return false;
        boolean delivered = false;
        for (WebSocket ws : sockets) {
            if (ws.isOpen()) {
                ws.send(payload);
                delivered = true;
            }
        }
        return delivered;
    }

    void broadcastToGroup(String groupId, String senderEmail, String payload) {
        fanOutToGroup(groupId, senderEmail, payload);
    }

    // ==================== REAL-TIME CHAT EVENTS ====================

    void handleDirectMessage(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 6, 1);
        if (actor == null) return;

        String recipient = frame.lower(2);
        if (recipient.isEmpty() || recipient.length() > 255
            || isBlockedBetween(recipient, actor.email()) || isBlockedBetween(actor.email(), recipient)
            || !isAuthorizedPeerRelationship(actor.email(), recipient)) return;

        long timestamp = frame.longVal(3, System.currentTimeMillis());
        String messageId = frame.id(4, 64);
        String body = frame.decodedText(5, 32_768);

        String status = isUserOnline(recipient) ? "DELIVERED" : "SENT";
        if (!saveTextMessage(messageId, actor.email(), recipient, body, timestamp, status)) return;

        if (sendToUser(recipient, "MSG|" + actor.email() + "|" + recipient + "|" + timestamp + "|" + messageId + "|" + encode(body))) {
            if (socket.isOpen()) socket.send("MSG_STATUS|" + recipient + "|" + actor.email() + "|" + messageId + "|DELIVERED");
        }
    }

    void handleMessageStatus(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 5, 1);
        if (actor == null) return;

        String senderEmail = frame.lower(2);
        String messageId = frame.id(3, 64);
        String status = frame.trimmed(4).toUpperCase();
        if (!"DELIVERED".equals(status) && !"READ".equals(status)) return;

        if (updateMessageStatusForRecipient(messageId, actor.email(), status)) {
            sendToUser(senderEmail, "MSG_STATUS|" + actor.email() + "|" + senderEmail + "|" + messageId + "|" + status);
        }
    }

    void handlePrivateMessage(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 6, 1);
        if (actor == null) return;

        String recipient = frame.lower(2);
        if (recipient.isEmpty() || recipient.length() > 255
            || isBlockedBetween(recipient, actor.email()) || isBlockedBetween(actor.email(), recipient)
            || !isAuthorizedPeerRelationship(actor.email(), recipient)) return;

        long timestamp = frame.longVal(3, System.currentTimeMillis());
        String messageId = frame.id(4, 64);
        String body = frame.decodedText(5, 32_768);

        // Negotiate maximum duration between sender and recipient: max(timerA, timerB)
        int effectiveTtl = effectiveSecretTtl(actor.email(), recipient);
        long expiresAtMs = saveSecretMessage(messageId, actor.email(), recipient, body, timestamp, effectiveTtl);

        // Auto-sync secret chat state ON for both users whenever a secret message is sent
        upsertSecretSessionState(actor.email(), recipient, true);
        sendToUser(recipient, "PRIVATE_MSG|" + actor.email() + "|" + recipient + "|" + timestamp + "|" + messageId + "|" + encode(body) + "|" + expiresAtMs + "|" + effectiveTtl);
        // Send authoritative expiresAtMs & effectiveTtl back to sender so sender never vanishes early
        if (socket.isOpen()) {
            socket.send("PRIVATE_ACK|" + recipient + "|" + messageId + "|" + expiresAtMs + "|" + effectiveTtl);
        }
    }

    static String canonicalPairKey(String a, String b) {
        String x = a == null ? "" : a.trim().toLowerCase();
        String y = b == null ? "" : b.trim().toLowerCase();
        return x.compareTo(y) <= 0 ? (x + "|" + y) : (y + "|" + x);
    }

    int effectiveSecretTtl(String emailA, String emailB) {
        return Math.max(lookupSecretChatTtlSecByEmail(emailA), lookupSecretChatTtlSecByEmail(emailB));
    }

    boolean isSecretChatActive(String emailA, String emailB) {
        String pk = canonicalPairKey(emailA, emailB);
        try (Connection conn = db.borrow();
             PreparedStatement ps = conn.prepareStatement("SELECT active FROM secret_chat_sessions WHERE pair_key = ?")) {
            ps.setString(1, pk);
            ResultSet rs = ps.executeQuery();
            return rs.next() && rs.getBoolean(1);
        } catch (SQLException e) {
            return false;
        }
    }

    private void upsertSecretSessionState(String emailA, String emailB, boolean active) {
        String x = emailA.trim().toLowerCase();
        String y = emailB.trim().toLowerCase();
        String userA = x.compareTo(y) <= 0 ? x : y;
        String userB = x.compareTo(y) <= 0 ? y : x;
        String pk = userA + "|" + userB;
        try (Connection conn = db.borrow();
             PreparedStatement ps = conn.prepareStatement("""
                 INSERT INTO secret_chat_sessions (pair_key, user_a, user_b, active, updated_at)
                 VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP)
                 ON CONFLICT (pair_key) DO UPDATE SET active = EXCLUDED.active, updated_at = CURRENT_TIMESTAMP
             """)) {
            ps.setString(1, pk);
            ps.setString(2, userA);
            ps.setString(3, userB);
            ps.setBoolean(4, active);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    /** Synchronizes Secret Chat ON/OFF state + max(timerA, timerB) lifetime between both participants. */
    void handleSecretState(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 4, 1);
        if (actor == null) return;

        String peer = frame.lower(2);
        if (peer.isEmpty() || peer.startsWith("group:") || peer.equals(actor.email())) return;
        if (isBlockedBetween(peer, actor.email()) || isBlockedBetween(actor.email(), peer)
            || !isAuthorizedPeerRelationship(actor.email(), peer)) return;

        boolean active = frame.boolVal(3);
        upsertSecretSessionState(actor.email(), peer, active);
        int effectiveTtl = effectiveSecretTtl(actor.email(), peer);

        // Broadcast synced state + max lifetime to both participants (including all open devices)
        sendToUser(actor.email(), "SECRET_STATE|" + peer + "|" + active + "|" + effectiveTtl);
        sendToUser(peer, "SECRET_STATE|" + actor.email() + "|" + active + "|" + effectiveTtl);
    }

    /** Called when a user updates their Secret Chat Timer in Settings to live-sync active secret chats. */
    void notifySecretTimerUpdated(String userEmail) {
        String norm = userEmail == null ? "" : userEmail.trim().toLowerCase();
        if (norm.isEmpty()) return;
        try (Connection conn = db.borrow();
             PreparedStatement ps = conn.prepareStatement(
                 "SELECT user_a, user_b FROM secret_chat_sessions WHERE active = TRUE AND (user_a = ? OR user_b = ?)")) {
            ps.setString(1, norm);
            ps.setString(2, norm);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                String a = rs.getString("user_a");
                String b = rs.getString("user_b");
                String peer = norm.equals(a) ? b : a;
                int effectiveTtl = effectiveSecretTtl(norm, peer);
                sendToUser(norm, "SECRET_STATE|" + peer + "|true|" + effectiveTtl);
                sendToUser(peer, "SECRET_STATE|" + norm + "|true|" + effectiveTtl);
            }
        } catch (SQLException ignored) {}
    }

    int lookupSecretChatTtlSec(long userId) {
        if (userId <= 0) return 300;
        try (Connection conn = db.borrow();
             PreparedStatement ps = conn.prepareStatement("SELECT secret_chat_ttl_sec FROM users WHERE id = ?")) {
            ps.setLong(1, userId);
            ResultSet rs = ps.executeQuery();
            if (rs.next()) {
                int v = rs.getInt(1);
                if (v > 0) return v;
            }
        } catch (SQLException ignored) {}
        return 300;
    }

    private int lookupSecretChatTtlSecByEmail(String email) {
        if (email == null || email.isBlank()) return 300;
        try (Connection conn = db.borrow();
             PreparedStatement ps = conn.prepareStatement("SELECT secret_chat_ttl_sec FROM users WHERE LOWER(email) = ?")) {
            ps.setString(1, email.toLowerCase());
            ResultSet rs = ps.executeQuery();
            if (rs.next()) {
                int v = rs.getInt(1);
                if (v > 0) return v;
            }
        } catch (SQLException ignored) {}
        return 300;
    }

    private long saveSecretMessage(String msgId, String sender, String recipient, String body, long timestamp, int ttlSec) {
        Instant expInstant = Instant.now().plusSeconds(Math.max(60, ttlSec));
        Timestamp expiresAt = Timestamp.from(expInstant);
        try (Connection conn = db.borrow();
             PreparedStatement ps = conn.prepareStatement("""
                 INSERT INTO secret_messages (msg_id, sender_email, recipient_email, body, sent_epoch, expires_at)
                 VALUES (?, ?, ?, ?, ?, ?)
                 ON CONFLICT (msg_id) DO NOTHING
             """)) {
            ps.setString(1, msgId);
            ps.setString(2, sender);
            ps.setString(3, recipient);
            ps.setString(4, body);
            ps.setLong(5, timestamp);
            ps.setTimestamp(6, expiresAt);
            ps.executeUpdate();
        } catch (SQLException ignored) {}
        return expInstant.toEpochMilli();
    }

    void purgeExpiredSecretMessages() {
        try (Connection conn = db.borrow();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM secret_messages WHERE expires_at <= CURRENT_TIMESTAMP")) {
            ps.executeUpdate();
        } catch (SQLException ignored) {}
    }

    /** Periodic maintenance: purges expired secret messages, 7-day stale offline media rows, and abandoned upload temp files. */
    void purgeExpiredData() {
        purgeExpiredSecretMessages();
        try (Connection conn = db.borrow();
             PreparedStatement ps = conn.prepareStatement(
                 "DELETE FROM pending_media_queue WHERE created_at <= CURRENT_TIMESTAMP - INTERVAL '7 days'")) {
            ps.executeUpdate();
        } catch (SQLException ignored) {}
        long cutoff = System.currentTimeMillis() - TRANSFER_STALE_MS;
        activeTransfers.entrySet().removeIf(entry -> {
            if (entry.getValue().createdAtMs < cutoff) {
                try { Files.deleteIfExists(entry.getValue().tempFile); } catch (IOException ignored) {}
                return true;
            }
            return false;
        });
    }

    void handlePrivateSeen(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 4, 1);
        if (actor == null) return;

        String recipient = frame.lower(2);
        String messageId = frame.id(3, 64);
        sendToUser(recipient, "PRIVATE_SEEN|" + actor.email() + "|" + recipient + "|" + messageId);
    }

    void handleGroupMessage(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 7, 2);
        if (actor == null) return;

        String groupId = frame.id(1, 64);
        if (!isGroupMember(groupId, actor.email())) return;

        // SA-11: Resolve authoritative display name server-side instead of trusting client-supplied senderName
        String senderName = lookupDisplayName(actor.userId(), actor.email());
        long timestamp = frame.longVal(4, System.currentTimeMillis());
        String messageId = frame.id(5, 64);
        String body = frame.decodedText(6, 32_768);
        if (!saveTextMessage(messageId, actor.email(), "group:" + groupId, body, timestamp, "DELIVERED")) return;

        String outbound = "GROUP_MSG|" + groupId + "|" + actor.email() + "|" + encode(senderName) + "|" + timestamp + "|" + messageId + "|" + encode(body);
        fanOutToGroup(groupId, actor.email(), outbound);
    }

    // ==================== CHUNKED E2EE MEDIA TRANSFER (UP TO 100 MB) + OFFLINE QUEUE ====================

    void handleMediaInit(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 11, 1);
        if (actor == null) return;
        if (!mediaLimiter.allow("media:" + actor.userId(), 20, 60_000L)) {
            if (socket.isOpen()) socket.send("MEDIA_ERROR|" + frame.id(4, 64) + "|" + encode("Too many media uploads. Please wait a moment."));
            return;
        }

        String target = frame.lower(2);
        long timestamp = frame.longVal(3, System.currentTimeMillis());
        String msgId = frame.id(4, 64);
        String mediaType = frame.trimmed(5).toUpperCase();
        String fileName = sanitizeMediaFilename(frame.decodedText(6, 512));
        long rawBytes = frame.longVal(7, -1L);
        long encBytes = frame.longVal(8, -1L);
        int totalChunks = (int) frame.longVal(9, 0L);
        boolean isPrivate = frame.boolVal(10);

        // Strict server-side 100 MB single-file enforcement
        if (rawBytes <= 0 || rawBytes > MAX_MEDIA_FILE_BYTES || encBytes <= 0 || encBytes > MAX_MEDIA_FILE_BYTES + MAX_E2EE_OVERHEAD_BYTES) {
            if (socket.isOpen()) socket.send("MEDIA_ERROR|" + msgId + "|" + encode("File exceeds maximum allowed size of 100 MB."));
            return;
        }
        if (!ALLOWED_MEDIA_TYPES.contains(mediaType) || fileName == null || totalChunks <= 0 || totalChunks > 64) {
            if (socket.isOpen()) socket.send("MEDIA_ERROR|" + msgId + "|" + encode("Unsupported or invalid media attachment."));
            return;
        }
        if (target.startsWith("group:")) {
            if (isPrivate) return;
            String gid = sanitizeId(target.substring("group:".length()), 64);
            if (!isGroupMember(gid, actor.email())) return;
        } else {
            if (isBlockedBetween(target, actor.email()) || isBlockedBetween(actor.email(), target)
                || !isAuthorizedPeerRelationship(actor.email(), target)) {
                if (socket.isOpen()) socket.send("MEDIA_ERROR|" + msgId + "|" + encode("Cannot send files to this recipient."));
                return;
            }
        }

        String userPrefix = actor.email() + "|";
        long activeCount = activeTransfers.keySet().stream().filter(k -> k.startsWith(userPrefix)).count();
        if (activeCount >= MAX_ACTIVE_TRANSFERS_PER_USER) {
            if (socket.isOpen()) socket.send("MEDIA_ERROR|" + msgId + "|" + encode("Too many concurrent uploads in progress."));
            return;
        }

        try {
            Path tempDir = Path.of(System.getProperty("java.io.tmpdir"), "waylink_xfer");
            Files.createDirectories(tempDir);
            Path tmp = Files.createTempFile(tempDir, "wl_" + safeTempToken(msgId) + "_", ".enc");
            String key = userPrefix + msgId;
            IncomingTransfer prev = activeTransfers.put(key, new IncomingTransfer(
                msgId, actor.email(), target, timestamp, mediaType, fileName, rawBytes, encBytes, totalChunks, isPrivate, tmp
            ));
            if (prev != null) {
                try { Files.deleteIfExists(prev.tempFile); } catch (IOException ignored) {}
            }
        } catch (IOException ex) {
            if (socket.isOpen()) socket.send("MEDIA_ERROR|" + msgId + "|" + encode("Server transfer staging error."));
        }
    }

    void handleMediaChunk(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 5, 1);
        if (actor == null) return;

        String msgId = frame.id(2, 64);
        int chunkIndex = (int) frame.longVal(3, -1L);
        String key = actor.email() + "|" + msgId;
        IncomingTransfer xfer = activeTransfers.get(key);
        if (xfer == null) return;

        byte[] chunk;
        try {
            chunk = Base64.getDecoder().decode(frame.raw(4));
        } catch (IllegalArgumentException e) {
            abortTransfer(key, socket, msgId, "Corrupted media chunk.");
            return;
        }
        synchronized (xfer) {
            if (chunkIndex != xfer.receivedChunks || chunkIndex < 0 || chunkIndex >= xfer.totalChunks) {
                abortTransfer(key, socket, msgId, "Out-of-order or duplicate media chunk.");
                return;
            }
            // Strict streaming 100 MB ceiling so clients cannot lie in MEDIA_INIT and stream more bytes
            if (xfer.receivedBytes + chunk.length > MAX_MEDIA_FILE_BYTES + MAX_E2EE_OVERHEAD_BYTES
                || xfer.receivedBytes + chunk.length > xfer.expectedEncBytes) {
                abortTransfer(key, socket, msgId, "File exceeds maximum allowed size of 100 MB.");
                return;
            }
            try (OutputStream out = Files.newOutputStream(xfer.tempFile, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                out.write(chunk);
                xfer.receivedBytes += chunk.length;
                xfer.receivedChunks++;
            } catch (IOException ex) {
                abortTransfer(key, socket, msgId, "Server storage error during upload.");
            }
        }
    }

    void handleMediaFinish(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 3, 1);
        if (actor == null) return;

        String msgId = frame.id(2, 64);
        String key = actor.email() + "|" + msgId;
        IncomingTransfer xfer = activeTransfers.remove(key);
        if (xfer == null) return;

        try {
            if (xfer.receivedChunks != xfer.totalChunks || xfer.receivedBytes != xfer.expectedEncBytes || xfer.receivedBytes < 32) {
                if (socket.isOpen()) socket.send("MEDIA_ERROR|" + msgId + "|" + encode("Incomplete encrypted media transfer."));
                return;
            }
            // Strict server-side E2EE enforcement: reject any payload without valid WLE2 / WLG2 header
            byte[] header = new byte[4];
            try (InputStream in = Files.newInputStream(xfer.tempFile)) {
                if (in.read(header) < 4 || !isE2eeEnvelopeHeader(header)) {
                    if (socket.isOpen()) socket.send("MEDIA_ERROR|" + msgId + "|" + encode("Unencrypted media rejected: E2EE is required."));
                    return;
                }
            }

            String displaySize = formatByteSize(xfer.rawSizeBytes);
            if (xfer.target.startsWith("group:")) {
                String gid = sanitizeId(xfer.target.substring("group:".length()), 64);
                if (!isGroupMember(gid, actor.email())) return;
                if (!saveMediaMeta(msgId, actor.email(), xfer.target, xfer.mediaType, xfer.fileName, displaySize, xfer.timestamp, "DELIVERED")) return;
                for (String member : getGroupMembers(gid)) {
                    if (member.equalsIgnoreCase(actor.email()) || isBlockedBetween(member, actor.email())) continue;
                    String mLower = member.toLowerCase();
                    if (!streamEncryptedFileToUser(mLower, xfer.senderEmail, xfer.target, xfer.timestamp, msgId,
                        xfer.mediaType, xfer.fileName, displaySize, xfer.receivedBytes, false, xfer.tempFile)) {
                        enqueuePendingMediaFromFile(msgId, actor.email(), mLower, xfer.target, xfer.mediaType,
                            xfer.fileName, displaySize, xfer.timestamp, false, xfer.tempFile, xfer.receivedBytes);
                    }
                }
            } else {
                if (isBlockedBetween(xfer.target, actor.email())) return;
                boolean streamed = streamEncryptedFileToUser(xfer.target, xfer.senderEmail, xfer.target, xfer.timestamp, msgId,
                    xfer.mediaType, xfer.fileName, displaySize, xfer.receivedBytes, xfer.isPrivate, xfer.tempFile);
                if (!xfer.isPrivate && !saveMediaMeta(msgId, actor.email(), xfer.target, xfer.mediaType, xfer.fileName, displaySize, xfer.timestamp, streamed ? "DELIVERED" : "SENT")) return;
                if (streamed) {
                    if (socket.isOpen()) socket.send("MSG_STATUS|" + xfer.target + "|" + actor.email() + "|" + msgId + "|DELIVERED");
                } else {
                    // Recipient offline -> stream encrypted BYTEA payload from staging file into PostgreSQL until reconnect
                    boolean queued = enqueuePendingMediaFromFile(msgId, actor.email(), xfer.target, actor.email(), xfer.mediaType,
                        xfer.fileName, displaySize, xfer.timestamp, xfer.isPrivate, xfer.tempFile, xfer.receivedBytes);
                    if (!queued && socket.isOpen()) {
                        socket.send("MEDIA_ERROR|" + msgId + "|" + encode("Recipient offline media queue is currently full."));
                    }
                }
            }
        } catch (IOException ex) {
            if (socket.isOpen()) socket.send("MEDIA_ERROR|" + msgId + "|" + encode("Could not finalize media transfer."));
        } finally {
            try { Files.deleteIfExists(xfer.tempFile); } catch (IOException ignored) {}
        }
    }

    /** Confirms receipt & local save on recipient device, immediately purging encrypted ciphertext from PostgreSQL. */
    void handleMediaAck(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 3, 1);
        if (actor == null) return;
        String msgId = frame.id(2, 64);

        String senderEmail = null;
        try (Connection conn = db.borrow();
             PreparedStatement del = conn.prepareStatement("""
                 DELETE FROM pending_media_queue
                 WHERE msg_id = ? AND LOWER(recipient_email) = ?
                 RETURNING sender_email
             """)) {
            del.setString(1, msgId);
            del.setString(2, actor.email());
            ResultSet rs = del.executeQuery();
            if (rs.next()) senderEmail = rs.getString(1);
        } catch (SQLException ignored) {}

        if (senderEmail != null && !senderEmail.isBlank()) {
            updateMessageStatusForRecipient(msgId, actor.email(), "DELIVERED");
            sendToUser(senderEmail, "MSG_STATUS|" + actor.email() + "|" + senderEmail + "|" + msgId + "|DELIVERED");
        }
    }

    /** Streams queued offline E2EE media row-by-row (constant 2 MB memory) to a connected recipient; rows are deleted upon MEDIA_ACK. */
    void deliverPendingMediaTo(WebSocket socket) {
        Principal actor = principalBySocket.get(socket);
        if (actor == null || !socket.isOpen() || Instant.now().getEpochSecond() >= actor.jwtExpEpochSec()) return;
        if (!pendingDeliveryInFlight.add(socket)) return;

        Thread deliveryThread = new Thread(() -> {
            record PendingRow(long id, String msgId, String sender, String chatKey, String mediaType,
                              String fileName, String fileSize, long epoch, boolean isPrivate, long encLen) {}
            List<PendingRow> pending = new ArrayList<>();
            try (Connection conn = db.borrow();
                 PreparedStatement listPs = conn.prepareStatement("""
                     SELECT id, msg_id, sender_email, chat_key, media_type, file_name, file_size,
                            sent_epoch, is_private, octet_length(encrypted_payload) AS enc_len
                     FROM pending_media_queue
                     WHERE LOWER(recipient_email) = ?
                     ORDER BY id ASC
                     LIMIT 30
                 """)) {
                listPs.setString(1, actor.email());
                ResultSet rs = listPs.executeQuery();
                while (rs.next()) {
                    long encLen = rs.getLong("enc_len");
                    if (encLen > 0) {
                        pending.add(new PendingRow(
                            rs.getLong("id"), rs.getString("msg_id"), rs.getString("sender_email"),
                            rs.getString("chat_key"), rs.getString("media_type"), rs.getString("file_name"),
                            rs.getString("file_size"), rs.getLong("sent_epoch"), rs.getBoolean("is_private"), encLen
                        ));
                    }
                }
            } catch (SQLException ignored) {
                pendingDeliveryInFlight.remove(socket);
                return;
            }

            try (Connection conn = db.borrow();
                 PreparedStatement fetchPs = conn.prepareStatement("SELECT encrypted_payload FROM pending_media_queue WHERE id = ?")) {
                for (PendingRow row : pending) {
                    if (!socket.isOpen()) break;
                    fetchPs.setLong(1, row.id());
                    try (ResultSet rs = fetchPs.executeQuery()) {
                        if (rs.next()) {
                            String targetField = row.chatKey().startsWith("group:") ? row.chatKey() : actor.email();
                            try (InputStream bin = rs.getBinaryStream(1)) {
                                if (bin != null) {
                                    streamEncryptedStreamToSocket(socket, row.sender(), targetField, row.epoch(), row.msgId(),
                                        row.mediaType(), row.fileName(), row.fileSize(), row.encLen(), row.isPrivate(), bin);
                                }
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                pendingDeliveryInFlight.remove(socket);
            }
        }, "waylink-pending-media");
        deliveryThread.setDaemon(true);
        deliveryThread.start();
    }

    private boolean enqueuePendingMediaFromFile(String msgId, String senderEmail, String recipientEmail, String chatKey,
                                                String mediaType, String fileName, String fileSize, long epoch,
                                                boolean isPrivate, Path encFile, long encLength) {
        if (encLength <= 0 || encLength > MAX_MEDIA_FILE_BYTES + MAX_E2EE_OVERHEAD_BYTES) return false;
        try (Connection conn = db.borrow()) {
            // Enforce per-recipient storage quota so offline DB queue cannot be exhausted by DoS
            try (PreparedStatement quotaPs = conn.prepareStatement("""
                SELECT COUNT(*), COALESCE(SUM(octet_length(encrypted_payload)), 0)
                FROM pending_media_queue WHERE LOWER(recipient_email) = ?
            """)) {
                quotaPs.setString(1, recipientEmail.toLowerCase());
                ResultSet rs = quotaPs.executeQuery();
                if (rs.next()) {
                    if (rs.getInt(1) >= MAX_PENDING_FILES_PER_RECIPIENT
                        || rs.getLong(2) + encLength > MAX_PENDING_BYTES_PER_RECIPIENT) {
                        return false;
                    }
                }
            }
            try (InputStream in = Files.newInputStream(encFile);
                 PreparedStatement ps = conn.prepareStatement("""
                     INSERT INTO pending_media_queue (msg_id, sender_email, recipient_email, chat_key, media_type, file_name, file_size, sent_epoch, is_private, encrypted_payload)
                     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                     ON CONFLICT (msg_id, recipient_email) DO NOTHING
                 """)) {
                ps.setString(1, msgId);
                ps.setString(2, senderEmail);
                ps.setString(3, recipientEmail);
                ps.setString(4, chatKey);
                ps.setString(5, mediaType);
                ps.setString(6, fileName);
                ps.setString(7, fileSize);
                ps.setLong(8, epoch);
                ps.setBoolean(9, isPrivate);
                ps.setBinaryStream(10, in, encLength);
                ps.executeUpdate();
                return true;
            }
        } catch (Exception e) {
            System.err.println("[waylink-cloud] enqueuePendingMediaFromFile failed: " + e.getMessage());
            return false;
        }
    }

    private boolean streamEncryptedFileToUser(String recipientEmail, String senderEmail, String targetField,
                                              long epoch, String msgId, String mediaType, String fileName,
                                              String displaySize, long encLength, boolean isPrivate, Path encFile) {
        Set<WebSocket> sockets = onlineByEmail.get(recipientEmail.toLowerCase());
        if (sockets == null || sockets.isEmpty()) return false;
        boolean deliveredAny = false;
        for (WebSocket ws : sockets) {
            if (!ws.isOpen()) continue;
            try (InputStream in = Files.newInputStream(encFile)) {
                streamEncryptedStreamToSocket(ws, senderEmail, targetField, epoch, msgId,
                    mediaType, fileName, displaySize, encLength, isPrivate, in);
                deliveredAny = true;
            } catch (Exception ignored) {}
        }
        return deliveredAny;
    }

    private void streamEncryptedStreamToSocket(WebSocket ws, String senderEmail, String targetField,
                                               long epoch, String msgId, String mediaType, String fileName,
                                               String displaySize, long encLength, boolean isPrivate, InputStream in) throws IOException {
        if (!ws.isOpen()) return;
        int totalChunks = (int) Math.max(1L, (encLength + CHUNK_STREAM_BYTES - 1L) / CHUNK_STREAM_BYTES);
        ws.send("MEDIA_INIT|" + senderEmail + "|" + targetField + "|" + epoch + "|" + msgId + "|"
            + mediaType + "|" + encode(fileName) + "|" + encode(displaySize) + "|" + encLength + "|" + totalChunks + "|" + isPrivate);
        int idx = 0;
        while (true) {
            byte[] slice = in.readNBytes(CHUNK_STREAM_BYTES);
            if (slice.length == 0) break;
            ws.send("MEDIA_CHUNK|" + senderEmail + "|" + msgId + "|" + (idx++) + "|" + Base64.getEncoder().encodeToString(slice));
        }
        ws.send("MEDIA_FINISH|" + senderEmail + "|" + msgId);
    }

    private void abortTransfer(String key, WebSocket socket, String msgId, String reason) {
        IncomingTransfer xfer = activeTransfers.remove(key);
        if (xfer != null) {
            try { Files.deleteIfExists(xfer.tempFile); } catch (IOException ignored) {}
        }
        if (socket != null && socket.isOpen()) {
            socket.send("MEDIA_ERROR|" + msgId + "|" + encode(reason));
        }
    }

    void handleTyping(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 4, 1);
        if (actor == null) return;

        String recipient = frame.lower(2);
        if (isBlockedBetween(recipient, actor.email())) return;

        sendToUser(recipient, "TYPING|" + actor.email() + "|" + recipient + "|" + frame.boolVal(3));
    }

    void handlePin(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 4, 1);
        if (actor == null) return;

        String target = frame.lower(2);
        String preview = frame.decodedText(3, 2048);
        String outbound = "PIN_MSG|" + actor.email() + "|" + target + "|" + encode(preview);

        if (target.startsWith("group:")) {
            String groupId = sanitizeId(target.substring("group:".length()), 64);
            if (!isGroupMember(groupId, actor.email())) return;
            fanOutToGroup(groupId, "", outbound);
        } else {
            if (isBlockedBetween(target, actor.email())) return;
            sendToUser(target, outbound);
        }
    }

    void broadcastProfileToContacts(WebSocket originSocket, String ownerEmail, String profileFrame) {
        for (Map.Entry<String, Set<WebSocket>> entry : onlineByEmail.entrySet()) {
            String viewer = entry.getKey();
            if (getAuthorizedOnlinePeers(viewer).contains(ownerEmail)) {
                for (WebSocket peerSocket : entry.getValue()) {
                    if (peerSocket != originSocket && peerSocket.isOpen()) {
                        peerSocket.send(profileFrame);
                    }
                }
            }
        }
    }

    /** Relays authenticated WebRTC signaling (INVITE, ACCEPT, REJECT, OFFER, ANSWER, ICE, END) between online peers. */
    void handleRtcSignal(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 6, 1);
        if (actor == null) return;

        String recipient = frame.lower(2);
        String callId = frame.id(3, 64);
        String signalType = frame.trimmed(4).toUpperCase();
        if (recipient.isEmpty() || recipient.equals(actor.email()) || !ALLOWED_RTC_SIGNALS.contains(signalType)) {
            return;
        }
        if ("INVITE".equals(signalType)) {
            if (!rtcInviteLimiter.allow("rtc:" + actor.userId(), 10, 60_000L)) {
                if (socket.isOpen()) {
                    socket.send("RTC_SIGNAL|" + recipient + "|" + actor.email() + "|" + callId + "|REJECT|" + encode("UNAVAILABLE"));
                }
                return;
            }
            // SA-11: Restrict calls to authorized peers (contacts or shared group) to prevent stranger spam & presence oracle
            if (!isAuthorizedPeerRelationship(actor.email(), recipient)) {
                if (socket.isOpen()) {
                    socket.send("RTC_SIGNAL|" + recipient + "|" + actor.email() + "|" + callId + "|REJECT|" + encode("UNAVAILABLE"));
                }
                return;
            }
        }
        if (isBlockedBetween(recipient, actor.email()) || isBlockedBetween(actor.email(), recipient)) {
            if ("INVITE".equals(signalType) && socket.isOpen()) {
                socket.send("RTC_SIGNAL|" + recipient + "|" + actor.email() + "|" + callId + "|REJECT|" + encode("UNAVAILABLE"));
            }
            return;
        }

        String payload = frame.decodedText(5, 65_536);
        if (!sendToUser(recipient, "RTC_SIGNAL|" + actor.email() + "|" + recipient + "|" + callId + "|" + signalType + "|" + encode(payload))) {
            if ("INVITE".equals(signalType) && socket.isOpen()) {
                socket.send("RTC_SIGNAL|" + recipient + "|" + actor.email() + "|" + callId + "|REJECT|" + encode("OFFLINE"));
            }
            return;
        }
        if ("INVITE".equals(signalType) && socket.isOpen()) {
            socket.send("RTC_SIGNAL|" + recipient + "|" + actor.email() + "|" + callId + "|RINGING|" + encode(""));
        }
    }

    // ==================== PRESENCE, GROUP & PERSISTENCE HELPERS ====================

    void sendPresenceTo(WebSocket socket) {
        Principal actor = principalBySocket.get(socket);
        if (actor == null || !socket.isOpen() || Instant.now().getEpochSecond() >= actor.jwtExpEpochSec()) return;
        socket.send("ONLINE_LIST|" + String.join(",", getAuthorizedOnlinePeers(actor.email())));
    }

    void broadcastPresence() {
        long nowSec = Instant.now().getEpochSecond();
        for (Map.Entry<WebSocket, Principal> entry : principalBySocket.entrySet()) {
            WebSocket socket = entry.getKey();
            Principal p = entry.getValue();
            if (socket.isOpen() && nowSec < p.jwtExpEpochSec()) {
                socket.send("ONLINE_LIST|" + String.join(",", getAuthorizedOnlinePeers(p.email())));
            }
        }
    }

    /** Fail-closed: treats DB errors as blocked so blocked users cannot bypass restrictions. */
    boolean isBlockedBetween(String ownerEmail, String senderEmail) {
        if (ownerEmail == null || senderEmail == null || ownerEmail.isBlank() || senderEmail.isBlank()) return false;
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement(
            "SELECT 1 FROM blocked_users WHERE LOWER(owner_email) = ? AND LOWER(blocked_email) = ?")) {
            ps.setString(1, ownerEmail.toLowerCase());
            ps.setString(2, senderEmail.toLowerCase());
            return ps.executeQuery().next();
        } catch (SQLException e) {
            System.err.println("[waylink-cloud] Block lookup failed (failing closed): " + e.getMessage());
            return true;
        }
    }

    boolean isAuthorizedPeerRelationship(String userA, String userB) {
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement("""
            SELECT 1 FROM user_contacts
            WHERE (LOWER(TRIM(owner_email)) = ? AND LOWER(TRIM(contact_email)) = ?)
               OR (LOWER(TRIM(owner_email)) = ? AND LOWER(TRIM(contact_email)) = ?)
            UNION
            SELECT 1 FROM group_members gm1
            JOIN group_members gm2 ON gm1.group_id = gm2.group_id
            WHERE LOWER(TRIM(gm1.member_email)) = ? AND LOWER(TRIM(gm2.member_email)) = ?
            LIMIT 1
        """)) {
            String a = userA.trim().toLowerCase();
            String b = userB.trim().toLowerCase();
            ps.setString(1, a); ps.setString(2, b);
            ps.setString(3, b); ps.setString(4, a);
            ps.setString(5, a); ps.setString(6, b);
            return ps.executeQuery().next();
        } catch (SQLException e) {
            return false;
        }
    }

    boolean isGroupMember(String groupId, String email) {
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement(
            "SELECT 1 FROM group_members WHERE group_id = ? AND LOWER(member_email) = ?")) {
            ps.setString(1, groupId);
            ps.setString(2, email.toLowerCase());
            return ps.executeQuery().next();
        } catch (SQLException e) {
            return false;
        }
    }

    boolean isGroupAdminOrOwner(String groupId, String email) {
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement("""
            SELECT 1 FROM group_members gm
            JOIN chat_groups g ON g.id = gm.group_id
            WHERE gm.group_id = ? AND LOWER(gm.member_email) = ?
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

    List<String> getGroupMembers(String groupId) {
        List<String> members = new ArrayList<>();
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement(
            "SELECT member_email FROM group_members WHERE group_id = ?")) {
            ps.setString(1, groupId);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) members.add(rs.getString("member_email"));
        } catch (SQLException e) {
            System.err.println("[waylink-cloud] getGroupMembers failed: " + e.getMessage());
        }
        return members;
    }

    private Principal requireSenderMatches(WebSocket socket, Frame frame, int exactFields, int senderIndex) {
        if (frame.size() != exactFields) return null;
        Principal actor = principalBySocket.get(socket);
        if (actor == null) return null;
        if (Instant.now().getEpochSecond() >= actor.jwtExpEpochSec()) {
            if (socket.isOpen()) socket.send("JWT_REFRESH_REQUIRED");
            return null;
        }
        return actor.email().equals(frame.lower(senderIndex)) ? actor : null;
    }

    /** Fans out group payloads to all online group members who have not blocked the sender (SA-05). */
    private void fanOutToGroup(String groupId, String senderEmail, String payload) {
        for (String member : getGroupMembers(groupId)) {
            if (!senderEmail.isEmpty() && member.equalsIgnoreCase(senderEmail)) continue;
            if (!senderEmail.isEmpty() && isBlockedBetween(member, senderEmail)) continue;
            sendToUser(member, payload);
        }
    }

    private Set<String> getAuthorizedOnlinePeers(String viewerEmail) {
        Set<String> visible = new HashSet<>();
        String viewer = viewerEmail == null ? "" : viewerEmail.trim().toLowerCase();
        if (viewer.isEmpty()) return visible;

        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement("""
            SELECT peer FROM (
                SELECT LOWER(TRIM(contact_email)) AS peer FROM user_contacts WHERE LOWER(TRIM(owner_email)) = ?
                UNION
                SELECT LOWER(TRIM(owner_email)) AS peer FROM user_contacts WHERE LOWER(TRIM(contact_email)) = ?
                UNION
                SELECT LOWER(TRIM(gm2.member_email)) AS peer FROM group_members gm1
                JOIN group_members gm2 ON gm1.group_id = gm2.group_id
                WHERE LOWER(TRIM(gm1.member_email)) = ?
            ) peers
            WHERE peer IS NOT NULL
              AND peer <> ?
              AND NOT EXISTS (
                  SELECT 1 FROM blocked_users bu
                  WHERE LOWER(TRIM(bu.owner_email)) = peers.peer
                    AND LOWER(TRIM(bu.blocked_email)) = ?
              )
        """)) {
            ps.setString(1, viewer);
            ps.setString(2, viewer);
            ps.setString(3, viewer);
            ps.setString(4, viewer);
            ps.setString(5, viewer);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                String peer = rs.getString(1);
                if (peer != null && isUserOnline(peer)) {
                    visible.add(peer);
                }
            }
        } catch (SQLException e) {
            System.err.println("[waylink-cloud] getAuthorizedOnlinePeers failed: " + e.getMessage());
        }
        return visible;
    }

    private boolean saveTextMessage(String msgId, String from, String to, String body, long epoch, String status) {
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement(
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

    private boolean saveMediaMeta(String msgId, String from, String to, String type, String name, String size, long epoch, String status) {
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement(
            "INSERT INTO messages (msg_id, sender_email, recipient_email, body, sent_epoch, status, media_type, media_name, media_size) VALUES (?, ?, ?, '', ?, ?, ?, ?, ?)")) {
            ps.setString(1, msgId);
            ps.setString(2, from);
            ps.setString(3, to);
            ps.setLong(4, epoch);
            ps.setString(5, status);
            ps.setString(6, type);
            ps.setString(7, name);
            ps.setString(8, size);
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            System.err.println("[waylink-cloud] saveMediaMeta failed: " + e.getMessage());
            return false;
        }
    }

    private boolean updateMessageStatusForRecipient(String msgId, String readerEmail, String status) {
        if (msgId == null || msgId.isBlank()) return false;
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement(
            "UPDATE messages SET status = ? WHERE msg_id = ? AND LOWER(recipient_email) = ? AND status <> 'READ'")) {
            ps.setString(1, status);
            ps.setString(2, msgId);
            ps.setString(3, readerEmail.toLowerCase());
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            System.err.println("[waylink-cloud] updateMessageStatus failed: " + e.getMessage());
            return false;
        }
    }
}
