package chatapp;

import javafx.application.Platform;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

public class WaylinkSocketClient extends WebSocketClient {

    @FunctionalInterface
    public interface DirectMessageHandler {
        void onDirectMessage(String fromEmail, long timestamp, String text);
    }

    @FunctionalInterface
    public interface TypingHandler {
        void onTyping(String fromEmail, boolean isTyping);
    }

    @FunctionalInterface
    public interface MediaHandler {
        void onMediaReceived(String fromEmail, long timestamp, String mediaType, String fileName, String fileSize, String savedPath);
    }

    @FunctionalInterface
    public interface ProfileUpdateHandler {
        void onProfileUpdated(String email, String firstName, String lastName, String username, String bio, String savedAvatarPath);
    }

    private final String userEmail;
    private final Consumer<Set<String>> onOnlineListUpdate;
    private final DirectMessageHandler onDirectMessage;
    private final TypingHandler onTyping;
    private final MediaHandler onMedia;
    private final ProfileUpdateHandler onProfileUpdate;
    private final Runnable onConnectedStatus;

    public WaylinkSocketClient(String serverUri, String userEmail,
                               Consumer<Set<String>> onOnlineListUpdate,
                               DirectMessageHandler onDirectMessage,
                               TypingHandler onTyping,
                               MediaHandler onMedia,
                               ProfileUpdateHandler onProfileUpdate,
                               Runnable onConnectedStatus) throws Exception {
        super(new URI(serverUri));
        this.userEmail = userEmail.trim().toLowerCase();
        this.onOnlineListUpdate = onOnlineListUpdate;
        this.onDirectMessage = onDirectMessage;
        this.onTyping = onTyping;
        this.onMedia = onMedia;
        this.onProfileUpdate = onProfileUpdate;
        this.onConnectedStatus = onConnectedStatus;
    }

    @Override
    public void onOpen(ServerHandshake handshakedata) {
        send("AUTH|" + userEmail);
        send("GET_ONLINE");
        if (onConnectedStatus != null) {
            Platform.runLater(onConnectedStatus);
        }
    }

    @Override
    public void onMessage(String message) {
        if (message == null) return;
        String[] parts = message.split("\\|", 8);
        String cmd = parts[0];

        if ("ONLINE_LIST".equals(cmd)) {
            Set<String> online = new HashSet<>();
            if (parts.length >= 2 && !parts[1].isEmpty()) {
                Arrays.stream(parts[1].split(","))
                    .map(String::trim)
                    .map(String::toLowerCase)
                    .filter(s -> !s.isEmpty())
                    .forEach(online::add);
            }
            Platform.runLater(() -> onOnlineListUpdate.accept(online));
        } else if ("MSG".equals(cmd) && parts.length >= 5) {
            String fromEmail = parts[1].trim().toLowerCase();
            long epoch = parseEpoch(parts[3]);
            String text = new String(Base64.getDecoder().decode(parts[4]), StandardCharsets.UTF_8);
            Platform.runLater(() -> onDirectMessage.onDirectMessage(fromEmail, epoch, text));
        } else if ("TYPING".equals(cmd) && parts.length >= 4) {
            String fromEmail = parts[1].trim().toLowerCase();
            boolean typing = Boolean.parseBoolean(parts[3]);
            if (onTyping != null) {
                Platform.runLater(() -> onTyping.onTyping(fromEmail, typing));
            }
        } else if ("MEDIA".equals(cmd) && parts.length >= 8) {
            String fromEmail = parts[1].trim().toLowerCase();
            long epoch = parseEpoch(parts[3]);
            String mediaType = parts[4];
            String fileName = new String(Base64.getDecoder().decode(parts[5]), StandardCharsets.UTF_8);
            String fileSize = parts[6];
            byte[] bytes = Base64.getDecoder().decode(parts[7]);
            String savedPath = saveMediaBytes(fileName, bytes);
            if (onMedia != null && savedPath != null) {
                Platform.runLater(() -> onMedia.onMediaReceived(fromEmail, epoch, mediaType, fileName, fileSize, savedPath));
            }
        } else if ("PROFILE_UPDATE".equals(cmd) && parts.length >= 7) {
            String email = parts[1].trim().toLowerCase();
            String first = decodeStr(parts[2]);
            String last = decodeStr(parts[3]);
            String username = decodeStr(parts[4]);
            String bio = decodeStr(parts[5]);
            String avatarB64 = parts[6];
            String avatarPath = null;
            if (avatarB64 != null && !avatarB64.isEmpty()) {
                byte[] bytes = Base64.getDecoder().decode(avatarB64);
                avatarPath = saveMediaBytes("avatar_" + email.replace("@", "_") + ".png", bytes);
            }
            String finalAvatarPath = avatarPath;
            if (onProfileUpdate != null) {
                Platform.runLater(() -> onProfileUpdate.onProfileUpdated(email, first, last, username, bio, finalAvatarPath));
            }
        }
    }

    public void requestOnlineList() {
        if (isOpen()) send("GET_ONLINE");
    }

    public void sendDirectMessage(String toEmail, long timestamp, String text) {
        if (!isOpen()) return;
        String b64 = Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
        send("MSG|" + userEmail + "|" + toEmail.trim().toLowerCase() + "|" + timestamp + "|" + b64);
    }

    public void sendTyping(String toEmail, boolean typing) {
        if (!isOpen()) return;
        send("TYPING|" + userEmail + "|" + toEmail.trim().toLowerCase() + "|" + typing);
    }

    public void sendMedia(String toEmail, long timestamp, String mediaType, String fileName, String fileSize, byte[] bytes) {
        if (!isOpen()) return;
        String nameB64 = Base64.getEncoder().encodeToString(fileName.getBytes(StandardCharsets.UTF_8));
        String dataB64 = Base64.getEncoder().encodeToString(bytes);
        send("MEDIA|" + userEmail + "|" + toEmail.trim().toLowerCase() + "|" + timestamp + "|" + mediaType + "|" + nameB64 + "|" + fileSize + "|" + dataB64);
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
            } catch (Exception ignored) {
            }
        }
        send("PROFILE_UPDATE|" + userEmail + "|" + encodeStr(user.firstName) + "|" + encodeStr(user.lastName)
            + "|" + encodeStr(user.username) + "|" + encodeStr(user.bio) + "|" + avatarB64);
    }

    private long parseEpoch(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return System.currentTimeMillis();
        }
    }

    private String encodeStr(String s) {
        return Base64.getEncoder().encodeToString((s == null ? "" : s).getBytes(StandardCharsets.UTF_8));
    }

    private String decodeStr(String b64) {
        return new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
    }

    private String saveMediaBytes(String fileName, byte[] bytes) {
        try {
            Path dir = Path.of("chatapp_media");
            Files.createDirectories(dir);
            String safeName = System.currentTimeMillis() + "_" + fileName.replaceAll("[^a-zA-Z0-9._-]", "_");
            Path out = dir.resolve(safeName);
            Files.write(out, bytes);
            return out.toAbsolutePath().toString();
        } catch (Exception e) {
            System.err.println("[waylink-media] Could not save file: " + e.getMessage());
            return null;
        }
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
        System.out.println("[waylink-ws] Disconnected: " + reason);
    }

    @Override
    public void onError(Exception ex) {
        System.err.println("[waylink-ws] Client error: " + ex.getMessage());
    }
}
