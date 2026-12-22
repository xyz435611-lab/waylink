package chatapp;

import javafx.scene.paint.Color;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

public class CloudSession {

    public static final String SERVER_URL = System.getenv().getOrDefault(
        "WAYLINK_SERVER_URL",
        "wss://waylink-server.onrender.com"
    );

    public record LoginResult(Models.UserProfile user, boolean needsVerification) {}
    public record SessionsListResult(int ttlDays, List<Models.DeviceSession> sessions) {}
    public record SecretChatState(boolean active, int effectiveTtlSec) {}

    private static WaylinkSocketClient client;
    private static volatile String activeEmail = "";
    private static volatile String activeJwt = "";
    private static final java.util.concurrent.ConcurrentHashMap<String, String> E2EE_PUBKEY_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    public static synchronized WaylinkSocketClient ensureConnected() throws Exception {
        if (client != null && client.isOpen()) {
            return client;
        }
        java.net.URI uri = java.net.URI.create(SERVER_URL.trim());
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
        boolean isLoopback = "localhost".equals(host) || "127.0.0.1".equals(host) || "::1".equals(host) || "[::1]".equals(host);
        if (!"wss".equals(scheme) && !("ws".equals(scheme) && isLoopback)) {
            throw new SecurityException("Insecure WebSocket URL rejected: remote servers must use wss://");
        }
        client = new WaylinkSocketClient(SERVER_URL.trim(), "");
        boolean ok = client.connectBlocking(45, TimeUnit.SECONDS);
        if (!ok || !client.isOpen()) {
            throw new IllegalStateException("Could not connect to Waylink cloud server. Please try again.");
        }
        if (!activeEmail.isBlank() && !activeJwt.isBlank()) {
            client.authenticateSession(activeEmail, activeJwt);
            try { Thread.sleep(40); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }
        return client;
    }

    private static void setActiveAuth(String email, String jwt) {
        activeEmail = email == null ? "" : email.trim().toLowerCase();
        activeJwt = jwt == null ? "" : jwt.trim();
    }

    public static WaylinkSocketClient getClient() {
        return client;
    }

    public static void close() {
        if (client != null) {
            try { client.close(); } catch (Exception ignored) {}
            client = null;
        }
    }

    public static LoginResult login(String email, String password) throws Exception {
        WaylinkSocketClient c = ensureConnected();
        SessionStore.SavedSession existing = SessionStore.getSavedAccount(email);
        String existingJwt = (existing != null && SessionStore.shouldSkip2FA(email)) ? existing.accessJwt() : "";
        String res = c.callRpc("LOGIN",
            enc(email),
            enc(password),
            enc(SessionStore.getDeviceId()),
            enc(SessionStore.getDeviceName()),
            enc(existingJwt)
        );
        String[] f = res.split("\\|", 7);
        boolean needsCode = Boolean.parseBoolean(f[0]);
        Models.UserProfile user;
        if (!needsCode && f.length >= 7) {
            user = parseUserProfile(f[1]);
            String jwt = dec(f[2]);
            String refresh = dec(f[3]);
            long expiresAtMs = parseLongSafe(f[5], System.currentTimeMillis() + 30L * 86400_000L);
            int ttlDays = (int) parseLongSafe(f[6], 30L);
            SessionStore.saveSession(user, jwt, refresh, expiresAtMs, ttlDays);
            setActiveAuth(user.email, jwt);
            c.authenticateSession(user.email, jwt);
        } else if (f.length == 3 && !needsCode) {
            // Backward compatibility fallback during rolling server deploy
            user = parseUserProfile(f[2]);
        } else {
            user = parseUserProfile(f[f.length >= 2 ? 1 : 0]);
            if (needsCode && f.length >= 3) {
                user.pendingAuthChallenge = dec(f[2]);
            }
        }
        return new LoginResult(user, needsCode);
    }

    /** Restores the active stored session on app launch. Returns the user, or null if expired/revoked. */
    public static Models.UserProfile resume() {
        return resumeSessionInternal(SessionStore.loadActiveSession());
    }

    /** Restores a specific saved account from WelcomeView multi-account quick-login. */
    public static Models.UserProfile resumeAccount(String email) {
        return resumeSessionInternal(SessionStore.getSavedAccount(email));
    }

    private static Models.UserProfile resumeSessionInternal(SessionStore.SavedSession s) {
        if (s == null) return null;
        if (s.isSessionExpired()) {
            SessionStore.removeAccount(s.email());
            return null;
        }
        try {
            WaylinkSocketClient c = ensureConnected();
            String res = c.callRpc("RESUME",
                enc(s.accessJwt()),
                enc(s.refreshToken()),
                enc(SessionStore.getDeviceId()),
                enc(SessionStore.getDeviceName())
            );
            if (res == null || res.isBlank()) return null;
            String[] f = res.split("\\|", 6);
            if (f.length < 6) return null;
            String newJwt = dec(f[0]);
            String newRefresh = dec(f[1]);
            long expiresAtMs = parseLongSafe(f[3], s.sessionExpiresAtMs());
            int ttlDays = (int) parseLongSafe(f[4], s.ttlDays());
            Models.UserProfile user = parseUserProfile(f[5]);
            SessionStore.saveSession(user, newJwt, newRefresh, expiresAtMs, ttlDays);
            setActiveAuth(user.email, newJwt);
            c.authenticateSession(user.email, newJwt);
            return user;
        } catch (IllegalArgumentException e) {
            if (e.getMessage() != null && e.getMessage().contains("SESSION_EXPIRED")) {
                SessionStore.removeAccount(s.email());
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Rotates the 15-minute Access JWT & Refresh Token. Returns false if session expired or was revoked. */
    public static boolean refreshActiveJwt(String email) {
        SessionStore.SavedSession s = SessionStore.getSavedAccount(email);
        if (s == null || s.isSessionExpired()) {
            SessionStore.removeAccount(email);
            return false;
        }
        try {
            WaylinkSocketClient c = ensureConnected();
            String res = c.callRpc("REFRESH_JWT",
                enc(s.accessJwt()),
                enc(s.refreshToken()),
                enc(SessionStore.getDeviceId())
            );
            String[] f = res.split("\\|", 3);
            if (f.length < 3) return false;
            String newJwt = dec(f[0]);
            String newRefresh = dec(f[1]);
            long expMs = parseLongSafe(f[2], s.sessionExpiresAtMs());
            SessionStore.updateTokens(email, newJwt, newRefresh, expMs);
            setActiveAuth(email, newJwt);
            c.authenticateSession(email, newJwt);
            return true;
        } catch (IllegalArgumentException e) {
            if (e.getMessage() != null && e.getMessage().contains("SESSION_EXPIRED")) {
                SessionStore.removeAccount(email);
                return false;
            }
            return !s.isSessionExpired();
        } catch (Exception e) {
            return !s.isSessionExpired();
        }
    }

    public static String getActiveAccessJwt(String email) {
        SessionStore.SavedSession s = SessionStore.getSavedAccount(email);
        return s != null ? s.accessJwt() : "";
    }

    private static String callAuthenticatedRpc(String email, String action, String... extraEncodedArgs) throws Exception {
        SessionStore.SavedSession s = SessionStore.getSavedAccount(email);
        if (s == null || s.isSessionExpired()) {
            SessionStore.removeAccount(email);
            throw new IllegalStateException("SESSION_EXPIRED");
        }
        long nowSec = System.currentTimeMillis() / 1000L;
        if (s.exp() > 0 && nowSec + 15 >= s.exp()) {
            if (!refreshActiveJwt(email)) {
                throw new IllegalStateException("SESSION_EXPIRED");
            }
            s = SessionStore.getSavedAccount(email);
            if (s == null) throw new IllegalStateException("SESSION_EXPIRED");
        }
        WaylinkSocketClient c = ensureConnected();
        String[] fullArgs = buildAuthArgs(s.accessJwt(), extraEncodedArgs);
        try {
            return c.callRpc(action, fullArgs);
        } catch (IllegalArgumentException e) {
            if (e.getMessage() != null && e.getMessage().contains("SESSION_EXPIRED")) {
                if (refreshActiveJwt(email)) {
                    SessionStore.SavedSession refreshed = SessionStore.getSavedAccount(email);
                    if (refreshed != null) {
                        return c.callRpc(action, buildAuthArgs(refreshed.accessJwt(), extraEncodedArgs));
                    }
                }
                SessionStore.removeAccount(email);
                throw new IllegalStateException("SESSION_EXPIRED");
            }
            throw e;
        }
    }

    private static String[] buildAuthArgs(String jwt, String[] extra) {
        String[] args = new String[1 + (extra == null ? 0 : extra.length)];
        args[0] = enc(jwt);
        if (extra != null && extra.length > 0) {
            System.arraycopy(extra, 0, args, 1, extra.length);
        }
        return args;
    }

    public static SessionsListResult listSessions(String email) throws Exception {
        String res = callAuthenticatedRpc(email, "LIST_SESSIONS");
        String[] top = res.split("\\|", 2);
        int ttlDays = (int) parseLongSafe(top[0], 30L);
        List<Models.DeviceSession> list = new ArrayList<>();
        if (top.length > 1 && !top[1].isBlank()) {
            for (String item : top[1].split(";")) {
                if (item.isBlank()) continue;
                String[] f = item.split(",", 9);
                if (f.length < 8) continue;
                list.add(new Models.DeviceSession(
                    parseLongSafe(f[0], 0L),
                    dec(f[1]),
                    dec(f[2]),
                    dec(f[3]),
                    f.length > 8 ? dec(f[8]) : "",
                    parseLongSafe(f[4], 0L),
                    parseLongSafe(f[5], 0L),
                    parseLongSafe(f[6], 0L),
                    Boolean.parseBoolean(f[7])
                ));
            }
        }
        return new SessionsListResult(ttlDays, list);
    }

    public static void revokeSession(String email, long targetSessionId) throws Exception {
        callAuthenticatedRpc(email, "REVOKE_SESSION", enc(String.valueOf(targetSessionId)));
    }

    public static int revokeOtherSessions(String email) throws Exception {
        String res = callAuthenticatedRpc(email, "REVOKE_OTHER_SESSIONS");
        return (int) parseLongSafe(res, 0L);
    }

    public static long setSessionTtl(String email, int ttlDays) throws Exception {
        String res = callAuthenticatedRpc(email, "SET_SESSION_TTL", enc(String.valueOf(ttlDays)));
        String[] f = res.split("\\|", 2);
        long newExp = parseLongSafe(f[0], System.currentTimeMillis() + ttlDays * 86400_000L);
        int confirmedDays = f.length > 1 ? (int) parseLongSafe(f[1], ttlDays) : ttlDays;
        SessionStore.updateSessionExpiry(email, newExp, confirmedDays);
        return newExp;
    }

    /** Check if 2FA should be skipped for the given email (same IP, within 5 days) */
    public static boolean shouldSkip2FA(String email) {
        return SessionStore.shouldSkip2FA(email);
    }

    /** Detaches active auto-login without revoking saved tokens so user can switch/add accounts on WelcomeView. */
    public static void switchAccount() {
        setActiveAuth("", "");
        SessionStore.clearActiveOnly();
    }

    /** Revokes and clears a specific account's stored session (called on explicit log out or remove account). */
    public static void logout(String email) {
        SessionStore.SavedSession s = SessionStore.getSavedAccount(email);
        String tokenOrEmail = (s != null && !s.accessJwt().isBlank()) ? s.accessJwt() : (email == null ? "" : email);
        if (email != null && email.trim().equalsIgnoreCase(activeEmail)) {
            setActiveAuth("", "");
        }
        SessionStore.removeAccount(email);
        new Thread(() -> {
            try { ensureConnected().callRpc("LOGOUT", enc(tokenOrEmail)); } catch (Exception ignored) {}
        }).start();
    }

    private static long parseLongSafe(String raw, long fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try { return Long.parseLong(raw.trim()); } catch (NumberFormatException e) { return fallback; }
    }

    public static Models.UserProfile register(String email, String password, String username,
                                              String phone, String country, String bio,
                                              String avatarPath) throws Exception {
        WaylinkSocketClient c = ensureConnected();
        String avatarB64 = readAvatarB64(avatarPath);
        String res = c.callRpc("REGISTER", enc(email), enc(password), enc(username),
            enc(phone), enc(country), enc(bio), avatarB64);
        String[] parts = res.split("\\|", 2);
        Models.UserProfile user = parseUserProfile(parts[0]);
        if (parts.length > 1) {
            user.pendingAuthChallenge = dec(parts[1]);
        }
        return user;
    }

    public static boolean verifyCode(String email, String code, String challengeToken) throws Exception {
        WaylinkSocketClient c = ensureConnected();
        String res = c.callRpc("VERIFY",
            enc(email),
            enc(code),
            enc(SessionStore.getDeviceId()),
            enc(SessionStore.getDeviceName()),
            enc(challengeToken == null ? "" : challengeToken)
        );
        // Server replies: VERIFIED|encJwt|encRefresh|sid|expiresAtMs|ttlDays|serializedUser
        String[] f = res.split("\\|", 7);
        boolean ok = "VERIFIED".equals(f[0]);
        if (ok && f.length >= 7) {
            String jwt = dec(f[1]);
            String refresh = dec(f[2]);
            long expiresAtMs = parseLongSafe(f[4], System.currentTimeMillis() + 30L * 86400_000L);
            int ttlDays = (int) parseLongSafe(f[5], 30L);
            Models.UserProfile user = parseUserProfile(f[6]);
            SessionStore.saveSession(user, jwt, refresh, expiresAtMs, ttlDays);
            setActiveAuth(user.email, jwt);
            c.authenticateSession(user.email, jwt);
        }
        return ok;
    }

    public static void resendCode(String email, String challengeToken) throws Exception {
        ensureConnected().callRpc("RESEND", enc(email), enc(challengeToken == null ? "" : challengeToken));
    }

    public static void requestPasswordReset(String email) throws Exception {
        ensureConnected().callRpc("FORGOT_PASSWORD", enc(email));
    }

    public static String verifyResetCode(String email, String code) throws Exception {
        String res = ensureConnected().callRpc("VERIFY_RESET_CODE", enc(email), enc(code));
        return dec(res);
    }

    public static void resetPassword(String email, String resetToken, String newPassword) throws Exception {
        ensureConnected().callRpc("RESET_PASSWORD", enc(email), enc(resetToken), enc(newPassword));
    }

    public static void logCall(String callId, String peerEmail, boolean outgoing, String callType,
                               String outcome, long startedAtMs, int durationSec) {
        new Thread(() -> {
            try {
                ensureConnected().callRpc("LOG_CALL",
                    enc(callId),
                    enc(peerEmail),
                    String.valueOf(outgoing),
                    enc(callType),
                    enc(outcome),
                    String.valueOf(startedAtMs),
                    String.valueOf(Math.max(0, durationSec))
                );
            } catch (Exception ignored) {}
        }, "waylink-log-call").start();
    }

    public static List<Models.CallRecord> loadCallHistory(String peerEmailOrNull) {
        List<Models.CallRecord> list = new ArrayList<>();
        try {
            String filter = peerEmailOrNull == null ? "" : peerEmailOrNull.trim().toLowerCase();
            String res = ensureConnected().callRpc("LOAD_CALLS", enc(filter));
            if (res == null || res.isBlank()) return list;
            for (String item : res.split(";")) {
                if (item.isBlank()) continue;
                String[] f = item.split(",", 11);
                if (f.length < 10) continue;
                String callId = dec(f[0]);
                String peerEmail = dec(f[1]);
                String peerName = dec(f[2]);
                String peerUsername = dec(f[3]);
                String colorHex = dec(f[4]);
                boolean outgoing = Boolean.parseBoolean(f[5]);
                String callType = dec(f[6]);
                String outcome = dec(f[7]);
                long startedAt = parseLongSafe(f[8], 0L);
                int duration = (int) parseLongSafe(f[9], 0L);
                String avatarB64 = f.length > 10 ? f[10] : "";
                String avatarPath = saveAvatarIfPresent(peerEmail, avatarB64);
                Color color = colorHex.startsWith("#") ? Color.web(colorHex) : Color.web("#6415D5");
                list.add(new Models.CallRecord(
                    callId, peerEmail, peerName, peerUsername, avatarPath, color,
                    outgoing, callType, outcome, startedAt, duration
                ));
            }
        } catch (Exception ignored) {}
        return list;
    }

    public static void clearCallHistory() {
        try { ensureConnected().callRpc("CLEAR_CALLS"); } catch (Exception ignored) {}
    }

    public static Models.Contact findUser(String query, String excludeEmail) {
        try {
            String res = ensureConnected().callRpc("FIND_USER", enc(query), enc(excludeEmail));
            return parseContact(res);
        } catch (Exception e) {
            return null;
        }
    }

    public static void addContact(String ownerEmail, String contactEmail) {
        try { ensureConnected().callRpc("ADD_CONTACT", enc(ownerEmail), enc(contactEmail)); } catch (Exception ignored) {}
    }

    public static void removeContact(String ownerEmail, String contactEmail) {
        try { ensureConnected().callRpc("REMOVE_CONTACT", enc(ownerEmail), enc(contactEmail)); } catch (Exception ignored) {}
    }

    public static List<Models.Contact> loadContacts(String ownerEmail) {
        List<Models.Contact> list = new ArrayList<>();
        try {
            String res = ensureConnected().callRpc("LOAD_CONTACTS", enc(ownerEmail));
            if (res != null && !res.isBlank()) {
                for (String item : res.split(";")) {
                    if (!item.isBlank()) list.add(parseContact(item));
                }
            }
        } catch (Exception ignored) {}
        return list;
    }

    public static void updatePrivacy(String email, boolean twoFactor, boolean hidePhone) {
        new Thread(() -> {
            try {
                ensureConnected().callRpc("UPDATE_PRIVACY", enc(email), String.valueOf(twoFactor), String.valueOf(hidePhone));
            } catch (Exception ignored) {}
        }).start();
    }

    public static int getSecretChatTimerSeconds() {
        try {
            String res = ensureConnected().callRpc("GET_SECRET_TIMER");
            if (res != null && !res.isBlank()) {
                int v = Integer.parseInt(res.trim());
                if (v > 0) return v;
            }
        } catch (Exception ignored) {}
        return 300;
    }

    public static void setSecretChatTimerSeconds(int seconds) {
        new Thread(() -> {
            try {
                ensureConnected().callRpc("SET_SECRET_TIMER", String.valueOf(seconds));
            } catch (Exception ignored) {}
        }).start();
    }

    public static void registerE2eePublicKey(String pubKeyB64) {
        if (pubKeyB64 == null || pubKeyB64.isBlank()) return;
        try {
            ensureConnected().callRpc("REGISTER_E2EE_KEY", enc(pubKeyB64.trim()));
        } catch (Exception ignored) {}
    }

    public static String getPeerE2eePublicKey(String peerEmail, boolean forceRefresh) {
        if (peerEmail == null || peerEmail.isBlank()) return "";
        String norm = peerEmail.trim().toLowerCase();
        if (!forceRefresh) {
            String cached = E2EE_PUBKEY_CACHE.get(norm);
            if (cached != null && !cached.isBlank()) return cached;
        }
        try {
            String res = ensureConnected().callRpc("GET_E2EE_KEY", enc(norm));
            String key = dec(res).trim();
            if (!key.isBlank()) {
                E2EE_PUBKEY_CACHE.put(norm, key);
            }
            return key;
        } catch (Exception e) {
            return "";
        }
    }

    public static Map<String, String> getGroupE2eePublicKeys(String groupId) {
        Map<String, String> result = new LinkedHashMap<>();
        if (groupId == null || groupId.isBlank()) return result;
        String target = groupId.startsWith("group:") ? groupId : ("group:" + groupId);
        try {
            String res = ensureConnected().callRpc("GET_E2EE_KEY", enc(target));
            if (res == null || res.isBlank()) return result;
            for (String item : res.split(";")) {
                if (item.isBlank()) continue;
                String[] f = item.split(",", 2);
                if (f.length == 2) {
                    String member = dec(f[0]).trim().toLowerCase();
                    String pubKey = dec(f[1]).trim();
                    if (!member.isEmpty() && !pubKey.isEmpty()) {
                        result.put(member, pubKey);
                        E2EE_PUBKEY_CACHE.put(member, pubKey);
                    }
                }
            }
        } catch (Exception ignored) {}
        return result;
    }

    public static SecretChatState getSecretChatState(String peerEmail) {
        if (peerEmail == null || peerEmail.isBlank() || peerEmail.startsWith("group:")) {
            return new SecretChatState(false, 300);
        }
        try {
            String res = ensureConnected().callRpc("GET_SECRET_CHAT_STATE", enc(peerEmail.trim().toLowerCase()));
            if (res != null && !res.isBlank()) {
                String[] f = res.split("\\|", 2);
                boolean active = Boolean.parseBoolean(f[0].trim());
                int ttl = f.length > 1 ? (int) parseLongSafe(f[1], 300L) : 300;
                return new SecretChatState(active, ttl > 0 ? ttl : 300);
            }
        } catch (Exception ignored) {}
        return new SecretChatState(false, 300);
    }

    public static List<Models.Message> loadSecretMessages(String userA, String userB) {
        List<Models.Message> list = new ArrayList<>();
        try {
            String res = ensureConnected().callRpc("LOAD_SECRET_MESSAGES", enc(userA), enc(userB));
            if (res == null || res.isBlank()) return list;
            for (String item : res.split(";")) {
                if (item.isBlank()) continue;
                String[] f = item.split(",", 6);
                if (f.length < 5) continue;
                String msgId = dec(f[0]);
                String sender = dec(f[1]);
                boolean outgoing = sender.equalsIgnoreCase(userA);
                String body = dec(f[2]);
                long epoch = Long.parseLong(f[3]);
                long expiresAt = Long.parseLong(f[4]);
                Models.Message m = new Models.Message(msgId, "", epoch, outgoing, Models.DeliveryStatus.DELIVERED);
                Models.Message.decodeWireBody(body, m);
                m.senderName = sender;
                m.isPrivate = true;
                m.expiresAtEpochMs = expiresAt;
                m.edited = f.length > 5 && Boolean.parseBoolean(f[5]);
                list.add(m);
            }
        } catch (Exception ignored) {}
        return list;
    }

    public static void blockUser(String ownerEmail, String targetEmail) {
        try { ensureConnected().callRpc("BLOCK_USER", enc(ownerEmail), enc(targetEmail)); } catch (Exception ignored) {}
    }

    public static void unblockUser(String ownerEmail, String targetEmail) {
        try { ensureConnected().callRpc("UNBLOCK_USER", enc(ownerEmail), enc(targetEmail)); } catch (Exception ignored) {}
    }

    public static List<Models.Contact> loadBlocked(String ownerEmail) {
        List<Models.Contact> list = new ArrayList<>();
        try {
            String res = ensureConnected().callRpc("LOAD_BLOCKED", enc(ownerEmail));
            if (res != null && !res.isBlank()) {
                for (String item : res.split(";")) {
                    if (!item.isBlank()) {
                        Models.Contact c = parseContact(item);
                        c.blocked = true;
                        list.add(c);
                    }
                }
            }
        } catch (Exception ignored) {}
        return list;
    }

    public static String createGroup(String ownerEmail, String name, List<String> memberEmails) throws Exception {
        String joined = String.join(",", memberEmails);
        return ensureConnected().callRpc("CREATE_GROUP", enc(ownerEmail), enc(name), enc(joined));
    }

    public static void addGroupMember(String groupId, String memberEmail) {
        try { ensureConnected().callRpc("ADD_GROUP_MEMBER", enc(groupId), enc(memberEmail)); } catch (Exception ignored) {}
    }

    public static void leaveGroup(String memberEmail, String groupId) {
        try { ensureConnected().callRpc("LEAVE_GROUP", enc(groupId), enc(memberEmail)); } catch (Exception ignored) {}
    }

    public static List<Models.Contact> loadGroups(String email) {
        List<Models.Contact> groups = new ArrayList<>();
        try {
            String res = ensureConnected().callRpc("LOAD_GROUPS", enc(email));
            if (res != null && !res.isBlank()) {
                for (String item : res.split(";")) {
                    if (item.isBlank()) continue;
                    String[] p = item.split(",", 3);
                    if (p.length < 3) continue;
                    String gid = dec(p[0]);
                    String gname = dec(p[1]);
                    List<String> mems = Arrays.asList(dec(p[2]).split(","));
                    groups.add(Models.Contact.group(gid, gname, mems));
                }
            }
        } catch (Exception ignored) {}
        return groups;
    }

    public static List<Models.Message> loadMessages(String userA, String userB) {
        List<Models.Message> list = new ArrayList<>();
        try {
            String res = ensureConnected().callRpc("LOAD_MESSAGES", enc(userA), enc(userB));
            if (res == null || res.isBlank()) return list;
            for (String item : res.split(";")) {
                if (item.isBlank()) continue;
                String[] f = item.split(",", 9);
                if (f.length < 8) continue;
                String msgId = dec(f[0]);
                String sender = dec(f[1]);
                boolean outgoing = sender.equalsIgnoreCase(userA);
                String body = dec(f[2]);
                long epoch = Long.parseLong(f[3]);
                String stStr = dec(f[4]);
                Models.DeliveryStatus st = "READ".equals(stStr) ? Models.DeliveryStatus.READ
                    : ("DELIVERED".equals(stStr) ? Models.DeliveryStatus.DELIVERED : Models.DeliveryStatus.SENT);
                String mediaType = dec(f[5]);
                String mediaName = dec(f[6]);
                String mediaSize = dec(f[7]);
                boolean edited = f.length > 8 && Boolean.parseBoolean(f[8]);
                if (!mediaType.isBlank()) {
                    String localPath = MediaStorageManager.findSavedMedia(mediaName, mediaType);
                    Models.Message m = Models.Message.media(msgId, mediaType, mediaName, mediaSize, localPath, epoch, outgoing, st, Color.web("#6415D5"));
                    m.senderName = sender;
                    list.add(m);
                } else {
                    Models.Message m = new Models.Message(msgId, "", epoch, outgoing, st);
                    Models.Message.decodeWireBody(body, m);
                    m.senderName = sender;
                    m.edited = edited;
                    list.add(m);
                }
            }
        } catch (Exception ignored) {}
        return list;
    }

    public static boolean deleteChatHistory(String peerId) {
        try {
            ensureConnected().callRpc("DELETE_CHAT_HISTORY", enc(peerId));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean deleteMessage(String msgId, String peerId, boolean isPrivate) {
        try {
            ensureConnected().callRpc("DELETE_MESSAGE", enc(msgId), enc(peerId), String.valueOf(isPrivate));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean editMessage(String msgId, String peerId, String newWireBody, boolean isPrivate) {
        try {
            ensureConnected().callRpc("EDIT_MESSAGE", enc(msgId), enc(peerId), enc(newWireBody), String.valueOf(isPrivate));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static void updateProfile(Models.UserProfile user) {
        new Thread(() -> {
            try {
                WaylinkSocketClient c = ensureConnected();
                String avatarB64 = readAvatarB64(user.avatarPath);
                c.callRpc("UPDATE_PROFILE", enc(user.email), enc(user.firstName), enc(user.lastName),
                    enc(user.phone), enc(user.username), enc(user.country), enc(user.bio), avatarB64);
                c.broadcastProfileUpdate(user);
            } catch (Exception ignored) {}
        }).start();
    }

    private static Models.UserProfile parseUserProfile(String serialized) {
        String[] f = serialized.split(",", 12);
        String email = dec(f[0]);
        String first = dec(f[1]);
        String last = dec(f[2]);
        String phone = dec(f[3]);
        String username = dec(f[4]);
        String country = dec(f[5]);
        String bio = dec(f[6]);
        String colorHex = dec(f[7]);
        boolean verified = Boolean.parseBoolean(f[8]);
        boolean twoFactor = f.length > 9 ? Boolean.parseBoolean(f[9]) : true;
        boolean hidePhone = f.length > 10 ? Boolean.parseBoolean(f[10]) : false;
        String avatarB64 = f.length > 11 ? f[11] : "";
        String avatarPath = saveAvatarIfPresent(email, avatarB64);
        Color color = colorHex.startsWith("#") ? Color.web(colorHex) : Color.web("#6415D5");
        return new Models.UserProfile(first, last, email, phone, username, country, bio, avatarPath, color, verified, twoFactor, hidePhone);
    }

    private static Models.Contact parseContact(String serialized) {
        String[] f = serialized.split(",", 14);
        Models.UserProfile u = parseUserProfile(serialized);
        Models.Contact c = new Models.Contact(
            u.email, u.firstName, u.lastName, u.phone, u.phone,
            u.country, u.bio, u.username, u.avatarPath,
            "offline", false, 0, u.avatarColor
        );
        c.hidePhone = u.hidePhone;
        if (f.length > 12) {
            c.blocked = Boolean.parseBoolean(f[12]);
        }
        if (f.length > 13) {
            c.blockedByPeer = Boolean.parseBoolean(f[13]);
        }
        return c;
    }

    private static String readAvatarB64(String path) {
        if (path == null || path.isBlank()) return "";
        // SA-13: Re-encode avatar to sanitized PNG to strip EXIF/GPS metadata & validate image format
        byte[] cleanPng = MediaHelper.sanitizeAvatarToPngBytes(path);
        if (cleanPng != null && cleanPng.length > 0 && cleanPng.length <= 3 * 1024 * 1024) {
            return Base64.getEncoder().encodeToString(cleanPng);
        }
        return "";
    }

    private static String saveAvatarIfPresent(String email, String b64) {
        if (b64 == null || b64.isBlank() || b64.length() > 4 * 1024 * 1024 + 64) return "";
        try {
            byte[] decoded = Base64.getDecoder().decode(b64);
            if (decoded.length > 3 * 1024 * 1024) return "";
            return MediaStorageManager.saveAvatarBytes(email, decoded);
        } catch (Exception e) {
            return "";
        }
    }

    private static String enc(String s) {
        return Base64.getEncoder().encodeToString((s == null ? "" : s).getBytes(StandardCharsets.UTF_8));
    }

    private static String dec(String s) {
        if (s == null || s.isEmpty()) return "";
        return new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
    }
}
