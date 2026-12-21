package server;

import chatapp.JwtUtil;
import chatapp.SecurityUtil;
import org.java_websocket.WebSocket;
import server.ServerProtocol.Frame;
import server.ServerProtocol.RequestException;

import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static server.ServerProtocol.*;

/**
 * Manages authenticated socket principals, session tokens, presence filtering,
 * real-time messaging/media relay, and group/block authorization queries.
 */
final class RealtimeChatHandler {

    record Principal(long userId, String email, long sessionId, String deviceId) {}

    private final ServerDatabase db;
    private final Map<String, WebSocket> onlineByEmail = new ConcurrentHashMap<>();
    private final Map<WebSocket, Principal> principalBySocket = new ConcurrentHashMap<>();
    private final Map<Long, WebSocket> socketBySessionId = new ConcurrentHashMap<>();

    RealtimeChatHandler(ServerDatabase db) {
        this.db = db;
    }

    // ==================== SESSION & PRINCIPAL STATE ====================

    void bindPrincipal(WebSocket socket, Principal principal) {
        principalBySocket.put(socket, principal);
        onlineByEmail.put(principal.email(), socket);
        socketBySessionId.put(principal.sessionId(), socket);
    }

    void unbindSocket(WebSocket socket, boolean notifyPeers) {
        if (socket == null) return;
        Principal removed = principalBySocket.remove(socket);
        if (removed != null) {
            socketBySessionId.remove(removed.sessionId(), socket);
            onlineByEmail.remove(removed.email(), socket);
            if (notifyPeers) broadcastPresence();
        }
    }

    Principal getPrincipal(WebSocket socket) {
        return principalBySocket.get(socket);
    }

    Principal requirePrincipal(WebSocket socket) {
        Principal actor = principalBySocket.get(socket);
        if (actor == null) throw new RequestException("UNAUTHORIZED");
        return actor;
    }

    void notifySessionRevoked(long sessionId) {
        WebSocket socket = socketBySessionId.remove(sessionId);
        if (socket != null) {
            unbindSocket(socket, true);
            if (socket.isOpen()) socket.send("SESSION_REVOKED|" + sessionId);
        }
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

        bindPrincipal(socket, new Principal(userId, verifiedEmail, sessionId, activeClaims.deviceId()));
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

        long sessionId;
        try (PreparedStatement ps = conn.prepareStatement("""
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
            ps.setString(4, extractIp(socket));
            ps.setString(5, deviceName);
            ps.setTimestamp(6, expiresAt);
            ResultSet rs = ps.executeQuery();
            rs.next();
            sessionId = rs.getLong(1);
        }

        long nowSec = Instant.now().getEpochSecond();
        String accessJwt = JwtUtil.createAccessToken(db.jwtSecretKey(), String.valueOf(userId), String.valueOf(sessionId), deviceId, nowSec);
        bindPrincipal(socket, new Principal(userId, email.toLowerCase(), sessionId, deviceId));
        return encode(accessJwt) + "|" + encode(refreshToken) + "|" + sessionId + "|" + expiresAt.getTime() + "|" + boundedDays;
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

    // ==================== REAL-TIME CHAT EVENTS ====================

    void handleDirectMessage(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 6, 1);
        if (actor == null) return;

        String recipient = frame.lower(2);
        if (recipient.isEmpty() || recipient.length() > 255 || isBlockedBetween(recipient, actor.email())) return;

        long timestamp = frame.longVal(3, System.currentTimeMillis());
        String messageId = frame.id(4, 64);
        String body = frame.decodedText(5, 32_768);

        WebSocket peerSocket = onlineByEmail.get(recipient);
        String status = (peerSocket != null && peerSocket.isOpen()) ? "DELIVERED" : "SENT";
        if (!saveTextMessage(messageId, actor.email(), recipient, body, timestamp, status)) return;

        if (peerSocket != null && peerSocket.isOpen()) {
            peerSocket.send("MSG|" + actor.email() + "|" + recipient + "|" + timestamp + "|" + messageId + "|" + encode(body));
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
            WebSocket senderSocket = onlineByEmail.get(senderEmail);
            if (senderSocket != null && senderSocket.isOpen()) {
                senderSocket.send("MSG_STATUS|" + actor.email() + "|" + senderEmail + "|" + messageId + "|" + status);
            }
        }
    }

    void handlePrivateMessage(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 6, 1);
        if (actor == null) return;

        String recipient = frame.lower(2);
        if (isBlockedBetween(recipient, actor.email())) return;

        long timestamp = frame.longVal(3, System.currentTimeMillis());
        String messageId = frame.id(4, 64);
        String body = frame.decodedText(5, 32_768);

        WebSocket peerSocket = onlineByEmail.get(recipient);
        if (peerSocket != null && peerSocket.isOpen()) {
            peerSocket.send("PRIVATE_MSG|" + actor.email() + "|" + recipient + "|" + timestamp + "|" + messageId + "|" + encode(body));
        }
    }

    void handlePrivateSeen(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 4, 1);
        if (actor == null) return;

        String recipient = frame.lower(2);
        String messageId = frame.id(3, 64);
        WebSocket peerSocket = onlineByEmail.get(recipient);
        if (peerSocket != null && peerSocket.isOpen()) {
            peerSocket.send("PRIVATE_SEEN|" + actor.email() + "|" + recipient + "|" + messageId);
        }
    }

    void handleGroupMessage(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 7, 2);
        if (actor == null) return;

        String groupId = frame.id(1, 64);
        if (!isGroupMember(groupId, actor.email())) return;

        String senderName = frame.decodedText(3, 256);
        long timestamp = frame.longVal(4, System.currentTimeMillis());
        String messageId = frame.id(5, 64);
        String body = frame.decodedText(6, 32_768);
        if (!saveTextMessage(messageId, actor.email(), "group:" + groupId, body, timestamp, "DELIVERED")) return;

        String outbound = "GROUP_MSG|" + groupId + "|" + actor.email() + "|" + encode(senderName) + "|" + timestamp + "|" + messageId + "|" + encode(body);
        fanOutToGroup(groupId, actor.email(), outbound);
    }

    void handleMedia(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 9, 1);
        if (actor == null) return;

        String target = frame.lower(2);
        long timestamp = frame.longVal(3, System.currentTimeMillis());
        String messageId = frame.id(4, 64);
        String mediaType = frame.trimmed(5).toUpperCase();
        if (!ALLOWED_MEDIA_TYPES.contains(mediaType)) return;

        String fileName = sanitizeMediaFilename(frame.decodedText(6, 512));
        String encodedData = frame.raw(8);
        if (fileName == null || encodedData.length() > 35 * 1024 * 1024) return;

        byte[] rawBytes = Base64.getDecoder().decode(encodedData);
        if (rawBytes.length > 26 * 1024 * 1024) return;
        String serverSize = formatByteSize(rawBytes.length);
        String outbound = "MEDIA|" + actor.email() + "|" + target + "|" + timestamp + "|" + messageId + "|"
            + mediaType + "|" + encode(fileName) + "|" + serverSize + "|" + encodedData;

        if (target.startsWith("group:")) {
            String groupId = sanitizeId(target.substring("group:".length()), 64);
            if (!isGroupMember(groupId, actor.email())) return;
            if (!saveMediaMeta(messageId, actor.email(), target, mediaType, fileName, serverSize, timestamp)) return;
            fanOutToGroup(groupId, actor.email(), outbound);
        } else {
            if (isBlockedBetween(target, actor.email())) return;
            if (!saveMediaMeta(messageId, actor.email(), target, mediaType, fileName, serverSize, timestamp)) return;
            WebSocket peerSocket = onlineByEmail.get(target);
            if (peerSocket != null && peerSocket.isOpen()) {
                peerSocket.send(outbound);
                if (socket.isOpen()) socket.send("MSG_STATUS|" + target + "|" + actor.email() + "|" + messageId + "|DELIVERED");
            }
        }
    }

    void handleTyping(WebSocket socket, Frame frame) {
        Principal actor = requireSenderMatches(socket, frame, 4, 1);
        if (actor == null) return;

        String recipient = frame.lower(2);
        if (isBlockedBetween(recipient, actor.email())) return;

        WebSocket peerSocket = onlineByEmail.get(recipient);
        if (peerSocket != null && peerSocket.isOpen()) {
            peerSocket.send("TYPING|" + actor.email() + "|" + recipient + "|" + frame.boolVal(3));
        }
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
            for (String member : getGroupMembers(groupId)) {
                WebSocket peerSocket = onlineByEmail.get(member.toLowerCase());
                if (peerSocket != null && peerSocket.isOpen()) peerSocket.send(outbound);
            }
        } else {
            if (isBlockedBetween(target, actor.email())) return;
            WebSocket peerSocket = onlineByEmail.get(target);
            if (peerSocket != null && peerSocket.isOpen()) peerSocket.send(outbound);
        }
    }

    void broadcastProfileToContacts(WebSocket originSocket, String ownerEmail, String profileFrame) {
        for (Map.Entry<String, WebSocket> entry : onlineByEmail.entrySet()) {
            WebSocket peerSocket = entry.getValue();
            if (peerSocket != originSocket && peerSocket.isOpen() && getAuthorizedOnlinePeers(entry.getKey()).contains(ownerEmail)) {
                peerSocket.send(profileFrame);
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
        if (isBlockedBetween(recipient, actor.email()) || isBlockedBetween(actor.email(), recipient)) {
            if ("INVITE".equals(signalType) && socket.isOpen()) {
                socket.send("RTC_SIGNAL|" + recipient + "|" + actor.email() + "|" + callId + "|REJECT|" + encode("UNAVAILABLE"));
            }
            return;
        }

        String payload = frame.decodedText(5, 65_536);
        WebSocket peerSocket = onlineByEmail.get(recipient);
        if (peerSocket == null || !peerSocket.isOpen()) {
            if ("INVITE".equals(signalType) && socket.isOpen()) {
                socket.send("RTC_SIGNAL|" + recipient + "|" + actor.email() + "|" + callId + "|REJECT|" + encode("OFFLINE"));
            }
            return;
        }
        peerSocket.send("RTC_SIGNAL|" + actor.email() + "|" + recipient + "|" + callId + "|" + signalType + "|" + encode(payload));
        if ("INVITE".equals(signalType) && socket.isOpen()) {
            socket.send("RTC_SIGNAL|" + recipient + "|" + actor.email() + "|" + callId + "|RINGING|" + encode(""));
        }
    }

    // ==================== PRESENCE, GROUP & PERSISTENCE HELPERS ====================

    void sendPresenceTo(WebSocket socket) {
        Principal actor = principalBySocket.get(socket);
        if (actor == null || !socket.isOpen()) return;
        socket.send("ONLINE_LIST|" + String.join(",", getAuthorizedOnlinePeers(actor.email())));
    }

    void broadcastPresence() {
        for (Map.Entry<WebSocket, Principal> entry : principalBySocket.entrySet()) {
            WebSocket socket = entry.getKey();
            if (socket.isOpen()) {
                socket.send("ONLINE_LIST|" + String.join(",", getAuthorizedOnlinePeers(entry.getValue().email())));
            }
        }
    }

    /** Fail-closed: treats DB errors as blocked so blocked users cannot bypass restrictions. */
    boolean isBlockedBetween(String ownerEmail, String senderEmail) {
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
        return (actor != null && actor.email().equals(frame.lower(senderIndex))) ? actor : null;
    }

    private void fanOutToGroup(String groupId, String senderEmail, String payload) {
        for (String member : getGroupMembers(groupId)) {
            if (!member.equalsIgnoreCase(senderEmail)) {
                WebSocket peerSocket = onlineByEmail.get(member.toLowerCase());
                if (peerSocket != null && peerSocket.isOpen()) peerSocket.send(payload);
            }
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
                if (peer != null) {
                    WebSocket peerSocket = onlineByEmail.get(peer);
                    if (peerSocket != null && peerSocket.isOpen()) {
                        visible.add(peer);
                    }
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

    private boolean saveMediaMeta(String msgId, String from, String to, String type, String name, String size, long epoch) {
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement(
            "INSERT INTO messages (msg_id, sender_email, recipient_email, body, sent_epoch, status, media_type, media_name, media_size) VALUES (?, ?, ?, '', ?, 'DELIVERED', ?, ?, ?)")) {
            ps.setString(1, msgId);
            ps.setString(2, from);
            ps.setString(3, to);
            ps.setLong(4, epoch);
            ps.setString(5, type);
            ps.setString(6, name);
            ps.setString(7, size);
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
