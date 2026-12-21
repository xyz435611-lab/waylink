package chatapp;

import javafx.application.Platform;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

public class WaylinkSocketClient extends WebSocketClient {

    @FunctionalInterface
    public interface DirectMessageHandler {
        void onDirectMessage(String fromEmail, String msgId, long timestamp, String text, boolean isPrivate);
    }

    @FunctionalInterface
    public interface GroupMessageHandler {
        void onGroupMessage(String groupId, String fromEmail, String fromName, String msgId, long timestamp, String text);
    }

    @FunctionalInterface
    public interface MessageStatusHandler {
        void onStatus(String fromUser, String msgId, Models.DeliveryStatus status);
    }

    @FunctionalInterface
    public interface PrivateSeenHandler {
        void onPrivateSeen(String fromUser, String msgId);
    }

    @FunctionalInterface
    public interface PinHandler {
        void onPin(String chatKey, String previewText);
    }

    @FunctionalInterface
    public interface TypingHandler {
        void onTyping(String fromEmail, boolean isTyping);
    }

    @FunctionalInterface
    public interface MediaHandler {
        void onMediaReceived(String chatKey, String fromEmail, String msgId, long timestamp, String mediaType, String fileName, String fileSize, String savedPath);
    }

    @FunctionalInterface
    public interface ProfileUpdateHandler {
        void onProfileUpdated(String email, String firstName, String lastName, String username, String bio, String savedAvatarPath);
    }

    @FunctionalInterface
    public interface RtcSignalHandler {
        void onRtcSignal(String fromEmail, String callId, String signalType, String payload);
    }

    private static final int MAX_MEDIA_BYTES = 25 * 1024 * 1024;
    private static final int MAX_AVATAR_BYTES = 3 * 1024 * 1024;
    private static final Set<String> BLOCKED_EXTENSIONS = Set.of(
        ".exe", ".bat", ".cmd", ".ps1", ".vbs", ".vbe", ".js", ".jse", ".wsf", ".wsh",
        ".msi", ".msp", ".scr", ".com", ".pif", ".lnk", ".hta", ".jar", ".reg", ".dll", ".cpl"
    );

    public static boolean isDangerousFileName(String name) {
        if (name == null) return true;
        String lower = name.trim().toLowerCase();
        while (lower.endsWith(".") || lower.endsWith(" ")) {
            lower = lower.substring(0, lower.length() - 1);
        }
        for (String ext : BLOCKED_EXTENSIONS) {
            if (lower.endsWith(ext)) return true;
        }
        return false;
    }

    private static String sanitizeToken(String s) {
        if (s == null) return "";
        return s.replace("|", "").replace("\r", "").replace("\n", "").trim();
    }

    private final String userEmail;
    private volatile String accessJwt = "";
    private Consumer<Set<String>> onOnlineListUpdate;
    private DirectMessageHandler onDirectMessage;
    private GroupMessageHandler onGroupMessage;
    private MessageStatusHandler onMessageStatus;
    private PrivateSeenHandler onPrivateSeen;
    private PinHandler onPin;
    private TypingHandler onTyping;
    private MediaHandler onMedia;
    private ProfileUpdateHandler onProfileUpdate;
    private Runnable onConnectedStatus;
    private Runnable onSessionRevoked;
    private Runnable onJwtRefreshRequired;
    private RtcSignalHandler onRtcSignal;
    private final Map<String, CompletableFuture<String>> pendingRpcs = new ConcurrentHashMap<>();

    public WaylinkSocketClient(String serverUri, String userEmail) throws Exception {
        super(new URI(serverUri));
        this.userEmail = userEmail == null ? "" : userEmail.trim().toLowerCase();
    }

    public void setAccessJwt(String accessJwt) {
        this.accessJwt = accessJwt == null ? "" : accessJwt.trim();
    }

    public void setSessionCallbacks(Runnable onSessionRevoked, Runnable onJwtRefreshRequired) {
        this.onSessionRevoked = onSessionRevoked;
        this.onJwtRefreshRequired = onJwtRefreshRequired;
    }

    public void setRtcSignalHandler(RtcSignalHandler onRtcSignal) {
        this.onRtcSignal = onRtcSignal;
    }

    public void setHandlers(Consumer<Set<String>> onOnlineListUpdate,
                            DirectMessageHandler onDirectMessage,
                            GroupMessageHandler onGroupMessage,
                            MessageStatusHandler onMessageStatus,
                            PrivateSeenHandler onPrivateSeen,
                            PinHandler onPin,
                            TypingHandler onTyping,
                            MediaHandler onMedia,
                            ProfileUpdateHandler onProfileUpdate,
                            Runnable onConnectedStatus) {
        this.onOnlineListUpdate = onOnlineListUpdate;
        this.onDirectMessage = onDirectMessage;
        this.onGroupMessage = onGroupMessage;
        this.onMessageStatus = onMessageStatus;
        this.onPrivateSeen = onPrivateSeen;
        this.onPin = onPin;
        this.onTyping = onTyping;
        this.onMedia = onMedia;
        this.onProfileUpdate = onProfileUpdate;
        this.onConnectedStatus = onConnectedStatus;
    }

    @Override
    public void onOpen(ServerHandshake handshakedata) {
        if (userEmail != null && !userEmail.isEmpty()) {
            if (accessJwt != null && !accessJwt.isEmpty()) {
                send("AUTH|" + sanitizeToken(userEmail) + "|" + sanitizeToken(accessJwt));
            } else {
                send("AUTH|" + sanitizeToken(userEmail));
            }
            send("GET_ONLINE");
        }
        if (onConnectedStatus != null) {
            Platform.runLater(onConnectedStatus);
        }
    }

    public String callRpc(String action, String... encodedArgs) throws Exception {
        String reqId = UUID.randomUUID().toString().substring(0, 8);
        CompletableFuture<String> fut = new CompletableFuture<>();
        pendingRpcs.put(reqId, fut);
        StringBuilder sb = new StringBuilder("REQ|").append(reqId).append("|").append(action);
        for (String arg : encodedArgs) {
            sb.append("|").append(arg == null ? "" : arg);
        }
        send(sb.toString());
        try {
            return fut.get(60, TimeUnit.SECONDS);
        } finally {
            pendingRpcs.remove(reqId);
        }
    }

    public void authenticateSession(String email) {
        authenticateSession(email, this.accessJwt);
    }

    public void authenticateSession(String email, String jwt) {
        this.accessJwt = jwt == null ? "" : jwt.trim();
        if (isOpen() && email != null && !email.isBlank()) {
            if (!this.accessJwt.isEmpty()) {
                send("AUTH|" + sanitizeToken(email).toLowerCase() + "|" + sanitizeToken(this.accessJwt));
            } else {
                send("AUTH|" + sanitizeToken(email).toLowerCase());
            }
            send("GET_ONLINE");
        }
    }

    @Override
    public void onMessage(String message) {
        if (message == null) return;
        try {
            handleIncomingMessage(message);
        } catch (Exception ignored) {
            // Safely drop malformed or maliciously crafted frames without terminating receive thread
        }
    }

    private void handleIncomingMessage(String message) {
        String[] parts = message.split("\\|", 10);
        String cmd = parts[0];

        if ("RES".equals(cmd) && parts.length >= 4) {
            String reqId = parts[1];
            String status = parts[2];
            String payload = message.substring(cmd.length() + 1 + reqId.length() + 1 + status.length() + 1);
            CompletableFuture<String> fut = pendingRpcs.remove(reqId);
            if (fut != null) {
                if ("OK".equals(status)) fut.complete(payload);
                else fut.completeExceptionally(new IllegalArgumentException(decodeStr(payload)));
            }
        } else if ("SESSION_REVOKED".equals(cmd)) {
            if (onSessionRevoked != null) {
                Platform.runLater(onSessionRevoked);
            }
        } else if ("JWT_REFRESH_REQUIRED".equals(cmd)) {
            if (onJwtRefreshRequired != null) {
                onJwtRefreshRequired.run();
            }
        } else if ("ONLINE_LIST".equals(cmd)) {
            Set<String> online = new HashSet<>();
            if (parts.length >= 2 && !parts[1].isEmpty()) {
                Arrays.stream(parts[1].split(","))
                    .map(String::trim).map(String::toLowerCase).filter(s -> !s.isEmpty())
                    .forEach(online::add);
            }
            if (onOnlineListUpdate != null) Platform.runLater(() -> onOnlineListUpdate.accept(online));
        } else if ("MSG".equals(cmd) && parts.length >= 6) {
            String fromEmail = parts[1].trim().toLowerCase();
            long epoch = parseEpoch(parts[3]);
            String msgId = parts[4];
            String text = decodeStr(parts[5]);
            if (onDirectMessage != null) {
                Platform.runLater(() -> onDirectMessage.onDirectMessage(fromEmail, msgId, epoch, text, false));
            }
        } else if ("PRIVATE_MSG".equals(cmd) && parts.length >= 6) {
            String fromEmail = parts[1].trim().toLowerCase();
            long epoch = parseEpoch(parts[3]);
            String msgId = parts[4];
            String text = decodeStr(parts[5]);
            if (onDirectMessage != null) {
                Platform.runLater(() -> onDirectMessage.onDirectMessage(fromEmail, msgId, epoch, text, true));
            }
        } else if ("PRIVATE_SEEN".equals(cmd) && parts.length >= 4) {
            String fromUser = parts[1].trim().toLowerCase();
            String msgId = parts[3];
            if (onPrivateSeen != null) Platform.runLater(() -> onPrivateSeen.onPrivateSeen(fromUser, msgId));
        } else if ("MSG_STATUS".equals(cmd) && parts.length >= 5) {
            String fromUser = parts[1].trim().toLowerCase();
            String msgId = parts[3];
            Models.DeliveryStatus st = "READ".equals(parts[4]) ? Models.DeliveryStatus.READ : Models.DeliveryStatus.DELIVERED;
            if (onMessageStatus != null) Platform.runLater(() -> onMessageStatus.onStatus(fromUser, msgId, st));
        } else if ("GROUP_MSG".equals(cmd) && parts.length >= 7) {
            String groupId = parts[1].trim();
            String fromEmail = parts[2].trim().toLowerCase();
            String fromName = decodeStr(parts[3]);
            long epoch = parseEpoch(parts[4]);
            String msgId = parts[5];
            String text = decodeStr(parts[6]);
            if (onGroupMessage != null) {
                Platform.runLater(() -> onGroupMessage.onGroupMessage(groupId, fromEmail, fromName, msgId, epoch, text));
            }
        } else if ("TYPING".equals(cmd) && parts.length >= 4) {
            String fromEmail = parts[1].trim().toLowerCase();
            boolean typing = Boolean.parseBoolean(parts[3]);
            if (onTyping != null) Platform.runLater(() -> onTyping.onTyping(fromEmail, typing));
        } else if ("PIN_MSG".equals(cmd) && parts.length >= 4) {
            String fromEmail = parts[1].trim().toLowerCase();
            String toKey = parts[2].trim().toLowerCase();
            String chatKey = toKey.startsWith("group:") ? toKey : fromEmail;
            String preview = decodeStr(parts[3]);
            if (onPin != null) Platform.runLater(() -> onPin.onPin(chatKey, preview));
        } else if ("MEDIA".equals(cmd) && parts.length >= 9) {
            String fromEmail = parts[1].trim().toLowerCase();
            String toKey = parts[2].trim().toLowerCase();
            long epoch = parseEpoch(parts[3]);
            String msgId = parts[4];
            String mediaType = parts[5];
            String fileName = decodeStr(parts[6]);
            String fileSize = parts[7];
            if (isDangerousFileName(fileName) || parts[8].length() > 36 * 1024 * 1024) {
                return;
            }
            byte[] raw = gunzipBounded(Base64.getDecoder().decode(parts[8]), MAX_MEDIA_BYTES);
            if (raw == null) return;
            String savedPath = saveMediaBytes(fileName, raw);
            String chatKey = toKey.startsWith("group:") ? toKey : fromEmail;
            if (onMedia != null && savedPath != null) {
                Platform.runLater(() -> onMedia.onMediaReceived(chatKey, fromEmail, msgId, epoch, mediaType, fileName, fileSize, savedPath));
            }
        } else if ("PROFILE_UPDATE".equals(cmd) && parts.length >= 7) {
            String email = parts[1].trim().toLowerCase();
            String first = decodeStr(parts[2]);
            String last = decodeStr(parts[3]);
            String username = decodeStr(parts[4]);
            String bio = decodeStr(parts[5]);
            String avatarB64 = parts[6];
            String avatarPath = null;
            if (avatarB64 != null && !avatarB64.isEmpty() && avatarB64.length() <= 4 * 1024 * 1024 + 64) {
                byte[] bytes = Base64.getDecoder().decode(avatarB64);
                if (bytes.length <= MAX_AVATAR_BYTES) {
                    avatarPath = saveMediaBytes("avatar_" + email.replaceAll("[^a-zA-Z0-9._-]", "_") + ".png", bytes);
                }
            }
            String finalAvatarPath = avatarPath;
            if (onProfileUpdate != null) {
                Platform.runLater(() -> onProfileUpdate.onProfileUpdated(email, first, last, username, bio, finalAvatarPath));
            }
        } else if ("RTC_SIGNAL".equals(cmd) && parts.length >= 6) {
            String fromEmail = parts[1].trim().toLowerCase();
            String callId = parts[3].trim();
            String signalType = parts[4].trim().toUpperCase();
            String payload = decodeStr(parts[5]);
            if (onRtcSignal != null) {
                Platform.runLater(() -> onRtcSignal.onRtcSignal(fromEmail, callId, signalType, payload));
            }
        }
    }

    public void requestOnlineList() {
        if (isOpen()) send("GET_ONLINE");
    }

    public void sendDirectMessage(String fromEmail, String toEmail, long timestamp, String msgId, String text, boolean isPrivate) {
        if (!isOpen()) return;
        String cmd = isPrivate ? "PRIVATE_MSG" : "MSG";
        send(cmd + "|" + sanitizeToken(fromEmail).toLowerCase() + "|" + sanitizeToken(toEmail).toLowerCase() + "|" + timestamp + "|" + sanitizeToken(msgId) + "|" + encodeStr(text));
    }

    public void sendGroupMessage(String groupId, String fromEmail, String fromName, long timestamp, String msgId, String text) {
        if (!isOpen()) return;
        send("GROUP_MSG|" + sanitizeToken(groupId) + "|" + sanitizeToken(fromEmail).toLowerCase() + "|" + encodeStr(fromName) + "|" + timestamp + "|" + sanitizeToken(msgId) + "|" + encodeStr(text));
    }

    public void sendReadReceipt(String fromReader, String toSender, String msgId) {
        if (!isOpen()) return;
        send("MSG_STATUS|" + sanitizeToken(fromReader).toLowerCase() + "|" + sanitizeToken(toSender).toLowerCase() + "|" + sanitizeToken(msgId) + "|READ");
    }

    public void sendPrivateSeen(String fromReader, String toSender, String msgId) {
        if (!isOpen()) return;
        send("PRIVATE_SEEN|" + sanitizeToken(fromReader).toLowerCase() + "|" + sanitizeToken(toSender).toLowerCase() + "|" + sanitizeToken(msgId));
    }

    public void sendPin(String fromEmail, String toKey, String preview) {
        if (!isOpen()) return;
        send("PIN_MSG|" + sanitizeToken(fromEmail).toLowerCase() + "|" + sanitizeToken(toKey).toLowerCase() + "|" + encodeStr(preview));
    }

    public void sendRtcSignal(String fromEmail, String toEmail, String callId, String signalType, String payload) {
        if (!isOpen()) return;
        send("RTC_SIGNAL|" + sanitizeToken(fromEmail).toLowerCase() + "|" + sanitizeToken(toEmail).toLowerCase()
            + "|" + sanitizeToken(callId) + "|" + sanitizeToken(signalType).toUpperCase() + "|" + encodeStr(payload));
    }

    public void sendTyping(String fromEmail, String toEmail, boolean typing) {
        if (!isOpen()) return;
        send("TYPING|" + sanitizeToken(fromEmail).toLowerCase() + "|" + sanitizeToken(toEmail).toLowerCase() + "|" + typing);
    }

    public void sendMedia(String fromEmail, String toEmail, long timestamp, String msgId, String mediaType, String fileName, String fileSize, byte[] bytes) {
        if (!isOpen() || isDangerousFileName(fileName) || bytes == null || bytes.length > MAX_MEDIA_BYTES) return;
        byte[] gz = gzip(bytes);
        String nameB64 = encodeStr(fileName);
        String dataB64 = Base64.getEncoder().encodeToString(gz);
        send("MEDIA|" + sanitizeToken(fromEmail).toLowerCase() + "|" + sanitizeToken(toEmail).toLowerCase() + "|" + timestamp + "|" + sanitizeToken(msgId) + "|" + sanitizeToken(mediaType) + "|" + nameB64 + "|" + sanitizeToken(fileSize) + "|" + dataB64);
    }

    public void broadcastProfileUpdate(Models.UserProfile user) {
        if (!isOpen()) return;
        String avatarB64 = "";
        if (user.avatarPath != null && !user.avatarPath.isBlank()) {
            try {
                File f = new File(user.avatarPath);
                if (f.exists() && f.length() <= 3 * 1024 * 1024) {
                    avatarB64 = Base64.getEncoder().encodeToString(Files.readAllBytes(f.toPath()));
                }
            } catch (Exception ignored) {}
        }
        send("PROFILE_UPDATE|" + user.email.trim().toLowerCase() + "|" + encodeStr(user.firstName) + "|" + encodeStr(user.lastName)
            + "|" + encodeStr(user.username) + "|" + encodeStr(user.bio) + "|" + avatarB64);
    }

    private byte[] gzip(byte[] raw) {
        try (ByteArrayOutputStream bos = new ByteArrayOutputStream(); GZIPOutputStream gz = new GZIPOutputStream(bos)) {
            gz.write(raw);
            gz.finish();
            return bos.toByteArray();
        } catch (Exception e) {
            return raw;
        }
    }

    private byte[] gunzipBounded(byte[] gzBytes, int maxBytes) {
        if (gzBytes == null || gzBytes.length > maxBytes) return null;
        try (ByteArrayInputStream bis = new ByteArrayInputStream(gzBytes);
             GZIPInputStream gz = new GZIPInputStream(bis);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int total = 0;
            int read;
            while ((read = gz.read(buf)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new SecurityException("Decompressed payload exceeded maximum allowed size.");
                }
                bos.write(buf, 0, read);
            }
            return bos.toByteArray();
        } catch (SecurityException se) {
            return null;
        } catch (Exception e) {
            return gzBytes.length <= maxBytes ? gzBytes : null;
        }
    }

    private long parseEpoch(String s) {
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return System.currentTimeMillis(); }
    }

    private String encodeStr(String s) {
        return Base64.getEncoder().encodeToString((s == null ? "" : s).getBytes(StandardCharsets.UTF_8));
    }

    private String decodeStr(String b64) {
        if (b64 == null || b64.isEmpty()) return "";
        try {
            return new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private String saveMediaBytes(String fileName, byte[] bytes) {
        if (bytes == null || bytes.length > MAX_MEDIA_BYTES || isDangerousFileName(fileName)) return null;
        try {
            Path baseDir = Path.of("chatapp_media").toAbsolutePath().normalize();
            Files.createDirectories(baseDir);
            String cleaned = (fileName == null ? "file" : Path.of(fileName).getFileName().toString())
                .replaceAll("[^a-zA-Z0-9._-]", "_");
            while (cleaned.startsWith(".")) cleaned = cleaned.substring(1);
            if (cleaned.isEmpty() || isDangerousFileName(cleaned)) return null;
            String safeName = System.currentTimeMillis() + "_" + cleaned;
            Path out = baseDir.resolve(safeName).normalize();
            if (!out.startsWith(baseDir)) {
                throw new SecurityException("Blocked path traversal in media filename.");
            }
            Files.write(out, bytes);
            return out.toString();
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {}

    @Override
    public void onError(Exception ex) {}
}
