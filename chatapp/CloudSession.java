package chatapp;

import javafx.scene.paint.Color;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;

public class CloudSession {

    public static final String SERVER_URL = System.getenv().getOrDefault(
        "WAYLINK_SERVER_URL",
        "wss://waylink-server.onrender.com"
    );

    public record LoginResult(Models.UserProfile user, boolean needsVerification) {}

    private static WaylinkSocketClient client;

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
        return client;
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
        String res = c.callRpc("LOGIN", enc(email), enc(password));
        // Server replies: needsCode|sessionToken|user  (token empty when OTP required)
        String[] f = res.split("\\|", 3);
        boolean needsCode = Boolean.parseBoolean(f[0]);
        String token = f.length > 2 ? f[1] : "";
        Models.UserProfile user = parseUserProfile(f[f.length - 1]);
        if (!needsCode && token != null && !token.isBlank()) {
            SessionStore.save(user.email, token);
        }
        // Only skip 2FA when a valid server-verified token exists for this exact email & IP within 5 days
        if (needsCode && user.twoFactorEnabled && SessionStore.shouldSkip2FA(user.email)) {
            Models.UserProfile resumed = resume();
            if (resumed != null && resumed.email != null && resumed.email.equalsIgnoreCase(user.email)) {
                needsCode = false;
            }
        }
        return new LoginResult(user, needsCode);
    }

    /** Restores a stored session after an app restart. Returns the user, or null. */
    public static Models.UserProfile resume() {
        String[] sess = SessionStore.load();
        if (sess == null) return null;
        try {
            WaylinkSocketClient c = ensureConnected();
            String res = c.callRpc("RESUME", enc(sess[0]), enc(sess[1]));
            if (res == null || res.isBlank() || "OK".equals(res)) return null;
            Models.UserProfile user = parseUserProfile(res);
            SessionStore.save(user.email, sess[1]);
            return user;
        } catch (Exception e) {
            return null;
        }
    }

    /** Check if 2FA should be skipped for the given email (same IP, within 5 days) */
    public static boolean shouldSkip2FA(String email) {
        return SessionStore.shouldSkip2FA(email);
    }

    /** Clears the stored session (called on explicit log out). */
    public static void logout(String email) {
        SessionStore.clear();
        new Thread(() -> {
            try { ensureConnected().callRpc("LOGOUT", enc(email)); } catch (Exception ignored) {}
        }).start();
    }

    public static Models.UserProfile register(String email, String password, String username,
                                              String phone, String country, String bio,
                                              String avatarPath) throws Exception {
        WaylinkSocketClient c = ensureConnected();
        String avatarB64 = readAvatarB64(avatarPath);
        String res = c.callRpc("REGISTER", enc(email), enc(password), enc(username),
            enc(phone), enc(country), enc(bio), avatarB64);
        return parseUserProfile(res);
    }

    public static boolean verifyCode(String email, String code) throws Exception {
        String res = ensureConnected().callRpc("VERIFY", enc(email), enc(code));
        // Server replies: VERIFIED|sessionToken
        String[] f = res.split("\\|", 2);
        boolean ok = "VERIFIED".equals(f[0]);
        if (ok && f.length > 1 && !f[1].isBlank()) {
            SessionStore.save(email, f[1]);
        }
        return ok;
    }

    public static void resendCode(String email) throws Exception {
        ensureConnected().callRpc("RESEND", enc(email));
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
                String[] f = item.split(",", 8);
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
                if (!mediaType.isBlank()) {
                    Models.Message m = Models.Message.media(msgId, mediaType, mediaName, mediaSize, "", epoch, outgoing, st, Color.web("#6415D5"));
                    m.senderName = sender;
                    list.add(m);
                } else {
                    Models.Message m = new Models.Message(msgId, body, epoch, outgoing, st);
                    m.senderName = sender;
                    list.add(m);
                }
            }
        } catch (Exception ignored) {}
        return list;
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
        String[] f = serialized.split(",", 13);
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
        return c;
    }

    private static String readAvatarB64(String path) {
        if (path == null || path.isBlank()) return "";
        try {
            File f = new File(path);
            if (f.exists() && f.length() <= 3 * 1024 * 1024) {
                return Base64.getEncoder().encodeToString(Files.readAllBytes(f.toPath()));
            }
        } catch (Exception ignored) {}
        return "";
    }

    private static String saveAvatarIfPresent(String email, String b64) {
        if (b64 == null || b64.isBlank() || b64.length() > 4 * 1024 * 1024 + 64) return "";
        try {
            byte[] decoded = Base64.getDecoder().decode(b64);
            if (decoded.length > 3 * 1024 * 1024) return "";
            Path baseDir = Path.of("chatapp_media").toAbsolutePath().normalize();
            Files.createDirectories(baseDir);
            String safeId = (email == null ? "user" : email).replaceAll("[^a-zA-Z0-9._-]", "_");
            while (safeId.startsWith(".")) safeId = safeId.substring(1);
            if (safeId.isEmpty()) safeId = "user";
            Path out = baseDir.resolve("avatar_" + safeId + ".png").normalize();
            if (!out.startsWith(baseDir)) {
                throw new SecurityException("Blocked path traversal in avatar filename.");
            }
            Files.write(out, decoded);
            return out.toString();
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
