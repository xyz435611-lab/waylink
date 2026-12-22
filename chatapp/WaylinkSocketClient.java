package chatapp;

import javafx.application.Platform;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public class WaylinkSocketClient extends WebSocketClient {

    @FunctionalInterface
    public interface DirectMessageHandler {
        void onDirectMessage(String fromEmail, String msgId, long timestamp, String text, boolean isPrivate, long expiresAtMs, int effectiveTtlSec);
    }

    @FunctionalInterface
    public interface PrivateAckHandler {
        void onPrivateAck(String peerEmail, String msgId, long expiresAtMs, int effectiveTtlSec);
    }

    @FunctionalInterface
    public interface SecretStateHandler {
        void onSecretState(String peerEmail, boolean active, int effectiveTtlSec);
    }

    @FunctionalInterface
    public interface BlockStatusHandler {
        void onBlockStatus(String peerEmail, boolean blockedByPeer);
    }

    @FunctionalInterface
    public interface MediaErrorHandler {
        void onMediaError(String msgId, String reason);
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
        void onMediaReceived(String chatKey, String fromEmail, String msgId, long timestamp, String mediaType, String fileName, String fileSize, String savedPath, boolean isPrivate);
    }

    @FunctionalInterface
    public interface ProfileUpdateHandler {
        void onProfileUpdated(String email, String firstName, String lastName, String username, String bio, String savedAvatarPath);
    }

    @FunctionalInterface
    public interface RtcSignalHandler {
        void onRtcSignal(String fromEmail, String callId, String signalType, String payload);
    }

    @FunctionalInterface
    public interface MessageDeletedHandler {
        void onMessageDeleted(String chatKey, String msgId, boolean isPrivate);
    }

    @FunctionalInterface
    public interface MessageEditedHandler {
        void onMessageEdited(String chatKey, String msgId, String newWireBody, boolean isPrivate);
    }

    @FunctionalInterface
    public interface ChatClearedHandler {
        void onChatCleared(String chatKey);
    }

    public static final long MAX_FILE_SIZE_BYTES = 100L * 1024 * 1024; // Strict 100 MB single-file limit
    private static final long MAX_E2EE_ENVELOPE_BYTES = MAX_FILE_SIZE_BYTES + 131_072L;
    private static final int CHUNK_SIZE_BYTES = 2 * 1024 * 1024; // 2 MB streaming chunks
    private static final int MAX_AVATAR_BYTES = 3 * 1024 * 1024;
    private static final int MAX_CONCURRENT_RX_TRANSFERS = 8;

    private static final class IncomingMediaRx {
        final String senderEmail;
        final String targetField;
        final long epoch;
        final String msgId;
        final String mediaType;
        final String fileName;
        final String displaySize;
        final long expectedEncBytes;
        final int totalChunks;
        final boolean isPrivate;
        final Path tempFile;
        long receivedBytes = 0L;
        int receivedChunks = 0;

        IncomingMediaRx(String senderEmail, String targetField, long epoch, String msgId,
                        String mediaType, String fileName, String displaySize, long expectedEncBytes,
                        int totalChunks, boolean isPrivate, Path tempFile) {
            this.senderEmail = senderEmail;
            this.targetField = targetField;
            this.epoch = epoch;
            this.msgId = msgId;
            this.mediaType = mediaType;
            this.fileName = fileName;
            this.displaySize = displaySize;
            this.expectedEncBytes = expectedEncBytes;
            this.totalChunks = totalChunks;
            this.isPrivate = isPrivate;
            this.tempFile = tempFile;
        }
    }

    // SA-04: Strict allowlist of safe non-executable attachment extensions
    private static final Set<String> SAFE_ATTACHMENT_EXTENSIONS = Set.of(
        ".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp", ".heic", ".tiff",
        ".mp4", ".mov", ".mkv", ".webm", ".avi", ".wmv", ".flv", ".3gp", ".m4v",
        ".mp3", ".wav", ".aac", ".ogg", ".m4a", ".flac", ".wma", ".opus", ".amr",
        ".pdf", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".txt", ".csv", ".rtf", ".odt", ".ods", ".odp", ".md",
        ".zip", ".rar", ".7z", ".json"
    );

    private static final Set<String> BLOCKED_EXTENSIONS = Set.of(
        ".exe", ".bat", ".cmd", ".ps1", ".vbs", ".vbe", ".js", ".jse", ".wsf", ".wsh",
        ".msi", ".msp", ".scr", ".com", ".pif", ".lnk", ".hta", ".jar", ".reg", ".dll", ".cpl",
        ".url", ".scf", ".search-ms", ".library-ms", ".settingcontent-ms", ".chm", ".mht", ".mhtml",
        ".html", ".htm", ".svg", ".msix", ".appx", ".appxbundle", ".msixbundle", ".application",
        ".appref-ms", ".diagcab", ".jnlp", ".iso", ".img", ".vhd", ".vhdx", ".docm", ".xlsm",
        ".pptm", ".dotm", ".xltm", ".xlam", ".py", ".pyw", ".rb", ".pl", ".sh", ".msc", ".sct",
        ".inf", ".ws", ".ocx", ".sys", ".drv"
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
        int dot = lower.lastIndexOf('.');
        if (dot <= 0) return true;
        String ext = lower.substring(dot);
        return !SAFE_ATTACHMENT_EXTENSIONS.contains(ext);
    }

    private static String sanitizeToken(String s) {
        if (s == null) return "";
        return s.replace("|", "").replace("\r", "").replace("\n", "").trim();
    }

    private final String userEmail;
    private volatile String authenticatedEmail = "";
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
    private MessageDeletedHandler onMessageDeleted;
    private MessageEditedHandler onMessageEdited;
    private ChatClearedHandler onChatCleared;
    private PrivateAckHandler onPrivateAck;
    private SecretStateHandler onSecretState;
    private BlockStatusHandler onBlockStatus;
    private MediaErrorHandler onMediaError;
    private final Map<String, CompletableFuture<String>> pendingRpcs = new ConcurrentHashMap<>();
    private final Map<String, IncomingMediaRx> incomingMediaMap = new ConcurrentHashMap<>();

    public WaylinkSocketClient(String serverUri, String userEmail) throws Exception {
        super(new URI(serverUri));
        this.userEmail = userEmail == null ? "" : userEmail.trim().toLowerCase();
        this.authenticatedEmail = this.userEmail;
    }

    public void setSyncAndSecurityHandlers(PrivateAckHandler onPrivateAck,
                                           SecretStateHandler onSecretState,
                                           BlockStatusHandler onBlockStatus,
                                           MediaErrorHandler onMediaError) {
        this.onPrivateAck = onPrivateAck;
        this.onSecretState = onSecretState;
        this.onBlockStatus = onBlockStatus;
        this.onMediaError = onMediaError;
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

    public void setChatManagementHandlers(MessageDeletedHandler onMessageDeleted,
                                          MessageEditedHandler onMessageEdited,
                                          ChatClearedHandler onChatCleared) {
        this.onMessageDeleted = onMessageDeleted;
        this.onMessageEdited = onMessageEdited;
        this.onChatCleared = onChatCleared;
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

    public void authenticateSession(String email, String jwt) {
        this.accessJwt = jwt == null ? "" : jwt.trim();
        if (email != null && !email.isBlank()) {
            this.authenticatedEmail = sanitizeToken(email).toLowerCase();
        }
        if (isOpen() && !this.authenticatedEmail.isEmpty()) {
            if (!this.accessJwt.isEmpty()) {
                send("AUTH|" + this.authenticatedEmail + "|" + sanitizeToken(this.accessJwt));
            } else {
                send("AUTH|" + this.authenticatedEmail);
            }
            send("GET_ONLINE");
        }
    }

    public void requestPendingMedia() {
        if (isOpen()) send("FETCH_PENDING_MEDIA");
    }

    public void sendSecretState(String fromEmail, String peerEmail, boolean active) {
        if (!isOpen() || peerEmail == null || peerEmail.isBlank()) return;
        send("SECRET_STATE|" + sanitizeToken(fromEmail).toLowerCase() + "|" + sanitizeToken(peerEmail).toLowerCase() + "|" + active);
    }

    public void sendMediaAck(String myEmail, String msgId) {
        if (!isOpen() || msgId == null || msgId.isBlank()) return;
        String email = (myEmail == null || myEmail.isBlank()) ? authenticatedEmail : myEmail;
        if (email == null || email.isBlank()) return;
        send("MEDIA_ACK|" + sanitizeToken(email).toLowerCase() + "|" + sanitizeToken(msgId));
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
        String[] parts = message.split("\\|", 12);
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
                Platform.runLater(() -> onDirectMessage.onDirectMessage(fromEmail, msgId, epoch, text, false, 0L, 0));
            }
        } else if ("PRIVATE_MSG".equals(cmd) && parts.length >= 6) {
            String fromEmail = parts[1].trim().toLowerCase();
            long epoch = parseEpoch(parts[3]);
            String msgId = parts[4];
            String text = decodeStr(parts[5]);
            long expiresAtMs = parts.length >= 7 ? parseEpochOrZero(parts[6]) : 0L;
            int effectiveTtlSec = parts.length >= 8 ? (int) parseEpochOrZero(parts[7]) : 0;
            if (onDirectMessage != null) {
                Platform.runLater(() -> onDirectMessage.onDirectMessage(fromEmail, msgId, epoch, text, true, expiresAtMs, effectiveTtlSec));
            }
        } else if ("PRIVATE_ACK".equals(cmd) && parts.length >= 5) {
            String peerEmail = parts[1].trim().toLowerCase();
            String msgId = parts[2].trim();
            long expiresAtMs = parseEpochOrZero(parts[3]);
            int effectiveTtlSec = (int) parseEpochOrZero(parts[4]);
            if (onPrivateAck != null) {
                Platform.runLater(() -> onPrivateAck.onPrivateAck(peerEmail, msgId, expiresAtMs, effectiveTtlSec));
            }
        } else if ("SECRET_STATE".equals(cmd) && parts.length >= 4) {
            String peerEmail = parts[1].trim().toLowerCase();
            boolean active = Boolean.parseBoolean(parts[2].trim());
            int effectiveTtlSec = (int) parseEpochOrZero(parts[3]);
            if (onSecretState != null) {
                Platform.runLater(() -> onSecretState.onSecretState(peerEmail, active, effectiveTtlSec > 0 ? effectiveTtlSec : 300));
            }
        } else if ("BLOCK_STATUS".equals(cmd) && parts.length >= 3) {
            String peerEmail = parts[1].trim().toLowerCase();
            boolean blockedByPeer = Boolean.parseBoolean(parts[2].trim());
            if (onBlockStatus != null) {
                Platform.runLater(() -> onBlockStatus.onBlockStatus(peerEmail, blockedByPeer));
            }
        } else if ("MEDIA_ERROR".equals(cmd) && parts.length >= 3) {
            String msgId = parts[1].trim();
            String reason = decodeStr(parts[2]);
            if (onMediaError != null) {
                Platform.runLater(() -> onMediaError.onMediaError(msgId, reason));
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
        } else if ("MEDIA_INIT".equals(cmd) && parts.length >= 11) {
            handleIncomingMediaInit(parts);
        } else if ("MEDIA_CHUNK".equals(cmd) && parts.length >= 5) {
            handleIncomingMediaChunk(parts);
        } else if ("MEDIA_FINISH".equals(cmd) && parts.length >= 3) {
            handleIncomingMediaFinish(parts);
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
                    avatarPath = MediaStorageManager.saveAvatarBytes(email, bytes);
                }
            }
            String finalAvatarPath = avatarPath;
            if (onProfileUpdate != null) {
                Platform.runLater(() -> onProfileUpdate.onProfileUpdated(email, first, last, username, bio, finalAvatarPath));
            }
        } else if ("MSG_DELETED".equals(cmd) && parts.length >= 4) {
            String chatKey = parts[1].trim().toLowerCase();
            String msgId = parts[2].trim();
            boolean isPrivate = Boolean.parseBoolean(parts[3].trim());
            if (onMessageDeleted != null) {
                Platform.runLater(() -> onMessageDeleted.onMessageDeleted(chatKey, msgId, isPrivate));
            }
        } else if ("MSG_EDITED".equals(cmd) && parts.length >= 5) {
            String chatKey = parts[1].trim().toLowerCase();
            String msgId = parts[2].trim();
            String newBody = decodeStr(parts[3]);
            boolean isPrivate = Boolean.parseBoolean(parts[4].trim());
            if (onMessageEdited != null) {
                Platform.runLater(() -> onMessageEdited.onMessageEdited(chatKey, msgId, newBody, isPrivate));
            }
        } else if ("CHAT_CLEARED".equals(cmd) && parts.length >= 2) {
            String chatKey = parts[1].trim().toLowerCase();
            if (onChatCleared != null) {
                Platform.runLater(() -> onChatCleared.onChatCleared(chatKey));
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

    /** Sends an already E2EE-encrypted media payload (WLE2/WLG2) in 2 MB chunks up to the strict 100 MB raw file ceiling. */
    public void sendEncryptedMediaChunked(String fromEmail, String target, long timestamp, String msgId,
                                          String mediaType, String fileName, long rawSizeBytes,
                                          byte[] encryptedPayload, boolean isPrivate) {
        if (!isOpen() || isDangerousFileName(fileName)) return;
        if (rawSizeBytes <= 0 || rawSizeBytes > MAX_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("File exceeds maximum allowed size of 100 MB.");
        }
        if (encryptedPayload == null || encryptedPayload.length > MAX_E2EE_ENVELOPE_BYTES
            || !E2eeCrypto.hasE2eeEnvelopeMagic(encryptedPayload)) {
            throw new SecurityException("Strict E2EE required: refusing to transmit unencrypted media.");
        }

        String normFrom = sanitizeToken(fromEmail).toLowerCase();
        String normTarget = sanitizeToken(target).toLowerCase();
        String safeId = sanitizeToken(msgId);
        int totalChunks = Math.max(1, (encryptedPayload.length + CHUNK_SIZE_BYTES - 1) / CHUNK_SIZE_BYTES);

        send("MEDIA_INIT|" + normFrom + "|" + normTarget + "|" + timestamp + "|" + safeId + "|"
            + sanitizeToken(mediaType).toUpperCase() + "|" + encodeStr(fileName) + "|"
            + rawSizeBytes + "|" + encryptedPayload.length + "|" + totalChunks + "|" + isPrivate);

        for (int i = 0; i < totalChunks; i++) {
            int start = i * CHUNK_SIZE_BYTES;
            int end = Math.min(encryptedPayload.length, start + CHUNK_SIZE_BYTES);
            byte[] slice = Arrays.copyOfRange(encryptedPayload, start, end);
            send("MEDIA_CHUNK|" + normFrom + "|" + safeId + "|" + i + "|" + Base64.getEncoder().encodeToString(slice));
        }

        send("MEDIA_FINISH|" + normFrom + "|" + safeId);
    }

    private void handleIncomingMediaInit(String[] parts) {
        String senderEmail = parts[1].trim().toLowerCase();
        String targetField = parts[2].trim().toLowerCase();
        long epoch = parseEpoch(parts[3]);
        String msgId = parts[4].trim();
        String mediaType = parts[5].trim().toUpperCase();
        String fileName = decodeStr(parts[6]);
        String displaySize = decodeStr(parts[7]);
        long encLen = parseEpochOrZero(parts[8]);
        int totalChunks = (int) parseEpochOrZero(parts[9]);
        boolean isPrivate = Boolean.parseBoolean(parts[10].trim());

        if (isDangerousFileName(fileName) || encLen <= 0 || encLen > MAX_E2EE_ENVELOPE_BYTES
            || totalChunks <= 0 || totalChunks > 64 || incomingMediaMap.size() >= MAX_CONCURRENT_RX_TRANSFERS) {
            return;
        }
        try {
            Path rxDir = Path.of(System.getProperty("java.io.tmpdir"), "waylink_rx");
            Files.createDirectories(rxDir);
            String safePrefix = msgId.replaceAll("[^a-zA-Z0-9_-]", "_");
            if (safePrefix.length() > 40) safePrefix = safePrefix.substring(0, 40);
            Path tmp = Files.createTempFile(rxDir, "rx_" + safePrefix + "_", ".enc");
            String key = senderEmail + "|" + msgId;
            IncomingMediaRx prev = incomingMediaMap.put(key, new IncomingMediaRx(
                senderEmail, targetField, epoch, msgId, mediaType, fileName, displaySize, encLen, totalChunks, isPrivate, tmp
            ));
            if (prev != null) {
                try { Files.deleteIfExists(prev.tempFile); } catch (IOException ignored) {}
            }
        } catch (IOException ignored) {}
    }

    private void handleIncomingMediaChunk(String[] parts) {
        String senderEmail = parts[1].trim().toLowerCase();
        String msgId = parts[2].trim();
        int chunkIdx = (int) parseEpochOrZero(parts[3]);
        String key = senderEmail + "|" + msgId;
        IncomingMediaRx rx = incomingMediaMap.get(key);
        if (rx == null) return;
        try {
            byte[] chunk = Base64.getDecoder().decode(parts[4]);
            if (chunkIdx != rx.receivedChunks || chunkIdx < 0 || chunkIdx >= rx.totalChunks
                || rx.receivedBytes + chunk.length > MAX_E2EE_ENVELOPE_BYTES
                || rx.receivedBytes + chunk.length > rx.expectedEncBytes) {
                incomingMediaMap.remove(key);
                try { Files.deleteIfExists(rx.tempFile); } catch (IOException ignored) {}
                return;
            }
            try (OutputStream out = Files.newOutputStream(rx.tempFile, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                out.write(chunk);
                rx.receivedBytes += chunk.length;
                rx.receivedChunks++;
            }
        } catch (Exception e) {
            incomingMediaMap.remove(key);
            try { Files.deleteIfExists(rx.tempFile); } catch (IOException ignored) {}
        }
    }

    private void handleIncomingMediaFinish(String[] parts) {
        String senderEmail = parts[1].trim().toLowerCase();
        String msgId = parts[2].trim();
        String key = senderEmail + "|" + msgId;
        IncomingMediaRx rx = incomingMediaMap.remove(key);
        if (rx == null) return;

        Thread decryptWorker = new Thread(() -> {
            try {
                if (rx.receivedChunks != rx.totalChunks || rx.receivedBytes != rx.expectedEncBytes) return;
                byte[] encBytes = Files.readAllBytes(rx.tempFile);
                String chatKey = rx.targetField.startsWith("group:") ? rx.targetField : rx.senderEmail;
                finalizeAndDeliverEncryptedMedia(
                    rx.senderEmail, chatKey, rx.epoch, rx.msgId, rx.mediaType, rx.fileName,
                    rx.displaySize, rx.isPrivate, encBytes
                );
            } catch (Exception ignored) {
            } finally {
                try { Files.deleteIfExists(rx.tempFile); } catch (IOException ignored) {}
            }
        }, "waylink-e2ee-decrypt");
        decryptWorker.setDaemon(true);
        decryptWorker.start();
    }

    private void finalizeAndDeliverEncryptedMedia(String senderEmail, String chatKey, long epoch, String msgId,
                                                  String mediaType, String fileName, String fileSize,
                                                  boolean isPrivate, byte[] encBytes) {
        if (encBytes == null || !E2eeCrypto.hasE2eeEnvelopeMagic(encBytes)) return;
        java.security.PrivateKey privKey = E2eeCrypto.getActivePrivateKey();
        if (privKey == null || onMedia == null) return; // Do NOT ack before E2EE key & UI handler are ready
        try {
            byte[] plaintext = E2eeCrypto.decryptEnvelope(
                encBytes, privKey, senderEmail, chatKey, authenticatedEmail, fileName
            );
            if (plaintext == null || plaintext.length > MAX_FILE_SIZE_BYTES) return;
            String savedPath = saveMediaBytes(fileName, plaintext, mediaType);
            if (savedPath == null) return;
            // Confirm receipt & local save so server immediately deletes offline payload from PostgreSQL
            sendMediaAck(authenticatedEmail, msgId);
            Platform.runLater(() -> onMedia.onMediaReceived(
                chatKey, senderEmail, msgId, epoch, mediaType, fileName, fileSize, savedPath, isPrivate
            ));
        } catch (Exception ex) {
            System.err.println("[waylink-e2ee] Failed to decrypt incoming media (" + msgId + "): " + ex.getMessage());
        }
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

    private long parseEpoch(String s) {
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return System.currentTimeMillis(); }
    }

    private long parseEpochOrZero(String s) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0L; }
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

    private String saveMediaBytes(String fileName, byte[] bytes, String mediaTypeHint) {
        if (bytes == null || bytes.length > MAX_FILE_SIZE_BYTES || isDangerousFileName(fileName)) return null;
        return MediaStorageManager.saveMediaBytes(fileName, bytes, mediaTypeHint, true);
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
        incomingMediaMap.values().forEach(rx -> {
            try { Files.deleteIfExists(rx.tempFile); } catch (IOException ignored) {}
        });
        incomingMediaMap.clear();
    }

    @Override
    public void onError(Exception ex) {}
}
