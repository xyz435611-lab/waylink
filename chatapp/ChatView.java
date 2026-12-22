package chatapp;

import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Rectangle;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.awt.Desktop;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class ChatView extends BorderPane {

    private static final Pattern URL_PATTERN = Pattern.compile("(https?://\\S+)");

    private final String currentUserEmail;
    private final String currentUserName;
    private final List<Models.ChatThread> threads;
    private final List<Models.Contact> contacts;
    private final Consumer<Models.Contact> onOpenContactInfo;
    private final Runnable onUnreadChanged;
    private final Runnable onContactsChanged;
    private BiConsumer<Models.Contact, Boolean> onStartCall;
    private WaylinkSocketClient socketClient;

    private final VBox recentChatsList = new VBox();
    private final TextField searchField = new TextField();
    private final StackPane rightPane = new StackPane();

    private Models.ChatThread activeThread;
    private VBox activeMessagesBox;
    private ScrollPane activeMsgScroll;
    private Label activeStatusLbl;
    private int activeJumpUnreadCount = 0;
    private StackPane activeJumpBtnWrap;
    private Label activeJumpBadge;
    private boolean autoScrollPinnedToBottom = true;
    private boolean programmaticScroll = false;
    private double lastMeasuredContentHeight = 0.0;
    private int secretChatTtlSec = 300;
    private javafx.animation.Timeline secretExpiryTimer;
    private final Map<String, Node> bubbleNodeByMsgId = new HashMap<>();
    private final Map<String, Label> timeLabelByMsgId = new HashMap<>();
    private boolean showingNewChatPicker = false;
    private boolean use24HourFormat = false;
    private boolean darkMode = true;

    private MediaHelper.VoiceRecorder activeRecorder;
    private File pendingVoiceFile;
    private boolean isRecording = false;
    private javafx.animation.Timeline activeRecTimer;
    private javafx.scene.media.MediaPlayer activeVoicePlayer;
    private Runnable activeVoiceResetUi;
    private Consumer<Models.Message> activeReplyHandler;
    private Consumer<Models.Message> activeEditHandler;
    private java.util.function.BiConsumer<Models.Message, String> activeEmojiReplyHandler;

    public ChatView(String currentUserEmail, String currentUserName, List<Models.ChatThread> threads,
                    List<Models.Contact> contacts, Consumer<Models.Contact> onOpenContactInfo,
                    Runnable onUnreadChanged, Runnable onContactsChanged) {
        this.currentUserEmail = currentUserEmail;
        this.currentUserName = currentUserName;
        this.threads = threads;
        this.contacts = contacts;
        this.onOpenContactInfo = onOpenContactInfo;
        this.onUnreadChanged = onUnreadChanged;
        this.onContactsChanged = onContactsChanged;

        setLeft(buildLeftSidebar());
        setCenter(rightPane);

        if (!threads.isEmpty()) {
            selectThread(threads.get(0));
        } else {
            showNewChatScreen();
        }
        startSecretExpiryWatcher();
    }

    public void setSecretChatTtlSec(int ttlSec) {
        this.secretChatTtlSec = ttlSec > 0 ? ttlSec : 300;
        if (activeThread != null && !activeThread.contact.isGroup && activeThread.privateMode && !showingNewChatPicker) {
            syncSecretStateAsync(activeThread);
        }
    }

    private static String formatSecretTimerLabel(int seconds) {
        return switch (seconds) {
            case 300 -> "5 mins";
            case 600 -> "10 mins";
            case 1800 -> "30 mins";
            case 10800 -> "3 hours";
            case 21600 -> "6 hours";
            case 86400 -> "1 day";
            default -> {
                int mins = Math.max(1, seconds / 60);
                yield mins == 1 ? "1 min" : (mins + " mins");
            }
        };
    }

    private static String formatAtUsername(Models.Contact contact) {
        if (contact == null) return "@user";
        String raw = (contact.username != null && !contact.username.isBlank())
            ? contact.username.trim()
            : contact.getDisplayName().replaceAll("\\s+", "");
        if (raw.isEmpty()) raw = "user";
        return raw.startsWith("@") ? raw : ("@" + raw);
    }

    private void showAlert(Alert.AlertType type, String title, String header, String content) {
        Alert a = new Alert(type, content, ButtonType.OK);
        if (title != null) a.setTitle(title);
        a.setHeaderText(header);
        ThemeHelper.styleDialog(a, darkMode);
        a.showAndWait();
    }

    private HBox buildTopNoticeBanner(String iconPath, String text, Node trailingAction) {
        Label lbl = new Label(text);
        lbl.setStyle("-fx-text-fill: #E9D5FF; -fx-font-size: 12px;");
        HBox bar = new HBox(10, Icons.svg(iconPath, 14, Color.web("#27E85A")), lbl);
        if (trailingAction != null) {
            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            bar.getChildren().addAll(spacer, trailingAction);
        }
        bar.getStyleClass().add("private-banner");
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    private ListView<Models.Contact> createContactListView(List<Models.Contact> items) {
        ListView<Models.Contact> listView = new ListView<>();
        listView.getItems().addAll(items);
        if (!items.isEmpty()) listView.getSelectionModel().selectFirst();
        listView.setPrefHeight(220);
        listView.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(Models.Contact item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                } else {
                    setText(null);
                    setGraphic(Icons.personRow(item, 32, null));
                    setPadding(new Insets(6, 10, 6, 10));
                }
            }
        });
        return listView;
    }

    private static void configureIconButton(Button btn) {
        if (btn == null) return;
        btn.setFocusTraversable(false);
        btn.setMnemonicParsing(false);
    }

    private boolean isScrollable(ScrollPane scroll, VBox contentBox) {
        if (scroll == null || contentBox == null) return false;
        double contentH = contentBox.getBoundsInLocal().getHeight();
        double viewportH = scroll.getViewportBounds().getHeight();
        return contentH > viewportH + 40;
    }

    private boolean isAtOrNearBottom(ScrollPane scroll, VBox contentBox) {
        if (scroll == null || contentBox == null) return true;
        if (!isScrollable(scroll, contentBox)) return true;
        return scroll.getVvalue() >= 0.94;
    }

    private void scrollToBottom(ScrollPane scroll) {
        if (scroll == null) return;
        autoScrollPinnedToBottom = true;
        activeJumpUnreadCount = 0;
        if (activeJumpBadge != null) {
            activeJumpBadge.setVisible(false);
            activeJumpBadge.setManaged(false);
        }
        if (activeJumpBtnWrap != null) {
            activeJumpBtnWrap.setVisible(false);
            activeJumpBtnWrap.setManaged(false);
        }
        Runnable snap = () -> {
            if (!autoScrollPinnedToBottom) return;
            programmaticScroll = true;
            try {
                if (activeMessagesBox != null) {
                    activeMessagesBox.applyCss();
                    activeMessagesBox.layout();
                    lastMeasuredContentHeight = activeMessagesBox.getHeight();
                }
                scroll.layout();
                scroll.setVvalue(1.0);
            } finally {
                programmaticScroll = false;
            }
        };
        Platform.runLater(() -> {
            snap.run();
            // Second pulse ensures newly added multi-line / image / emoji bubbles have final height
            Platform.runLater(snap);
        });
    }

    private void applyTimeLabelFormat(Label timeLbl, Models.Message msg) {
        if (timeLbl == null || msg == null) return;
        String formattedTime = Models.formatTime(msg.timestamp, use24HourFormat);
        String editedPrefix = msg.edited ? "edited  " : "";
        String receipt = "";
        if (msg.outgoing) {
            if (msg.status == Models.DeliveryStatus.READ || msg.status == Models.DeliveryStatus.DELIVERED) {
                receipt = " \u2713\u2713";
            } else {
                receipt = " \u2713";
            }
        }
        timeLbl.setText(editedPrefix + formattedTime + receipt);
        timeLbl.getStyleClass().removeAll("bubble-time", "bubble-time-read", "bubble-time-delivered", "bubble-time-sent");
        if (msg.outgoing) {
            if (msg.status == Models.DeliveryStatus.READ) {
                timeLbl.getStyleClass().add("bubble-time-read");
            } else if (msg.status == Models.DeliveryStatus.DELIVERED) {
                timeLbl.getStyleClass().add("bubble-time-delivered");
            } else {
                timeLbl.getStyleClass().add("bubble-time-sent");
            }
        } else {
            timeLbl.getStyleClass().add("bubble-time");
        }
    }

    private void removeBubbleInPlace(String msgId) {
        if (msgId == null || activeMessagesBox == null) return;
        Node node = bubbleNodeByMsgId.remove(msgId);
        timeLabelByMsgId.remove(msgId);
        if (node != null) {
            activeMessagesBox.getChildren().remove(node);
        }
    }

    private void replaceBubbleInPlace(Models.Message msg, Models.ChatThread thread) {
        if (msg == null || msg.msgId == null || activeMessagesBox == null) return;
        Node oldNode = bubbleNodeByMsgId.get(msg.msgId);
        if (oldNode != null) {
            int idx = activeMessagesBox.getChildren().indexOf(oldNode);
            if (idx >= 0) {
                activeMessagesBox.getChildren().set(idx, createBubbleRow(msg, thread));
                return;
            }
        }
        rightPane.getChildren().setAll(buildConversationPane(thread));
    }

    private void startSecretExpiryWatcher() {
        if (secretExpiryTimer != null) secretExpiryTimer.stop();
        secretExpiryTimer = new javafx.animation.Timeline(new javafx.animation.KeyFrame(Duration.seconds(15), e -> {
            long now = System.currentTimeMillis();
            boolean activeChanged = false;
            for (Models.ChatThread t : threads) {
                boolean removed = t.secretMessages.removeIf(m -> m.expiresAtEpochMs > 0 && now >= m.expiresAtEpochMs);
                if (removed && t == activeThread && t.privateMode && !showingNewChatPicker) {
                    activeChanged = true;
                }
            }
            if (activeChanged && activeThread != null) {
                rightPane.getChildren().setAll(buildConversationPane(activeThread));
                refreshRecentChats();
            }
        }));
        secretExpiryTimer.setCycleCount(javafx.animation.Animation.INDEFINITE);
        secretExpiryTimer.play();
    }

    private void loadSecretMessagesAsync(Models.ChatThread thread) {
        if (thread == null || thread.contact.isGroup) return;
        Thread t = new Thread(() -> {
            CloudSession.SecretChatState st = CloudSession.getSecretChatState(thread.contact.id);
            List<Models.Message> loaded = CloudSession.loadSecretMessages(currentUserEmail, thread.contact.id);
            Platform.runLater(() -> {
                thread.effectiveSecretTtlSec = st.effectiveTtlSec() > 0 ? st.effectiveTtlSec() : secretChatTtlSec;
                thread.secretMessages.clear();
                thread.secretMessages.addAll(loaded);
                if (activeThread == thread && thread.privateMode && !showingNewChatPicker) {
                    rightPane.getChildren().setAll(buildConversationPane(thread));
                }
            });
        }, "waylink-load-secret");
        t.setDaemon(true);
        t.start();
    }

    private void syncSecretStateAsync(Models.ChatThread thread) {
        if (thread == null || thread.contact.isGroup) return;
        Thread t = new Thread(() -> {
            CloudSession.SecretChatState st = CloudSession.getSecretChatState(thread.contact.id);
            List<Models.Message> secretMsgs = st.active()
                ? CloudSession.loadSecretMessages(currentUserEmail, thread.contact.id)
                : null;
            Platform.runLater(() -> {
                boolean modeChanged = thread.privateMode != st.active();
                boolean ttlChanged = thread.effectiveSecretTtlSec != st.effectiveTtlSec();
                thread.effectiveSecretTtlSec = st.effectiveTtlSec();
                thread.privateMode = st.active();
                if (secretMsgs != null) {
                    thread.secretMessages.clear();
                    thread.secretMessages.addAll(secretMsgs);
                }
                if (modeChanged || ttlChanged || secretMsgs != null) {
                    refreshRecentChats();
                    if (activeThread == thread && !showingNewChatPicker) {
                        rightPane.getChildren().setAll(buildConversationPane(thread));
                    }
                }
            });
        }, "waylink-sync-secret");
        t.setDaemon(true);
        t.start();
    }

    public void setSocketClient(WaylinkSocketClient socketClient) {
        this.socketClient = socketClient;
    }

    public void setOnStartCall(BiConsumer<Models.Contact, Boolean> onStartCall) {
        this.onStartCall = onStartCall;
    }

    public void setDarkMode(boolean darkMode) {
        this.darkMode = darkMode;
        refreshAllViews();
    }

    public void setUse24HourFormat(boolean use24Hour) {
        this.use24HourFormat = use24Hour;
        refreshRecentChats();
        if (!showingNewChatPicker && activeThread != null) {
            rightPane.getChildren().setAll(buildConversationPane(activeThread));
        }
    }

    public void refreshOnlineStatuses() {
        refreshRecentChats();
        if (!showingNewChatPicker && activeThread != null && activeStatusLbl != null) {
            updateStatusLabel(activeStatusLbl, activeThread.contact);
        }
    }

    public void refreshAllViews() {
        if (activeThread != null && activeThread.contact.blocked) {
            activeThread = null;
            showNewChatScreen();
        }
        refreshRecentChats();
        if (!showingNewChatPicker && activeThread != null) {
            rightPane.getChildren().setAll(buildConversationPane(activeThread));
        }
    }

    public void handleTyping(String fromEmail, boolean typing) {
        for (Models.Contact c : contacts) {
            if (c.id.equalsIgnoreCase(fromEmail)) c.typing = typing;
        }
        refreshRecentChats();
        if (!showingNewChatPicker && activeThread != null
            && activeThread.contact.id.equalsIgnoreCase(fromEmail) && activeStatusLbl != null) {
            updateStatusLabel(activeStatusLbl, activeThread.contact);
        }
    }

    public void updateMessageStatus(String fromUser, String msgId, Models.DeliveryStatus status) {
        Models.Message updated = null;
        for (Models.ChatThread t : threads) {
            for (Models.Message m : t.messages) {
                if (m.msgId != null && m.msgId.equals(msgId)) {
                    m.status = status;
                    updated = m;
                }
            }
            for (Models.Message m : t.secretMessages) {
                if (m.msgId != null && m.msgId.equals(msgId)) {
                    m.status = status;
                    updated = m;
                }
            }
        }
        // Update tick label in-place without rebuilding rightPane (eliminates delivery/read flicker!)
        if (updated != null && msgId != null && !showingNewChatPicker
            && activeThread != null && activeThread.contact.id.equalsIgnoreCase(fromUser)) {
            Label timeLbl = timeLabelByMsgId.get(msgId);
            if (timeLbl != null) {
                applyTimeLabelFormat(timeLbl, updated);
            }
        }
    }

    /**
     * Marks a Secret Chat message as READ in-place when seen by the peer.
     * Never deletes the sender's message on seen; messages persist for the full agreed lifetime.
     */
    public void handlePrivateSeen(String fromUser, String msgId) {
        Models.Message updated = null;
        for (Models.ChatThread t : threads) {
            if (t.contact.id.equalsIgnoreCase(fromUser)) {
                for (Models.Message m : t.secretMessages) {
                    if (msgId != null && msgId.equals(m.msgId)) {
                        m.status = Models.DeliveryStatus.READ;
                        updated = m;
                    }
                }
            }
        }
        if (updated != null && msgId != null && !showingNewChatPicker
            && activeThread != null && activeThread.contact.id.equalsIgnoreCase(fromUser)) {
            Label timeLbl = timeLabelByMsgId.get(msgId);
            if (timeLbl != null) {
                applyTimeLabelFormat(timeLbl, updated);
            }
        }
    }

    /** Updates authoritative expiration timestamp and negotiated max(timerA, timerB) lifetime for an outgoing secret message. */
    public void handlePrivateAck(String peerEmail, String msgId, long expiresAtMs, int effectiveTtlSec) {
        Models.ChatThread matched = null;
        boolean ttlChanged = false;
        for (Models.ChatThread t : threads) {
            if (t.contact.id.equalsIgnoreCase(peerEmail)) {
                matched = t;
                if (effectiveTtlSec > 0 && t.effectiveSecretTtlSec != effectiveTtlSec) {
                    t.effectiveSecretTtlSec = effectiveTtlSec;
                    ttlChanged = true;
                }
                for (Models.Message m : t.secretMessages) {
                    if (msgId != null && msgId.equals(m.msgId) && expiresAtMs > 0) {
                        m.expiresAtEpochMs = expiresAtMs;
                    }
                }
            }
        }
        if (ttlChanged && matched != null && matched == activeThread && matched.privateMode && !showingNewChatPicker) {
            rightPane.getChildren().setAll(buildConversationPane(matched));
        }
    }

    /** Synchronizes Secret Chat ON/OFF toggle and negotiated max-duration lifetime across both participants in real time. */
    public void handleRemoteSecretState(String peerEmail, boolean active, int effectiveTtlSec) {
        if (peerEmail == null || peerEmail.isBlank()) return;
        Models.ChatThread thread = threads.stream()
            .filter(t -> t.contact.id.equalsIgnoreCase(peerEmail))
            .findFirst()
            .orElse(null);
        if (thread == null && active) {
            thread = findOrCreateThreadForSender(peerEmail);
        }
        if (thread == null) return;

        int resolvedTtl = effectiveTtlSec > 0 ? effectiveTtlSec : Math.max(thread.effectiveSecretTtlSec, secretChatTtlSec);
        boolean changed = (thread.privateMode != active) || (thread.effectiveSecretTtlSec != resolvedTtl);
        thread.effectiveSecretTtlSec = resolvedTtl;
        thread.privateMode = active;

        if (active) {
            loadSecretMessagesAsync(thread);
        }
        if (changed) {
            refreshRecentChats();
            if (!showingNewChatPicker && activeThread == thread) {
                rightPane.getChildren().setAll(buildConversationPane(thread));
            }
        }
    }

    /** Updates live blocked-by-peer status banner and disabled composer when another user blocks/unblocks us. */
    public void handleRemoteBlockStatus(String peerEmail, boolean blockedByPeer) {
        if (peerEmail == null || peerEmail.isBlank()) return;
        for (Models.Contact c : contacts) {
            if (c.id.equalsIgnoreCase(peerEmail)) {
                c.blockedByPeer = blockedByPeer;
                if (blockedByPeer) {
                    c.online = false;
                    c.typing = false;
                    c.status = "offline";
                }
            }
        }
        for (Models.ChatThread t : threads) {
            if (t.contact.id.equalsIgnoreCase(peerEmail)) {
                t.contact.blockedByPeer = blockedByPeer;
            }
        }
        refreshRecentChats();
        if (!showingNewChatPicker && activeThread != null && activeThread.contact.id.equalsIgnoreCase(peerEmail)) {
            rightPane.getChildren().setAll(buildConversationPane(activeThread));
        }
    }

    /** Removes a server-rejected optimistic media bubble and displays the error to the user. */
    public void handleMediaError(String msgId, String reason) {
        if (msgId != null && !msgId.isBlank()) {
            for (Models.ChatThread t : threads) {
                t.messages.removeIf(m -> msgId.equals(m.msgId));
                t.secretMessages.removeIf(m -> msgId.equals(m.msgId));
            }
            removeBubbleInPlace(msgId);
            refreshRecentChats();
        }
        showAlert(Alert.AlertType.ERROR, "Media Transfer Error", "Could Not Send File",
            (reason == null || reason.isBlank()) ? "Media upload was rejected by the server." : reason);
    }

    public void handleRemotePin(String chatKey, String previewText) {
        for (Models.ChatThread t : threads) {
            if (t.contact.id.equalsIgnoreCase(chatKey)) {
                if (t.privateMode) {
                    t.secretPinnedPreview = (previewText == null || previewText.isEmpty()) ? null : previewText;
                } else {
                    t.pinnedPreview = (previewText == null || previewText.isEmpty()) ? null : previewText;
                }
            }
        }
        if (!showingNewChatPicker && activeThread != null && activeThread.contact.id.equalsIgnoreCase(chatKey)) {
            rightPane.getChildren().setAll(buildConversationPane(activeThread));
        }
    }

    public void handleRemoteMessageDeleted(String chatKey, String msgId, boolean isPrivate) {
        if (chatKey == null || msgId == null) return;
        boolean pinCleared = false;
        for (Models.ChatThread t : threads) {
            if (t.contact.id.equalsIgnoreCase(chatKey)) {
                if (isPrivate) {
                    t.secretMessages.removeIf(m -> msgId.equals(m.msgId));
                    if (msgId.equals(t.secretPinnedMsgId)) {
                        t.secretPinnedMsgId = null;
                        t.secretPinnedPreview = null;
                        pinCleared = true;
                    }
                } else {
                    t.messages.removeIf(m -> msgId.equals(m.msgId));
                    if (msgId.equals(t.pinnedMsgId)) {
                        t.pinnedMsgId = null;
                        t.pinnedPreview = null;
                        pinCleared = true;
                    }
                }
            }
        }
        refreshRecentChats();
        if (!showingNewChatPicker && activeThread != null && activeThread.contact.id.equalsIgnoreCase(chatKey)) {
            if (pinCleared) {
                rightPane.getChildren().setAll(buildConversationPane(activeThread));
            } else {
                removeBubbleInPlace(msgId);
            }
        }
    }

    public void handleRemoteMessageEdited(String chatKey, String msgId, String newWireBody, boolean isPrivate) {
        if (chatKey == null || msgId == null) return;
        Models.Message editedMsg = null;
        for (Models.ChatThread t : threads) {
            if (t.contact.id.equalsIgnoreCase(chatKey)) {
                List<Models.Message> targetList = isPrivate ? t.secretMessages : t.messages;
                for (Models.Message m : targetList) {
                    if (msgId.equals(m.msgId)) {
                        Models.Message.decodeWireBody(newWireBody, m);
                        m.edited = true;
                        editedMsg = m;
                        break;
                    }
                }
            }
        }
        refreshRecentChats();
        if (editedMsg != null && !showingNewChatPicker && activeThread != null
            && activeThread.contact.id.equalsIgnoreCase(chatKey) && activeThread.privateMode == isPrivate) {
            replaceBubbleInPlace(editedMsg, activeThread);
        }
    }

    public void handleRemoteChatCleared(String chatKey) {
        if (chatKey == null) return;
        boolean hadPin = false;
        for (Models.ChatThread t : threads) {
            if (t.contact.id.equalsIgnoreCase(chatKey)) {
                if (t.pinnedPreview != null || t.secretPinnedPreview != null) hadPin = true;
                t.messages.clear();
                t.secretMessages.clear();
                t.pinnedMsgId = null;
                t.pinnedPreview = null;
                t.secretPinnedMsgId = null;
                t.secretPinnedPreview = null;
            }
        }
        refreshRecentChats();
        if (!showingNewChatPicker && activeThread != null && activeThread.contact.id.equalsIgnoreCase(chatKey)) {
            if (hadPin || activeMessagesBox == null) {
                rightPane.getChildren().setAll(buildConversationPane(activeThread));
            } else {
                activeMessagesBox.getChildren().clear();
                bubbleNodeByMsgId.clear();
                timeLabelByMsgId.clear();
            }
        }
    }

    private void confirmDeleteChatHistory(Models.ChatThread thread) {
        if (thread == null) return;
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
            "Permanently delete all chat history with " + thread.contact.getDisplayName() + "?\nThis action cannot be undone.",
            ButtonType.OK, ButtonType.CANCEL);
        confirm.setTitle("Delete Chat History");
        confirm.setHeaderText("Delete Chat History");
        ThemeHelper.styleDialog(confirm, darkMode);
        if (confirm.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;

        boolean hadPin = thread.pinnedPreview != null || thread.secretPinnedPreview != null;
        thread.messages.clear();
        thread.secretMessages.clear();
        thread.pinnedMsgId = null;
        thread.pinnedPreview = null;
        thread.secretPinnedMsgId = null;
        thread.secretPinnedPreview = null;
        if (!showingNewChatPicker && activeThread == thread) {
            if (hadPin || activeMessagesBox == null) {
                rightPane.getChildren().setAll(buildConversationPane(thread));
            } else {
                activeMessagesBox.getChildren().clear();
                bubbleNodeByMsgId.clear();
                timeLabelByMsgId.clear();
            }
        }
        refreshRecentChats();

        String peerId = thread.contact.id;
        new Thread(() -> CloudSession.deleteChatHistory(peerId), "waylink-delete-history").start();
    }

    private void confirmDeleteMessage(Models.Message msg, Models.ChatThread thread) {
        if (msg == null || thread == null) return;
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
            "Delete this message from the conversation?",
            ButtonType.OK, ButtonType.CANCEL);
        confirm.setTitle("Delete Message");
        confirm.setHeaderText(null);
        ThemeHelper.styleDialog(confirm, darkMode);
        if (confirm.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;

        boolean pinCleared = false;
        if (msg.isPrivate) {
            thread.secretMessages.remove(msg);
            if (msg.msgId != null && msg.msgId.equals(thread.secretPinnedMsgId)) {
                thread.secretPinnedMsgId = null;
                thread.secretPinnedPreview = null;
                pinCleared = true;
            }
        } else {
            thread.messages.remove(msg);
            if (msg.msgId != null && msg.msgId.equals(thread.pinnedMsgId)) {
                thread.pinnedMsgId = null;
                thread.pinnedPreview = null;
                pinCleared = true;
            }
        }
        if (!showingNewChatPicker && activeThread == thread) {
            if (pinCleared) {
                rightPane.getChildren().setAll(buildConversationPane(thread));
            } else {
                removeBubbleInPlace(msg.msgId);
            }
        }
        refreshRecentChats();

        String msgId = msg.msgId;
        String peerId = thread.contact.id;
        boolean isPrivate = msg.isPrivate;
        new Thread(() -> CloudSession.deleteMessage(msgId, peerId, isPrivate), "waylink-delete-msg").start();
    }

    public void receiveDirectMessage(String fromEmail, String msgId, long timestamp, String text,
                                     boolean isPrivate, long expiresAtMs, int effectiveTtlSec) {
        Models.ChatThread targetThread = findOrCreateThreadForSender(fromEmail);
        targetThread.contact.typing = false;
        Models.Message incoming = new Models.Message(msgId, "", timestamp, false, Models.DeliveryStatus.READ);
        Models.Message.decodeWireBody(text, incoming);
        incoming.isPrivate = isPrivate;
        if (isPrivate) {
            int ttl = effectiveTtlSec > 0 ? effectiveTtlSec : Math.max(targetThread.effectiveSecretTtlSec, secretChatTtlSec);
            boolean modeOrTtlChanged = !targetThread.privateMode || targetThread.effectiveSecretTtlSec != ttl;
            targetThread.effectiveSecretTtlSec = ttl;
            incoming.expiresAtEpochMs = expiresAtMs > 0 ? expiresAtMs : (System.currentTimeMillis() + ttl * 1000L);
            targetThread.privateMode = true;
            targetThread.secretMessages.add(incoming);
            if (modeOrTtlChanged && !showingNewChatPicker && activeThread == targetThread) {
                // Rebuild conversation pane so both users automatically enter Secret Chat with the negotiated max timer banner
                rightPane.getChildren().setAll(buildConversationPane(targetThread));
                markMessageSeen(targetThread, incoming, fromEmail);
                refreshRecentChats();
                return;
            }
        } else {
            targetThread.messages.add(incoming);
        }
        deliverIncomingToUi(targetThread, incoming, fromEmail);
    }

    public void receiveGroupMessage(String groupId, String fromEmail, String fromName, String msgId, long timestamp, String text) {
        String key = "group:" + groupId;
        Models.ChatThread targetThread = threads.stream()
            .filter(t -> t.contact.id.equalsIgnoreCase(key))
            .findFirst()
            .orElseGet(() -> {
                List<Models.Contact> loaded = CloudSession.loadGroups(currentUserEmail);
                Models.Contact grp = loaded.stream()
                    .filter(g -> g.id.equalsIgnoreCase(key))
                    .findFirst()
                    .orElseGet(() -> Models.Contact.group(groupId, "Group " + groupId, List.of(currentUserEmail, fromEmail)));
                contacts.add(grp);
                Models.ChatThread nt = new Models.ChatThread(grp, 0, List.of());
                threads.add(0, nt);
                return nt;
            });
        Models.Message incoming = new Models.Message(msgId, "", timestamp, false, Models.DeliveryStatus.READ);
        Models.Message.decodeWireBody(text, incoming);
        incoming.senderName = fromName;
        targetThread.messages.add(incoming);
        deliverIncomingToUi(targetThread, incoming, key);
    }

    public void receiveMediaMessage(String chatKey, String fromEmail, String msgId, long timestamp, String mediaType,
                                    String fileName, String fileSize, String savedPath, boolean isPrivate) {
        Models.ChatThread targetThread = findOrCreateThreadForSender(chatKey);
        targetThread.contact.typing = false;

        // Deduplicate against offline metadata row already loaded via CloudSession.loadMessages
        List<Models.Message> targetList = isPrivate ? targetThread.secretMessages : targetThread.messages;
        if (msgId != null && !msgId.isBlank()) {
            for (Models.Message existing : targetList) {
                if (msgId.equals(existing.msgId)) {
                    existing.attachmentPath = savedPath;
                    if (fileSize != null && !fileSize.isBlank()) existing.attachmentSize = fileSize;
                    if (!showingNewChatPicker && activeThread == targetThread && targetThread.privateMode == isPrivate) {
                        replaceBubbleInPlace(existing, targetThread);
                    }
                    refreshRecentChats();
                    return;
                }
            }
        }

        Models.Message incoming = Models.Message.media(msgId, mediaType, fileName, fileSize, savedPath, timestamp, false, Models.DeliveryStatus.READ, Color.web("#6415D5"));
        incoming.senderName = fromEmail;
        incoming.isPrivate = isPrivate;
        if (isPrivate) {
            int ttl = Math.max(targetThread.effectiveSecretTtlSec, secretChatTtlSec);
            boolean modeChanged = !targetThread.privateMode;
            incoming.expiresAtEpochMs = System.currentTimeMillis() + (ttl * 1000L);
            targetThread.privateMode = true;
            targetThread.secretMessages.add(incoming);
            if (modeChanged && !showingNewChatPicker && activeThread == targetThread) {
                rightPane.getChildren().setAll(buildConversationPane(targetThread));
                markMessageSeen(targetThread, incoming, fromEmail);
                refreshRecentChats();
                return;
            }
        } else {
            targetThread.messages.add(incoming);
        }
        deliverIncomingToUi(targetThread, incoming, fromEmail);
    }

    private Models.ChatThread findOrCreateThreadForSender(String key) {
        Models.ChatThread targetThread = threads.stream()
            .filter(t -> t.contact.id.equalsIgnoreCase(key))
            .findFirst()
            .orElse(null);

        if (targetThread == null) {
            Models.Contact sender = contacts.stream()
                .filter(c -> c.id.equalsIgnoreCase(key))
                .findFirst()
                .orElseGet(() -> {
                    Models.Contact found = CloudSession.findUser(key, currentUserEmail);
                    if (found == null) {
                        String namePart = key.contains("@") ? key.substring(0, key.indexOf('@')) : key;
                        found = new Models.Contact(key, namePart, "", "", "", "", "", "@" + namePart, "", "online", true, 0, Color.web("#6415D5"));
                    }
                    found.online = true;
                    found.status = "online";
                    contacts.add(found);
                    if (!key.startsWith("group:")) CloudSession.addContact(currentUserEmail, key);
                    onContactsChanged.run();
                    return found;
                });
            targetThread = new Models.ChatThread(sender, 0, List.of());
            threads.add(0, targetThread);
        }
        return targetThread;
    }

    private void deliverIncomingToUi(Models.ChatThread targetThread, Models.Message incoming, String senderEmail) {
        if (incoming.isPrivate && incoming.expiresAtEpochMs <= 0) {
            int ttl = Math.max(targetThread.effectiveSecretTtlSec, secretChatTtlSec);
            incoming.expiresAtEpochMs = System.currentTimeMillis() + (ttl * 1000L);
        }
        if (!showingNewChatPicker && activeThread == targetThread && activeMessagesBox != null
            && targetThread.privateMode == incoming.isPrivate) {
            boolean shouldAutoScroll = autoScrollPinnedToBottom || isAtOrNearBottom(activeMsgScroll, activeMessagesBox);
            if (targetThread.privateMode && targetThread.secretMessages.size() == 1) {
                activeMessagesBox.getChildren().clear();
            }
            activeMessagesBox.getChildren().add(createBubbleRow(incoming, targetThread));
            updateStatusLabel(activeStatusLbl, activeThread.contact);
            if (shouldAutoScroll) {
                scrollToBottom(activeMsgScroll);
            } else {
                autoScrollPinnedToBottom = false;
                activeJumpUnreadCount++;
                if (activeJumpBadge != null) {
                    activeJumpBadge.setText(String.valueOf(activeJumpUnreadCount));
                    activeJumpBadge.setVisible(true);
                    activeJumpBadge.setManaged(true);
                }
                if (activeJumpBtnWrap != null) {
                    activeJumpBtnWrap.setVisible(true);
                    activeJumpBtnWrap.setManaged(true);
                }
            }
            markMessageSeen(targetThread, incoming, senderEmail);
        } else {
            targetThread.unreadCount++;
            onUnreadChanged.run();
        }
        refreshRecentChats();
    }

    private void markMessageSeen(Models.ChatThread thread, Models.Message msg, String senderEmail) {
        if (socketClient == null || !socketClient.isOpen()) return;
        if (!thread.contact.isGroup && !msg.outgoing) {
            if (msg.isPrivate) {
                socketClient.sendPrivateSeen(currentUserEmail, senderEmail, msg.msgId);
            } else {
                socketClient.sendReadReceipt(currentUserEmail, senderEmail, msg.msgId);
            }
        }
    }

    public void openChatWithContact(Models.Contact contact, boolean secretMode) {
        Models.ChatThread found = threads.stream()
            .filter(t -> t.contact.id.equalsIgnoreCase(contact.id))
            .findFirst()
            .orElse(null);

        if (found == null) {
            List<Models.Message> history = CloudSession.loadMessages(currentUserEmail, contact.id);
            found = new Models.ChatThread(contact, 0, history);
            threads.add(0, found);
        }
        showingNewChatPicker = false;
        if (secretMode && !contact.isGroup && !contact.blocked && !contact.blockedByPeer) {
            found.privateMode = true;
            if (socketClient != null && socketClient.isOpen()) {
                socketClient.sendSecretState(currentUserEmail, contact.id, true);
            }
            selectThread(found, false);
            loadSecretMessagesAsync(found);
        } else {
            selectThread(found, true);
        }
    }

    public void shareContactTo(Models.Contact sharedContact, Models.Contact recipient) {
        if (sharedContact == null || recipient == null || recipient.blocked || recipient.blockedByPeer) return;
        openChatWithContact(recipient, false);
        StringBuilder sb = new StringBuilder("Shared Contact: ").append(sharedContact.getDisplayName());
        String uname = sharedContact.username == null ? "" : sharedContact.username.trim();
        if (!uname.isEmpty()) sb.append(" (").append(uname.replace("@", "")).append(")");
        String ph = sharedContact.getVisiblePhone();
        if (ph != null && !ph.isEmpty() && !"Hidden".equalsIgnoreCase(ph)) sb.append(" - ").append(ph);
        String text = sb.toString();

        long now = System.currentTimeMillis();
        Models.DeliveryStatus st = (!recipient.isGroup && recipient.online)
            ? Models.DeliveryStatus.DELIVERED : Models.DeliveryStatus.SENT;
        Models.Message msg = new Models.Message(text, now, true, st);
        activeThread.messages.add(msg);
        if (activeMessagesBox != null) {
            activeMessagesBox.getChildren().add(createBubbleRow(msg, activeThread));
        }
        refreshRecentChats();
        if (activeMsgScroll != null) scrollToBottom(activeMsgScroll);
        if (socketClient != null && socketClient.isOpen()) {
            if (recipient.isGroup) {
                socketClient.sendGroupMessage(recipient.id.substring("group:".length()), currentUserEmail, currentUserName, now, msg.msgId, text);
            } else {
                socketClient.sendDirectMessage(currentUserEmail, recipient.id, now, msg.msgId, text, false);
            }
        }
    }

    public void openSharedMediaDialog(Models.Contact contact) {
        Models.ChatThread thread = threads.stream()
            .filter(t -> t.contact.id.equalsIgnoreCase(contact.id))
            .findFirst()
            .orElse(new Models.ChatThread(contact, 0, CloudSession.loadMessages(currentUserEmail, contact.id)));

        Stage dlg = new Stage();
        dlg.setTitle("Shared Media & Links — " + contact.getDisplayName());
        Icons.applyStageIcon(dlg);

        TabPane tabs = new TabPane();
        VBox mediaList = new VBox(8);
        mediaList.setPadding(new Insets(12));
        VBox linkList = new VBox(8);
        linkList.setPadding(new Insets(12));

        for (Models.Message m : thread.messages) {
            if (m.attachmentName != null) {
                HBox item = new HBox(10, Icons.svg(Icons.DOC, 18, Color.web("#27E85A")),
                    new Label(m.attachmentName + " (" + m.attachmentSize + ")"));
                item.setAlignment(Pos.CENTER_LEFT);
                item.setStyle("-fx-cursor: hand; -fx-padding: 6;");
                item.setOnMouseClicked(e -> {
                    dlg.close();
                    openChatWithContact(contact, thread.privateMode);
                    Platform.runLater(() -> scrollToMessage(m.msgId));
                });
                mediaList.getChildren().add(item);
            }
            if (m.text != null) {
                Matcher mat = URL_PATTERN.matcher(m.text);
                while (mat.find()) {
                    String url = mat.group(1);
                    Hyperlink hl = new Hyperlink(url);
                    hl.setOnAction(e -> {
                        dlg.close();
                        openChatWithContact(contact, thread.privateMode);
                        Platform.runLater(() -> scrollToMessage(m.msgId));
                    });
                    linkList.getChildren().add(hl);
                }
            }
        }
        if (mediaList.getChildren().isEmpty()) mediaList.getChildren().add(new Label("No shared media or files yet."));
        if (linkList.getChildren().isEmpty()) linkList.getChildren().add(new Label("No shared links yet."));

        Tab t1 = new Tab("Media & Files", new ScrollPane(mediaList));
        t1.setClosable(false);
        Tab t2 = new Tab("Links", new ScrollPane(linkList));
        t2.setClosable(false);
        tabs.getTabs().addAll(t1, t2);

        Scene scene = new Scene(tabs, 460, 400);
        UITheme.apply(tabs);
        ThemeHelper.styleScene(scene, darkMode);
        dlg.getIcons().setAll(Icons.renderWaylinkTaskbarIcon(32), Icons.renderWaylinkTaskbarIcon(128));
        dlg.setScene(scene);
        dlg.show();
    }

    private VBox buildLeftSidebar() {
        VBox sidebar = new VBox();
        sidebar.getStyleClass().add("sidebar");
        sidebar.setPrefWidth(320);
        sidebar.setMinWidth(280);

        Node logo = Icons.waylinkLogo(28, false);
        HBox wordmark = Icons.waylinkWordmark(18, true);
        HBox brand = new HBox(4, logo, wordmark);
        brand.setAlignment(Pos.CENTER_LEFT);

        Button groupBtn = new Button("", Icons.svg(Icons.GROUP_ADD, 16, Color.web("#6415D5")));
        groupBtn.getStyleClass().add("secondary-btn");
        configureIconButton(groupBtn);
        groupBtn.setTooltip(new Tooltip("Create Group"));
        groupBtn.setOnAction(e -> showCreateGroupDialog());

        Button newChatBtn = new Button("New Chat", Icons.svg(Icons.NEW_CHAT, 14, Color.web("#27E85A")));
        newChatBtn.getStyleClass().add("secondary-btn");
        configureIconButton(newChatBtn);
        newChatBtn.setOnAction(e -> showNewChatScreen());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox header = new HBox(6, brand, spacer, groupBtn, newChatBtn);
        header.getStyleClass().add("header-bar");
        header.setAlignment(Pos.CENTER_LEFT);

        searchField.setPromptText("Search recent chats");
        searchField.getStyleClass().add("search-input");
        HBox.setHgrow(searchField, Priority.ALWAYS);
        searchField.textProperty().addListener((obs, o, n) -> refreshRecentChats());

        HBox searchBox = new HBox(8, Icons.svg(Icons.SEARCH, 16, Color.web("#8E92A4")), searchField);
        searchBox.getStyleClass().add("search-box");
        searchBox.setAlignment(Pos.CENTER_LEFT);

        VBox searchWrap = new VBox(searchBox);
        searchWrap.setPadding(new Insets(8, 12, 6, 12));

        Label recentsLbl = new Label("RECENT CHATS");
        recentsLbl.setStyle("-fx-font-size: 11px; -fx-font-weight: bold; -fx-text-fill: #8E92A4;");
        recentsLbl.setPadding(new Insets(4, 14, 4, 14));

        ScrollPane scroll = new ScrollPane(recentChatsList);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        sidebar.getChildren().addAll(header, searchWrap, recentsLbl, scroll);
        refreshRecentChats();
        return sidebar;
    }

    public void refreshRecentChats() {
        recentChatsList.getChildren().clear();
        String query = searchField.getText() == null ? "" : searchField.getText().trim().toLowerCase();

        List<Models.ChatThread> filtered = threads.stream()
            .filter(t -> !t.contact.blocked)
            .filter(t -> query.isEmpty()
                || t.contact.getFullName().toLowerCase().contains(query)
                || t.getLastMessagePreview().toLowerCase().contains(query))
            .collect(Collectors.toList());

        if (filtered.isEmpty()) {
            Label empty = new Label("No chats yet. Click New Chat to add a contact and start messaging.");
            empty.getStyleClass().add("row-subtitle");
            empty.setWrapText(true);
            empty.setPadding(new Insets(20));
            recentChatsList.getChildren().add(empty);
            return;
        }

        for (Models.ChatThread thread : filtered) {
            boolean selected = !showingNewChatPicker && thread == activeThread;
            HBox row = new HBox(12);
            row.getStyleClass().add(selected ? "list-row-selected" : "list-row");
            row.setAlignment(Pos.CENTER_LEFT);

            StackPane avatar = Icons.avatar(
                thread.contact.getInitials(), thread.contact.avatarColor, thread.contact.avatarPath, 44,
                !thread.contact.isGroup && thread.contact.online
            );

            Label name = new Label((thread.privateMode ? "\uD83D\uDD12 " : "") + thread.contact.getFullName());
            name.getStyleClass().add("row-title");
            Label time = new Label(thread.getLastTime(use24HourFormat));
            time.getStyleClass().add("row-time");
            Region topSpacer = new Region();
            HBox.setHgrow(topSpacer, Priority.ALWAYS);
            HBox topLine = new HBox(6, name, topSpacer, time);
            topLine.setAlignment(Pos.CENTER_LEFT);

            String previewText = thread.getLastMessagePreview();
            Node previewNode;
            if (!thread.contact.typing && EmojiUtil.containsEmoji(previewText)) {
                Color subColor = darkMode ? Color.web("#9CA3AF") : Color.web("#52525B");
                javafx.scene.text.TextFlow pf = EmojiUtil.buildMessageFlow(previewText, 13, subColor, 180);
                pf.setMaxWidth(180);
                pf.setMaxHeight(20);
                Rectangle clip = new Rectangle(180, 20);
                pf.setClip(clip);
                previewNode = pf;
            } else {
                Label preview = new Label(previewText);
                if (thread.contact.typing) {
                    preview.setStyle("-fx-font-size: 13px; -fx-text-fill: #27E85A; -fx-font-style: italic;");
                } else {
                    preview.getStyleClass().add("row-subtitle");
                }
                preview.setMaxWidth(175);
                preview.setEllipsisString("...");
                previewNode = preview;
            }

            HBox bottomLine = new HBox(6, previewNode);
            bottomLine.setAlignment(Pos.CENTER_LEFT);

            if (thread.unreadCount > 0) {
                Region bSpacer = new Region();
                HBox.setHgrow(bSpacer, Priority.ALWAYS);
                Label badge = new Label(String.valueOf(thread.unreadCount));
                badge.getStyleClass().add("unread-badge");
                bottomLine.getChildren().addAll(bSpacer, badge);
            }

            VBox textCol = new VBox(3, topLine, bottomLine);
            HBox.setHgrow(textCol, Priority.ALWAYS);

            row.getChildren().addAll(avatar, textCol);
            ContextMenu rowCtx = new ContextMenu();
            MenuItem delHistItem = new MenuItem("Delete Chat History");
            delHistItem.setOnAction(ev -> confirmDeleteChatHistory(thread));
            rowCtx.getItems().add(delHistItem);
            row.setOnContextMenuRequested(ev -> {
                rowCtx.show(row, ev.getScreenX(), ev.getScreenY());
                ev.consume();
            });
            row.setOnMouseClicked(e -> {
                if (e.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
                showingNewChatPicker = false;
                selectThread(thread);
            });
            recentChatsList.getChildren().add(row);
        }
    }

    private void selectThread(Models.ChatThread thread) {
        selectThread(thread, true);
    }

    private void selectThread(Models.ChatThread thread, boolean syncSecretFromServer) {
        stopActiveAudioAndRec();
        this.activeThread = thread;
        thread.unreadCount = 0;
        onUnreadChanged.run();
        for (Models.Message m : new ArrayList<>(thread.activeMessages())) {
            if (!m.outgoing) markMessageSeen(thread, m, thread.contact.id);
        }
        refreshRecentChats();
        rightPane.getChildren().setAll(buildConversationPane(thread));
        if (syncSecretFromServer && !thread.contact.isGroup) {
            syncSecretStateAsync(thread);
        }
    }

    private void stopActiveAudioAndRec() {
        if (activeRecTimer != null) {
            activeRecTimer.stop();
            activeRecTimer = null;
        }
        if (isRecording && activeRecorder != null) {
            File f = activeRecorder.stop();
            if (f != null && f.exists()) f.delete();
            isRecording = false;
        }
        if (activeVoicePlayer != null) {
            try { activeVoicePlayer.stop(); activeVoicePlayer.dispose(); } catch (Exception ignored) {}
            activeVoicePlayer = null;
        }
        if (activeVoiceResetUi != null) {
            activeVoiceResetUi.run();
            activeVoiceResetUi = null;
        }
    }

    private void showCreateGroupDialog() {
        Stage dlg = new Stage();
        dlg.initModality(javafx.stage.Modality.APPLICATION_MODAL);
        if (getScene() != null && getScene().getWindow() != null) dlg.initOwner(getScene().getWindow());
        dlg.setTitle("Create Group");
        Icons.applyStageIcon(dlg);

        TextField nameField = new TextField();
        nameField.setPromptText("Group name (e.g. Project Team)");
        nameField.getStyleClass().add("login-field");

        VBox membersBox = new VBox(6);
        List<CheckBox> checks = new ArrayList<>();
        for (Models.Contact c : contacts) {
            if (!c.isGroup && !c.blocked) {
                CheckBox cb = new CheckBox();
                cb.setUserData(c.id);
                checks.add(cb);
                HBox person = Icons.personRow(c, 32, null);
                HBox.setHgrow(person, Priority.ALWAYS);
                HBox row = new HBox(10, cb, person);
                row.getStyleClass().add("list-row");
                row.setAlignment(Pos.CENTER_LEFT);
                row.setOnMouseClicked(e -> {
                    if (e.getTarget() != cb) cb.setSelected(!cb.isSelected());
                });
                membersBox.getChildren().add(row);
            }
        }
        ScrollPane sp = new ScrollPane(membersBox);
        sp.setPrefHeight(200);
        sp.setFitToWidth(true);

        Button confirmSendBtn = Icons.sendIconButton("Create Group", () -> {
            String gName = nameField.getText() == null ? "" : nameField.getText().trim();
            if (gName.isEmpty()) return;
            List<String> selected = checks.stream()
                .filter(CheckBox::isSelected)
                .map(cb -> (String) cb.getUserData())
                .toList();
            try {
                String gid = CloudSession.createGroup(currentUserEmail, gName, selected);
                List<String> allMems = new ArrayList<>(selected);
                allMems.add(currentUserEmail);
                Models.Contact grp = Models.Contact.group(gid, gName, allMems);
                contacts.add(grp);
                onContactsChanged.run();
                openChatWithContact(grp, false);

                long now = System.currentTimeMillis();
                String notice = "You have been added to " + gName;
                Models.Message sysMsg = new Models.Message(notice, now, true, Models.DeliveryStatus.DELIVERED);
                activeThread.messages.add(sysMsg);
                if (socketClient != null && socketClient.isOpen()) {
                    socketClient.sendGroupMessage(gid, currentUserEmail, currentUserName, now, sysMsg.msgId, notice);
                }
                rightPane.getChildren().setAll(buildConversationPane(activeThread));
                dlg.close();
            } catch (Exception ex) {
                Alert a = new Alert(Alert.AlertType.ERROR, "Could not create group: " + ex.getMessage(), ButtonType.OK);
                ThemeHelper.styleDialog(a, darkMode);
                a.showAndWait();
            }
        });
        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().add("secondary-btn");
        cancelBtn.setOnAction(e -> dlg.close());

        Region fSpacer = new Region();
        HBox.setHgrow(fSpacer, Priority.ALWAYS);
        HBox footer = new HBox(10, confirmSendBtn, fSpacer, cancelBtn);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.setPadding(new Insets(8, 0, 0, 0));

        Label nameLbl = new Label("Group Name:");
        nameLbl.getStyleClass().add("row-title");
        Label memLbl = new Label("Add Members:");
        memLbl.getStyleClass().add("row-title");

        VBox content = new VBox(10, nameLbl, nameField, memLbl, sp, footer);
        content.getStyleClass().addAll("grouped-bg");
        content.setPadding(new Insets(18));

        Scene scene = new Scene(content, 400, 380);
        ThemeHelper.styleScene(scene, darkMode);
        dlg.setScene(scene);
        dlg.showAndWait();
    }

    private void showNewChatScreen() {
        showingNewChatPicker = true;
        refreshRecentChats();

        VBox card = new VBox(14);
        card.setAlignment(Pos.CENTER);
        card.setMaxWidth(430);
        card.setPadding(new Insets(28));
        card.getStyleClass().add("login-card");

        Node icon = Icons.svg(Icons.CHAT_BUBBLE, 42, Color.web("#27E85A"));
        Label title = new Label("Start a New Chat");
        title.getStyleClass().add("header-title");
        Label sub = new Label("Add a Waylink contact by email or @username, or pick an existing contact.");
        sub.getStyleClass().add("row-subtitle");
        sub.setWrapText(true);

        TextField lookupField = new TextField();
        lookupField.setPromptText("Enter email or @username to add...");
        lookupField.getStyleClass().add("login-field");
        HBox.setHgrow(lookupField, Priority.ALWAYS);

        Button addBtn = new Button("Add Contact");
        addBtn.getStyleClass().add("secondary-btn");

        HBox addRow = new HBox(8, lookupField, addBtn);
        addRow.setAlignment(Pos.CENTER);

        Label addStatus = new Label();
        addStatus.setWrapText(true);
        addStatus.setVisible(false);
        addStatus.setManaged(false);

        List<Models.Contact> availableContacts = contacts.stream()
            .filter(c -> !c.blocked)
            .collect(Collectors.toList());
        ComboBox<Models.Contact> picker = new ComboBox<>();
        picker.getItems().addAll(availableContacts);
        picker.setMaxWidth(Double.MAX_VALUE);
        picker.setPromptText(availableContacts.isEmpty() ? "Add a contact above first" : "Select a contact...");
        picker.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(Models.Contact item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                } else {
                    setText(null);
                    setGraphic(Icons.personRow(item, 24, null));
                }
            }
        });
        picker.setButtonCell(new ListCell<>() {
            @Override
            protected void updateItem(Models.Contact item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setGraphic(null);
                    setText(availableContacts.isEmpty() ? "No contacts added yet" : "Select a contact...");
                } else {
                    setText(null);
                    setGraphic(Icons.personRow(item, 22, null));
                }
            }
        });
        if (!availableContacts.isEmpty()) picker.getSelectionModel().selectFirst();

        addBtn.setOnAction(e -> {
            String query = lookupField.getText() == null ? "" : lookupField.getText().trim();
            if (query.isEmpty()) return;
            Models.Contact found = CloudSession.findUser(query, currentUserEmail);
            if (found == null) {
                addStatus.setText("No verified Waylink user found for \"" + query + "\".");
                addStatus.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px;");
                addStatus.setVisible(true);
                addStatus.setManaged(true);
                return;
            }
            boolean already = contacts.stream().anyMatch(c -> c.id.equalsIgnoreCase(found.id));
            if (!already) {
                contacts.add(found);
                CloudSession.addContact(currentUserEmail, found.id);
                picker.getItems().add(found);
                onContactsChanged.run();
            }
            picker.getSelectionModel().select(found);
            addStatus.setText("Added " + found.getFullName() + " to your contacts!");
            addStatus.setStyle("-fx-text-fill: #27E85A; -fx-font-size: 12px;");
            addStatus.setVisible(true);
            addStatus.setManaged(true);
            lookupField.clear();
        });

        Button startBtn = new Button("Start Chat");
        startBtn.getStyleClass().add("primary-btn");
        startBtn.setMaxWidth(Double.MAX_VALUE);
        startBtn.setDisable(contacts.isEmpty());
        picker.valueProperty().addListener((obs, o, n) -> startBtn.setDisable(n == null));
        startBtn.setOnAction(e -> {
            Models.Contact selected = picker.getValue();
            if (selected != null) openChatWithContact(selected, false);
        });

        card.getChildren().addAll(icon, title, sub, addRow, addStatus, picker, startBtn);
        StackPane wrapper = new StackPane(card);
        wrapper.getStyleClass().add("chat-canvas");
        wrapper.setPadding(new Insets(24));
        rightPane.getChildren().setAll(wrapper);
    }

    private BorderPane buildConversationPane(Models.ChatThread thread) {
        BorderPane pane = new BorderPane();

        Button backChatsBtn = new Button("Chats", Icons.svg(Icons.CHEVRON_LEFT, 18, Color.web("#27E85A")));
        backChatsBtn.getStyleClass().add("link-btn");
        configureIconButton(backChatsBtn);
        backChatsBtn.setOnAction(e -> showNewChatScreen());

        Label contactName = new Label(thread.contact.getFullName());
        contactName.getStyleClass().add("header-title");
        Label statusLbl = new Label();
        this.activeStatusLbl = statusLbl;
        updateStatusLabel(statusLbl, thread.contact);

        VBox titleBox = new VBox(1, contactName, statusLbl);
        titleBox.setAlignment(Pos.CENTER);
        titleBox.setStyle("-fx-cursor: hand;");
        titleBox.setOnMouseClicked(e -> {
            if (!thread.contact.isGroup) onOpenContactInfo.accept(thread.contact);
        });

        // Secret chat toggle (only 1-to-1, synchronized with peer)
        boolean composerLocked = thread.contact.blocked || thread.contact.blockedByPeer;
        Button privateBtn = new Button();
        privateBtn.setGraphic(Icons.svg(Icons.LOCK, 18, thread.privateMode ? Color.web("#27E85A") : Color.web("#8E92A4")));
        privateBtn.getStyleClass().add("icon-btn");
        configureIconButton(privateBtn);
        privateBtn.setTooltip(new Tooltip(thread.privateMode ? "Exit Secret Chat" : "Secret Chat"));
        privateBtn.setVisible(!thread.contact.isGroup);
        privateBtn.setManaged(!thread.contact.isGroup);
        privateBtn.setDisable(composerLocked);
        privateBtn.setOnAction(e -> {
            if (composerLocked) return;
            thread.privateMode = !thread.privateMode;
            if (socketClient != null && socketClient.isOpen()) {
                socketClient.sendSecretState(currentUserEmail, thread.contact.id, thread.privateMode);
            }
            rightPane.getChildren().setAll(buildConversationPane(thread));
            refreshRecentChats();
            if (thread.privateMode) {
                loadSecretMessagesAsync(thread);
            }
        });

        // Add group member & Leave Group buttons (only groups)
        Button addMemberBtn = new Button();
        addMemberBtn.setGraphic(Icons.svg(Icons.GROUP_ADD, 18, Color.web("#27E85A")));
        addMemberBtn.getStyleClass().add("icon-btn");
        configureIconButton(addMemberBtn);
        addMemberBtn.setTooltip(new Tooltip("Add Member to Group"));
        addMemberBtn.setVisible(thread.contact.isGroup);
        addMemberBtn.setManaged(thread.contact.isGroup);
        addMemberBtn.setOnAction(e -> promptAddGroupMember(thread));

        Button leaveGroupBtn = new Button("Leave");
        leaveGroupBtn.getStyleClass().add("danger-btn");
        configureIconButton(leaveGroupBtn);
        leaveGroupBtn.setStyle("-fx-font-size: 12px; -fx-padding: 4 8 4 8;");
        leaveGroupBtn.setVisible(thread.contact.isGroup);
        leaveGroupBtn.setManaged(thread.contact.isGroup);
        leaveGroupBtn.setOnAction(e -> confirmLeaveGroup(thread));

        Button mediaLinksBtn = new Button();
        mediaLinksBtn.setGraphic(Icons.svg(Icons.LINK, 18, Color.web("#8E92A4")));
        mediaLinksBtn.getStyleClass().add("icon-btn");
        configureIconButton(mediaLinksBtn);
        mediaLinksBtn.setTooltip(new Tooltip("Shared Media & Links"));
        mediaLinksBtn.setOnAction(e -> openSharedMediaDialog(thread.contact));

        Button deleteHistoryBtn = new Button();
        deleteHistoryBtn.setGraphic(Icons.svg(Icons.DELETE_TRASH, 18, Color.web("#FF453A")));
        deleteHistoryBtn.getStyleClass().add("icon-btn");
        configureIconButton(deleteHistoryBtn);
        deleteHistoryBtn.setTooltip(new Tooltip("Delete Chat History"));
        deleteHistoryBtn.setOnAction(e -> confirmDeleteChatHistory(thread));

        Button videoCallBtn = new Button();
        videoCallBtn.setGraphic(Icons.svg(Icons.VIDEO_CALL, 20, Color.web("#27E85A")));
        videoCallBtn.getStyleClass().add("icon-btn");
        configureIconButton(videoCallBtn);
        videoCallBtn.setTooltip(new Tooltip("Video Call"));
        videoCallBtn.setOnAction(e -> showCallAlert(thread.contact, true));

        Button callBtn = new Button();
        callBtn.setGraphic(Icons.svg(Icons.CALL, 18, Color.web("#6415D5")));
        callBtn.getStyleClass().add("icon-btn");
        configureIconButton(callBtn);
        callBtn.setTooltip(new Tooltip("Voice Call"));
        callBtn.setOnAction(e -> showCallAlert(thread.contact, false));

        StackPane avatar = Icons.avatar(
            thread.contact.getInitials(), thread.contact.avatarColor, thread.contact.avatarPath, 36,
            !thread.contact.isGroup && thread.contact.online
        );
        avatar.setStyle("-fx-cursor: hand;");
        avatar.setOnMouseClicked(e -> {
            if (!thread.contact.isGroup) onOpenContactInfo.accept(thread.contact);
        });

        Region leftSpacer = new Region();
        Region rightSpacer = new Region();
        HBox.setHgrow(leftSpacer, Priority.ALWAYS);
        HBox.setHgrow(rightSpacer, Priority.ALWAYS);

        HBox header = new HBox(8, backChatsBtn, leftSpacer, titleBox, rightSpacer,
            addMemberBtn, leaveGroupBtn, privateBtn, mediaLinksBtn, deleteHistoryBtn, videoCallBtn, callBtn, avatar);
        header.getStyleClass().add("header-bar");
        header.setAlignment(Pos.CENTER);

        VBox topStack = new VBox(header);

        if (thread.contact.blocked) {
            Label bLbl = new Label("You blocked this user. Unblock in Settings -> Blocked Users to chat.");
            bLbl.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px; -fx-font-weight: bold;");
            HBox bBar = new HBox(bLbl);
            bBar.setStyle("-fx-padding: 6 14 6 14; -fx-background-color: -bg-secondary;");
            bBar.setAlignment(Pos.CENTER);
            topStack.getChildren().add(bBar);
        }

        if (thread.contact.blockedByPeer && !thread.contact.isGroup) {
            topStack.getChildren().add(buildTopNoticeBanner(Icons.BLOCK, "You are blocked by " + formatAtUsername(thread.contact), null));
        }

        if (thread.privateMode && !thread.contact.isGroup) {
            int negotiatedTtl = thread.effectiveSecretTtlSec > 0 ? thread.effectiveSecretTtlSec : secretChatTtlSec;
            Button exitSecretBtn = new Button("Exit Secret Chat");
            exitSecretBtn.getStyleClass().add("secondary-btn");
            configureIconButton(exitSecretBtn);
            exitSecretBtn.setStyle("-fx-font-size: 11px; -fx-padding: 3 10 3 10;");
            exitSecretBtn.setOnAction(e -> {
                thread.privateMode = false;
                if (socketClient != null && socketClient.isOpen()) {
                    socketClient.sendSecretState(currentUserEmail, thread.contact.id, false);
                }
                rightPane.getChildren().setAll(buildConversationPane(thread));
                refreshRecentChats();
            });
            topStack.getChildren().add(buildTopNoticeBanner(
                Icons.LOCK,
                "The time for the secret chat lifetime is " + formatSecretTimerLabel(negotiatedTtl),
                exitSecretBtn
            ));
        }

        String activePinnedPreview = thread.privateMode ? thread.secretPinnedPreview : thread.pinnedPreview;
        String activePinnedId = thread.privateMode ? thread.secretPinnedMsgId : thread.pinnedMsgId;
        if (activePinnedPreview != null && !activePinnedPreview.isEmpty()) {
            Node pinNode;
            if (EmojiUtil.containsEmoji(activePinnedPreview)) {
                Color subColor = darkMode ? Color.web("#9CA3AF") : Color.web("#52525B");
                javafx.scene.text.TextFlow pf = EmojiUtil.buildMessageFlow("Pinned: " + activePinnedPreview, 13, subColor, 420);
                pf.setMaxWidth(420);
                pf.setMaxHeight(22);
                pf.setClip(new Rectangle(420, 22));
                pinNode = pf;
            } else {
                Label pinLbl = new Label("Pinned: " + activePinnedPreview);
                pinLbl.getStyleClass().add("row-subtitle");
                pinLbl.setMaxWidth(420);
                pinNode = pinLbl;
            }
            Region psp = new Region();
            HBox.setHgrow(psp, Priority.ALWAYS);
            Button unpinBtn = new Button();
            unpinBtn.setGraphic(Icons.svg(Icons.CLOSE, 14, Color.web("#8E92A4")));
            unpinBtn.getStyleClass().add("icon-btn");
            configureIconButton(unpinBtn);
            unpinBtn.setTooltip(new Tooltip("Unpin message"));
            unpinBtn.setOnAction(e -> {
                if (thread.privateMode) {
                    thread.secretPinnedMsgId = null;
                    thread.secretPinnedPreview = null;
                } else {
                    thread.pinnedMsgId = null;
                    thread.pinnedPreview = null;
                    if (socketClient != null) socketClient.sendPin(currentUserEmail, thread.contact.id, "");
                }
                rightPane.getChildren().setAll(buildConversationPane(thread));
            });
            HBox pinBar = new HBox(8, Icons.svg(Icons.PIN, 15, Color.web("#27E85A")), pinNode, psp, unpinBtn);
            pinBar.getStyleClass().add("pinned-banner");
            pinBar.setAlignment(Pos.CENTER_LEFT);
            pinBar.setStyle("-fx-cursor: hand;");
            pinBar.setOnMouseClicked(e -> {
                if (activePinnedId != null) scrollToMessage(activePinnedId);
            });
            topStack.getChildren().add(pinBar);
        }

        // Quoted Reply / Edit Message Composer Preview Bar
        Models.Message[] replyingTo = {null};
        Models.Message[] editingMsg = {null};
        Label replyWhoLbl = new Label();
        replyWhoLbl.setStyle("-fx-font-size: 12px; -fx-font-weight: bold; -fx-text-fill: " + (darkMode ? "#27E85A;" : "#6415D5;"));
        StackPane replySnippetSlot = new StackPane();
        replySnippetSlot.setAlignment(Pos.CENTER_LEFT);
        replySnippetSlot.setMaxWidth(480);
        VBox replyTextCol = new VBox(2, replyWhoLbl, replySnippetSlot);
        HBox.setHgrow(replyTextCol, Priority.ALWAYS);

        Button cancelReplyBtn = new Button();
        cancelReplyBtn.setGraphic(Icons.svg(Icons.CLOSE, 14, Color.web("#8E92A4")));
        cancelReplyBtn.getStyleClass().add("icon-btn");
        configureIconButton(cancelReplyBtn);
        cancelReplyBtn.setTooltip(new Tooltip("Cancel"));

        HBox replyInnerBox = new HBox(10, Icons.replyIcon(darkMode, 16), replyTextCol, cancelReplyBtn);
        replyInnerBox.getStyleClass().add("reply-preview-box");
        replyInnerBox.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(replyInnerBox, Priority.ALWAYS);

        HBox replyPreviewBar = new HBox(replyInnerBox);
        replyPreviewBar.getStyleClass().add("reply-preview-bar");
        replyPreviewBar.setVisible(false);
        replyPreviewBar.setManaged(false);

        cancelReplyBtn.setOnAction(e -> {
            replyingTo[0] = null;
            editingMsg[0] = null;
            replyPreviewBar.setVisible(false);
            replyPreviewBar.setManaged(false);
        });

        bubbleNodeByMsgId.clear();
        timeLabelByMsgId.clear();
        this.autoScrollPinnedToBottom = true;
        this.lastMeasuredContentHeight = 0.0;
        VBox messagesBox = new VBox(8);
        messagesBox.setPadding(new Insets(14, 16, 14, 16));
        ScrollPane msgScroll = new ScrollPane(messagesBox);
        msgScroll.setFitToWidth(true);
        msgScroll.setFocusTraversable(false);
        msgScroll.getStyleClass().add("chat-canvas");
        this.activeMessagesBox = messagesBox;
        this.activeMsgScroll = msgScroll;
        this.activeJumpUnreadCount = 0;

        // Floating Jump-to-Bottom Button (green circle + downward arrow + outside-edge unread counter badge)
        Button jumpBtn = new Button();
        jumpBtn.setGraphic(Icons.svg(Icons.ARROW_DOWN, 20, darkMode ? Color.web("#121318") : Color.WHITE));
        jumpBtn.getStyleClass().add("jump-bottom-btn");
        configureIconButton(jumpBtn);
        jumpBtn.setTooltip(new Tooltip("Jump to latest messages"));
        jumpBtn.setOnAction(e -> scrollToBottom(msgScroll));

        Label jumpBadge = new Label("0");
        jumpBadge.getStyleClass().add("jump-bottom-badge");
        jumpBadge.setMouseTransparent(true);
        jumpBadge.setVisible(false);
        jumpBadge.setManaged(false);

        StackPane jumpWrap = new StackPane(jumpBtn, jumpBadge);
        jumpWrap.setPickOnBounds(false);
        jumpWrap.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        StackPane.setAlignment(jumpBtn, Pos.CENTER);
        StackPane.setAlignment(jumpBadge, Pos.TOP_RIGHT);
        StackPane.setMargin(jumpBadge, new Insets(-7, -7, 0, 0));
        jumpWrap.setVisible(false);
        jumpWrap.setManaged(false);
        this.activeJumpBadge = jumpBadge;
        this.activeJumpBtnWrap = jumpWrap;

        // Detect deliberate upward wheel scroll so we unpin auto-scroll immediately
        msgScroll.addEventFilter(javafx.scene.input.ScrollEvent.SCROLL, ev -> {
            if (ev.getDeltaY() > 0 && isScrollable(msgScroll, messagesBox)) {
                autoScrollPinnedToBottom = false;
            }
        });

        msgScroll.vvalueProperty().addListener((obs, o, n) -> {
            if (programmaticScroll) return;
            // Ignore transient vvalue dip caused by messagesBox growing in height during layout
            if (Math.abs(messagesBox.getHeight() - lastMeasuredContentHeight) > 1.0) return;
            if (isAtOrNearBottom(msgScroll, messagesBox)) {
                autoScrollPinnedToBottom = true;
                activeJumpUnreadCount = 0;
                jumpBadge.setVisible(false);
                jumpBadge.setManaged(false);
                jumpWrap.setVisible(false);
                jumpWrap.setManaged(false);
            } else if (isScrollable(msgScroll, messagesBox) && n.doubleValue() < 0.94) {
                autoScrollPinnedToBottom = false;
            }
        });

        // Follow bottom seamlessly after JavaFX finishes laying out newly added bubbles
        messagesBox.heightProperty().addListener((obs, oldH, newH) -> {
            lastMeasuredContentHeight = newH.doubleValue();
            if (autoScrollPinnedToBottom) {
                programmaticScroll = true;
                try {
                    msgScroll.setVvalue(1.0);
                } finally {
                    programmaticScroll = false;
                }
                Platform.runLater(() -> {
                    if (autoScrollPinnedToBottom) {
                        programmaticScroll = true;
                        try {
                            msgScroll.setVvalue(1.0);
                        } finally {
                            programmaticScroll = false;
                        }
                    }
                });
            }
        });

        StackPane chatCenterStack = new StackPane(msgScroll, jumpWrap);
        StackPane.setAlignment(jumpWrap, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(jumpWrap, new Insets(0, 18, 16, 0));

        List<Models.Message> visibleMessages = thread.activeMessages();

        // Composer with Cut/Copy/Paste context menu
        Button attachBtn = new Button();
        attachBtn.setGraphic(Icons.svg(Icons.ATTACH_FILE, 20, Color.web("#8E92A4")));
        attachBtn.getStyleClass().add("icon-btn");
        configureIconButton(attachBtn);
        attachBtn.setTooltip(new Tooltip("Send Image, Video, Music, or Document"));

        javafx.scene.text.Font inputFont = javafx.scene.text.Font.font("Segoe UI", 14);
        TextField input = new TextField();
        input.setFont(inputFont);
        input.setPromptText(thread.contact.blockedByPeer
            ? ("You are blocked by " + formatAtUsername(thread.contact))
            : (thread.privateMode ? "Secret message..." : "Message"));
        input.getStyleClass().add("composer-input");
        input.setStyle("-fx-padding: 4 8 4 8;");

        HBox emojiOverlay = new HBox(0);
        emojiOverlay.setAlignment(Pos.CENTER_LEFT);
        emojiOverlay.setPadding(new Insets(4, 8, 4, 8));
        emojiOverlay.setMouseTransparent(true);
        emojiOverlay.setVisible(false);

        StackPane inputStack = new StackPane(emojiOverlay, input);
        inputStack.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(inputStack, Priority.ALWAYS);
        javafx.scene.shape.Rectangle inputClip = new javafx.scene.shape.Rectangle();
        inputClip.widthProperty().bind(inputStack.widthProperty());
        inputClip.heightProperty().bind(inputStack.heightProperty());
        emojiOverlay.setClip(inputClip);

        Runnable syncEmojiOverlay = () -> {
            String txt = input.getText();
            if (txt != null && EmojiUtil.containsEmoji(txt)) {
                Color txtColor = darkMode ? Color.web("#F5F5F7") : Color.web("#111111");
                java.util.List<javafx.scene.Node> nodes = new java.util.ArrayList<>();
                for (Object[] seg : EmojiUtil.segment(txt)) {
                    if ((int) seg[0] == 0) {
                        javafx.scene.text.Text t = new javafx.scene.text.Text((String) seg[1]);
                        t.setFont(inputFont);
                        t.setFill(txtColor);
                        nodes.add(t);
                    } else {
                        String token = (String) seg[1];
                        javafx.scene.text.Text probe = new javafx.scene.text.Text(token);
                        probe.setFont(inputFont);
                        double w = probe.getLayoutBounds().getWidth();
                        double h = probe.getLayoutBounds().getHeight();
                        double imgSize = 16;
                        ImageView iv = new ImageView(EmojiUtil.image(token, imgSize));
                        iv.setFitWidth(imgSize);
                        iv.setFitHeight(imgSize);
                        iv.setPreserveRatio(true);
                        StackPane cell = new StackPane(iv);
                        cell.setAlignment(Pos.CENTER);
                        cell.setMinWidth(w);
                        cell.setPrefWidth(w);
                        cell.setMaxWidth(w);
                        cell.setMinHeight(h);
                        cell.setPrefHeight(h);
                        cell.setMaxHeight(h);
                        nodes.add(cell);
                    }
                }
                emojiOverlay.getChildren().setAll(nodes);
                emojiOverlay.setVisible(true);
                input.setStyle("-fx-padding: 4 8 4 8; -fx-background-color: transparent; -fx-text-fill: transparent; -fx-prompt-text-fill: transparent; -fx-highlight-text-fill: transparent; -fx-highlight-fill: rgba(100, 21, 213, 0.35);");
            } else {
                emojiOverlay.getChildren().clear();
                emojiOverlay.setVisible(false);
                input.setStyle("-fx-padding: 4 8 4 8;");
            }
        };
        input.textProperty().addListener((obs, o, n) -> syncEmojiOverlay.run());

        ContextMenu inputMenu = new ContextMenu();
        MenuItem miCut = new MenuItem("Cut");
        miCut.setOnAction(e -> { input.cut(); syncEmojiOverlay.run(); });
        MenuItem miCopy = new MenuItem("Copy");
        miCopy.setOnAction(e -> input.copy());
        MenuItem miPaste = new MenuItem("Paste");
        miPaste.setOnAction(e -> { input.paste(); syncEmojiOverlay.run(); });
        MenuItem miAll = new MenuItem("Select All");
        miAll.setOnAction(e -> input.selectAll());
        inputMenu.getItems().addAll(miCut, miCopy, miPaste, new SeparatorMenuItem(), miAll);
        input.setContextMenu(inputMenu);

        // Reliable Windows clipboard shortcuts (Ctrl+C/X/V/A) in Normal & Secret Chat + strict Tab/shortcut focus lock
        input.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, ev -> {
            javafx.scene.input.KeyCode code = ev.getCode();
            if (code == javafx.scene.input.KeyCode.TAB) {
                ev.consume();
                return;
            }
            if (ev.isAltDown() || code.isFunctionKey()) {
                ev.consume();
                return;
            }
            if (ev.isShortcutDown()) {
                switch (code) {
                    case C -> {
                        input.copy();
                        ev.consume();
                    }
                    case X -> {
                        input.cut();
                        syncEmojiOverlay.run();
                        ev.consume();
                    }
                    case V -> {
                        input.paste();
                        syncEmojiOverlay.run();
                        ev.consume();
                    }
                    case A -> {
                        input.selectAll();
                        ev.consume();
                    }
                    case Z, Y, LEFT, RIGHT, HOME, END, BACK_SPACE, DELETE -> {
                        // Allow standard text editing & caret navigation inside the composer
                    }
                    default -> ev.consume();
                }
            }
        });

        // Prevent Tab / Shift+Tab anywhere inside the active conversation pane from stealing focus away from composer
        pane.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, ev -> {
            if (ev.getCode() == javafx.scene.input.KeyCode.TAB) {
                ev.consume();
                if (!composerLocked && !input.isFocused()) {
                    input.requestFocus();
                }
            }
        });

        Button emojiBtn = new Button();
        emojiBtn.setGraphic(Icons.svg(Icons.EMOJI, 20, Color.web("#8E92A4")));
        emojiBtn.getStyleClass().add("icon-btn");
        configureIconButton(emojiBtn);
        emojiBtn.setOnAction(e -> EmojiPicker.show(emojiBtn, darkMode, em -> {
            input.appendText(em);
            input.requestFocus();
            input.positionCaret(input.getText().length());
        }));

        HBox inputWrap = new HBox(6, inputStack, emojiBtn);
        inputWrap.getStyleClass().add("composer-input-wrap");
        inputWrap.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(inputWrap, Priority.ALWAYS);

        Button actionBtn = new Button();
        actionBtn.setGraphic(Icons.svg(Icons.MIC, 20, Color.web("#8E92A4")));
        actionBtn.getStyleClass().add("icon-btn");
        configureIconButton(actionBtn);
        actionBtn.setTooltip(new Tooltip("Record Voice Message"));

        HBox normalComposer = new HBox(10, attachBtn, inputWrap, actionBtn);
        normalComposer.getStyleClass().add("composer-bar");
        normalComposer.setAlignment(Pos.CENTER);
        normalComposer.setDisable(composerLocked);
        normalComposer.setOpacity(composerLocked ? 0.45 : 1.0);
        input.setDisable(composerLocked);
        attachBtn.setDisable(composerLocked);
        emojiBtn.setDisable(composerLocked);
        actionBtn.setDisable(composerLocked);

        // Live Voice Recording Bar: indicator/play-pause preview + timer + waveform + Stop + discard + global send icon
        Circle recDot = new Circle(5, Color.web("#FF453A"));
        Label recTimerLbl = new Label("0:00");
        recTimerLbl.setStyle("-fx-text-fill: #FF453A; -fx-font-weight: bold; -fx-font-size: 13px; -fx-min-width: 38px;");

        StackPane previewIconCircle = new StackPane(
            new Circle(15, Color.web(darkMode ? "#27E85A" : "#6415D5")),
            Icons.svg(Icons.PLAY, 13, darkMode ? Color.web("#121318") : Color.WHITE)
        );
        Button previewPlayBtn = new Button();
        previewPlayBtn.setGraphic(previewIconCircle);
        previewPlayBtn.setStyle("-fx-background-color: transparent; -fx-padding: 0; -fx-cursor: hand;");
        configureIconButton(previewPlayBtn);
        previewPlayBtn.setTooltip(new Tooltip("Play / Pause Voice Recording"));
        previewPlayBtn.setVisible(false);
        previewPlayBtn.setManaged(false);

        final int recBarCount = 26;
        Rectangle[] recBars = new Rectangle[recBarCount];
        HBox recWaveBox = new HBox(3);
        recWaveBox.setAlignment(Pos.CENTER_LEFT);
        recWaveBox.setPrefHeight(26);
        for (int i = 0; i < recBarCount; i++) {
            Rectangle bar = new Rectangle(3, 5, Color.web("#27E85A"));
            bar.setArcWidth(3);
            bar.setArcHeight(3);
            recBars[i] = bar;
            recWaveBox.getChildren().add(bar);
        }
        Region recSpacer = new Region();
        HBox.setHgrow(recSpacer, Priority.ALWAYS);

        Button stopRecBtn = new Button();
        stopRecBtn.setGraphic(Icons.recordingStopIcon(24));
        stopRecBtn.getStyleClass().add("icon-btn");
        configureIconButton(stopRecBtn);
        stopRecBtn.setTooltip(new Tooltip("Stop Recording"));

        Button deleteRecBtn = new Button();
        deleteRecBtn.setGraphic(Icons.svg(Icons.DELETE_TRASH, 18, Color.web("#FF453A")));
        deleteRecBtn.getStyleClass().add("icon-btn");
        configureIconButton(deleteRecBtn);
        deleteRecBtn.setTooltip(new Tooltip("Discard Voice Recording"));

        Button sendRecBtn = Icons.sendIconButton("Send Voice Message", null);

        HBox voiceBar = new HBox(10, recDot, previewPlayBtn, recTimerLbl, recWaveBox, recSpacer, stopRecBtn, deleteRecBtn, sendRecBtn);
        voiceBar.getStyleClass().add("composer-bar");
        voiceBar.setAlignment(Pos.CENTER_LEFT);

        StackPane composerSwitch = new StackPane(normalComposer);
        VBox bottomContainer = new VBox(replyPreviewBar, composerSwitch);

        final javafx.scene.media.MediaPlayer[] recPreviewPlayer = {null};
        final boolean[] recPreviewPlaying = {false};

        Runnable cleanupPreviewPlayer = () -> {
            if (recPreviewPlayer[0] != null) {
                try { recPreviewPlayer[0].stop(); recPreviewPlayer[0].dispose(); } catch (Exception ignored) {}
                recPreviewPlayer[0] = null;
            }
            recPreviewPlaying[0] = false;
            previewIconCircle.getChildren().set(1, Icons.svg(Icons.PLAY, 13, darkMode ? Color.web("#121318") : Color.WHITE));
        };

        previewPlayBtn.setOnAction(e -> {
            if (pendingVoiceFile == null || !pendingVoiceFile.exists()) return;
            if (recPreviewPlayer[0] == null) {
                try {
                    javafx.scene.media.Media media = new javafx.scene.media.Media(pendingVoiceFile.toURI().toString());
                    javafx.scene.media.MediaPlayer mp = new javafx.scene.media.MediaPlayer(media);
                    mp.currentTimeProperty().addListener((obs, o, n) -> {
                        Duration tot = mp.getTotalDuration();
                        if (tot != null && tot.toSeconds() > 0 && n != null) {
                            int filled = (int) Math.round((n.toSeconds() / tot.toSeconds()) * recBarCount);
                            Color onC = Color.web(darkMode ? "#27E85A" : "#6415D5");
                            Color offC = Color.web(darkMode ? "#52586A" : "#B4B8C4");
                            for (int i = 0; i < recBarCount; i++) recBars[i].setFill(i < filled ? onC : offC);
                            int cs = (int) Math.floor(n.toSeconds());
                            recTimerLbl.setText(String.format("%d:%02d", cs / 60, cs % 60));
                        }
                    });
                    mp.setOnEndOfMedia(() -> {
                        mp.stop();
                        mp.seek(Duration.ZERO);
                        recPreviewPlaying[0] = false;
                        previewIconCircle.getChildren().set(1, Icons.svg(Icons.PLAY, 13, darkMode ? Color.web("#121318") : Color.WHITE));
                        Color onC = Color.web("#27E85A");
                        for (Rectangle b : recBars) b.setFill(onC);
                    });
                    recPreviewPlayer[0] = mp;
                } catch (Exception ex) {
                    MediaHelper.playWav(pendingVoiceFile.getAbsolutePath());
                    return;
                }
            }
            if (recPreviewPlaying[0]) {
                recPreviewPlayer[0].pause();
                recPreviewPlaying[0] = false;
                previewIconCircle.getChildren().set(1, Icons.svg(Icons.PLAY, 13, darkMode ? Color.web("#121318") : Color.WHITE));
            } else {
                recPreviewPlayer[0].play();
                recPreviewPlaying[0] = true;
                previewIconCircle.getChildren().set(1, Icons.svg(Icons.PAUSE, 13, darkMode ? Color.web("#121318") : Color.WHITE));
            }
        });

        stopRecBtn.setOnAction(e -> {
            if (activeRecTimer != null) {
                activeRecTimer.stop();
                activeRecTimer = null;
            }
            if (isRecording && activeRecorder != null) {
                pendingVoiceFile = activeRecorder.stop();
                isRecording = false;
            }
            recDot.setFill(Color.web("#27E85A"));
            recTimerLbl.setStyle("-fx-text-fill: " + (darkMode ? "#27E85A;" : "#15803D;") + " -fx-font-weight: bold; -fx-font-size: 13px; -fx-min-width: 38px;");
            stopRecBtn.setVisible(false);
            stopRecBtn.setManaged(false);
            previewPlayBtn.setVisible(true);
            previewPlayBtn.setManaged(true);
            if (pendingVoiceFile != null && pendingVoiceFile.exists()) {
                double[] peaks = MediaHelper.extractWavPeaks(pendingVoiceFile.getAbsolutePath(), recBarCount);
                for (int i = 0; i < recBarCount; i++) {
                    recBars[i].setHeight(Math.max(4, Math.min(24, peaks[i] * 24.0)));
                }
            }
        });

        deleteRecBtn.setOnAction(e -> {
            cleanupPreviewPlayer.run();
            if (activeRecTimer != null) {
                activeRecTimer.stop();
                activeRecTimer = null;
            }
            if (isRecording && activeRecorder != null) {
                pendingVoiceFile = activeRecorder.stop();
                isRecording = false;
            }
            if (pendingVoiceFile != null && pendingVoiceFile.exists()) {
                pendingVoiceFile.delete();
            }
            pendingVoiceFile = null;
            stopRecBtn.setVisible(true);
            stopRecBtn.setManaged(true);
            previewPlayBtn.setVisible(false);
            previewPlayBtn.setManaged(false);
            composerSwitch.getChildren().setAll(normalComposer);
        });

        sendRecBtn.setOnAction(e -> {
            cleanupPreviewPlayer.run();
            if (activeRecTimer != null) {
                activeRecTimer.stop();
                activeRecTimer = null;
            }
            if (isRecording && activeRecorder != null) {
                pendingVoiceFile = activeRecorder.stop();
                isRecording = false;
            }
            File toSend = pendingVoiceFile;
            pendingVoiceFile = null;
            stopRecBtn.setVisible(true);
            stopRecBtn.setManaged(true);
            previewPlayBtn.setVisible(false);
            previewPlayBtn.setManaged(false);
            composerSwitch.getChildren().setAll(normalComposer);
            if (toSend != null && toSend.exists()) {
                sendMediaFile(toSend, "AUDIO", thread, messagesBox, msgScroll);
            }
        });

        PauseTransition typingStopTimer = new PauseTransition(Duration.seconds(1.8));
        typingStopTimer.setOnFinished(ev -> {
            if (socketClient != null && socketClient.isOpen() && !thread.contact.isGroup) {
                socketClient.sendTyping(currentUserEmail, thread.contact.id, false);
            }
        });

        input.textProperty().addListener((obs, o, n) -> {
            boolean hasText = n != null && !n.trim().isEmpty();
            actionBtn.setGraphic(hasText
                ? Icons.sendButtonIcon(20)
                : Icons.svg(Icons.MIC, 20, Color.web("#8E92A4")));
            actionBtn.setTooltip(new Tooltip(hasText ? "Send Message" : "Record Voice Message"));
            if (socketClient != null && socketClient.isOpen() && !thread.contact.isGroup) {
                if (hasText) {
                    socketClient.sendTyping(currentUserEmail, thread.contact.id, true);
                    typingStopTimer.playFromStart();
                } else {
                    typingStopTimer.stop();
                    socketClient.sendTyping(currentUserEmail, thread.contact.id, false);
                }
            }
        });

        java.util.function.BiConsumer<String, Models.Message> dispatchTextMessage = (bodyText, replyTarget) -> {
            long now = System.currentTimeMillis();
            Models.DeliveryStatus initSt = (!thread.contact.isGroup && thread.contact.online)
                ? Models.DeliveryStatus.DELIVERED : Models.DeliveryStatus.SENT;
            Models.Message outgoing = new Models.Message(bodyText, now, true, initSt);
            outgoing.isPrivate = thread.privateMode;
            if (replyTarget != null) {
                outgoing.replyToMsgId = replyTarget.msgId;
                outgoing.replyToSender = replyTarget.outgoing ? "You"
                    : (thread.contact.isGroup && replyTarget.senderName != null && !replyTarget.senderName.isBlank()
                        ? cleanSenderUsername(replyTarget.senderName)
                        : thread.contact.getDisplayName());
                String snippet = (replyTarget.text != null && !replyTarget.text.isEmpty())
                    ? replyTarget.text
                    : (replyTarget.attachmentName != null ? replyTarget.attachmentName : "Voice Message");
                outgoing.replyToPreview = snippet.length() > 80 ? snippet.substring(0, 77) + "..." : snippet;
            }
            if (thread.privateMode) {
                int effTtl = Math.max(thread.effectiveSecretTtlSec, secretChatTtlSec);
                outgoing.expiresAtEpochMs = now + (effTtl * 1000L);
                thread.secretMessages.add(outgoing);
            } else {
                thread.messages.add(outgoing);
            }
            if (thread.privateMode && thread.secretMessages.size() == 1) {
                messagesBox.getChildren().clear();
            }
            messagesBox.getChildren().add(createBubbleRow(outgoing, thread));
            refreshRecentChats();
            scrollToBottom(msgScroll);

            if (socketClient != null && socketClient.isOpen()) {
                String wireBody = Models.Message.encodeWireBody(outgoing);
                if (thread.contact.isGroup) {
                    String gid = thread.contact.id.substring("group:".length());
                    socketClient.sendGroupMessage(gid, currentUserEmail, currentUserName, now, outgoing.msgId, wireBody);
                } else {
                    socketClient.sendTyping(currentUserEmail, thread.contact.id, false);
                    socketClient.sendDirectMessage(currentUserEmail, thread.contact.id, now, outgoing.msgId, wireBody, thread.privateMode);
                }
            }
        };

        this.activeReplyHandler = targetMsg -> {
            editingMsg[0] = null;
            replyingTo[0] = targetMsg;
            String who = targetMsg.outgoing ? "Replying to yourself"
                : "Replying to " + (thread.contact.isGroup && targetMsg.senderName != null && !targetMsg.senderName.isBlank()
                    ? cleanSenderUsername(targetMsg.senderName)
                    : thread.contact.getDisplayName());
            String snippet = (targetMsg.text != null && !targetMsg.text.isEmpty())
                ? targetMsg.text
                : (targetMsg.attachmentName != null ? targetMsg.attachmentName : "Voice Message");
            replyWhoLbl.setText(who);
            if (EmojiUtil.containsEmoji(snippet)) {
                Color subColor = darkMode ? Color.web("#9CA3AF") : Color.web("#52525B");
                javafx.scene.text.TextFlow rf = EmojiUtil.buildMessageFlow(snippet, 13, subColor, 440);
                rf.setMaxWidth(440);
                rf.setMaxHeight(24);
                rf.setClip(new Rectangle(440, 24));
                replySnippetSlot.getChildren().setAll(rf);
            } else {
                Label replySnippetLbl = new Label(snippet);
                replySnippetLbl.getStyleClass().add("row-subtitle");
                replySnippetLbl.setMaxWidth(460);
                replySnippetSlot.getChildren().setAll(replySnippetLbl);
            }
            replyPreviewBar.setVisible(true);
            replyPreviewBar.setManaged(true);
            input.requestFocus();
        };

        this.activeEditHandler = targetMsg -> {
            if (composerLocked || targetMsg == null || !targetMsg.outgoing || (targetMsg.mediaType != null && !targetMsg.mediaType.isBlank())) return;
            replyingTo[0] = null;
            editingMsg[0] = targetMsg;
            String orig = targetMsg.text == null ? "" : targetMsg.text;
            replyWhoLbl.setText("Editing message");
            Label editSnippetLbl = new Label(orig);
            editSnippetLbl.getStyleClass().add("row-subtitle");
            editSnippetLbl.setMaxWidth(460);
            replySnippetSlot.getChildren().setAll(editSnippetLbl);
            replyPreviewBar.setVisible(true);
            replyPreviewBar.setManaged(true);
            input.setText(orig);
            input.requestFocus();
            input.positionCaret(orig.length());
        };

        this.activeEmojiReplyHandler = (targetMsg, em) -> {
            if (composerLocked || em == null || em.isBlank()) return;
            dispatchTextMessage.accept(em, targetMsg);
        };

        if (thread.privateMode && visibleMessages.isEmpty()) {
            Label isoHint = new Label("Secret Chat — Messages here are completely isolated from normal chat history.");
            isoHint.getStyleClass().add("row-subtitle");
            isoHint.setWrapText(true);
            isoHint.setPadding(new Insets(24));
            messagesBox.getChildren().add(isoHint);
        } else {
            for (Models.Message msg : visibleMessages) {
                messagesBox.getChildren().add(createBubbleRow(msg, thread));
            }
        }

        Runnable sendAction = () -> {
            if (composerLocked) return;
            String text = input.getText() == null ? "" : input.getText().trim();
            if (!text.isEmpty()) {
                typingStopTimer.stop();
                if (editingMsg[0] != null) {
                    Models.Message target = editingMsg[0];
                    editingMsg[0] = null;
                    replyPreviewBar.setVisible(false);
                    replyPreviewBar.setManaged(false);
                    input.clear();
                    if (!text.equals(target.text)) {
                        target.text = text;
                        target.edited = true;
                        String wireBody = Models.Message.encodeWireBody(target);
                        boolean updatedPin = false;
                        if (target.msgId != null && target.msgId.equals(thread.pinnedMsgId)) {
                            thread.pinnedPreview = text;
                            updatedPin = true;
                        } else if (target.msgId != null && target.msgId.equals(thread.secretPinnedMsgId)) {
                            thread.secretPinnedPreview = text;
                            updatedPin = true;
                        }
                        if (updatedPin) {
                            rightPane.getChildren().setAll(buildConversationPane(thread));
                        } else {
                            replaceBubbleInPlace(target, thread);
                        }
                        refreshRecentChats();
                        String msgId = target.msgId;
                        String peerId = thread.contact.id;
                        boolean isPriv = target.isPrivate;
                        new Thread(() -> CloudSession.editMessage(msgId, peerId, wireBody, isPriv), "waylink-edit-msg").start();
                    }
                    return;
                }
                Models.Message replyTarget = replyingTo[0];
                replyingTo[0] = null;
                replyPreviewBar.setVisible(false);
                replyPreviewBar.setManaged(false);
                input.clear();
                dispatchTextMessage.accept(text, replyTarget);
                return;
            }

            // Mic pressed: start live recording with amplitude waveform, timer, and Stop button
            try {
                cleanupPreviewPlayer.run();
                activeRecorder = new MediaHelper.VoiceRecorder();
                activeRecorder.start();
                isRecording = true;
                pendingVoiceFile = null;
                recDot.setFill(Color.web("#FF453A"));
                recTimerLbl.setStyle("-fx-text-fill: #FF453A; -fx-font-weight: bold; -fx-font-size: 13px; -fx-min-width: 38px;");
                stopRecBtn.setVisible(true);
                stopRecBtn.setManaged(true);
                previewPlayBtn.setVisible(false);
                previewPlayBtn.setManaged(false);
                long recStart = System.currentTimeMillis();
                recTimerLbl.setText("0:00");
                for (Rectangle bar : recBars) {
                    bar.setHeight(5);
                    bar.setFill(Color.web("#27E85A"));
                }

                if (activeRecTimer != null) activeRecTimer.stop();
                activeRecTimer = new javafx.animation.Timeline(new javafx.animation.KeyFrame(Duration.millis(70), ev -> {
                    long sec = Math.max(0, (System.currentTimeMillis() - recStart) / 1000);
                    recTimerLbl.setText(String.format("%d:%02d", sec / 60, sec % 60));
                    double lvl = activeRecorder != null ? activeRecorder.getCurrentLevel() : 0.1;
                    for (int i = 0; i < recBars.length - 1; i++) {
                        recBars[i].setHeight(recBars[i + 1].getHeight());
                    }
                    recBars[recBars.length - 1].setHeight(Math.max(4, Math.min(24, lvl * 24.0)));
                }));
                activeRecTimer.setCycleCount(javafx.animation.Animation.INDEFINITE);
                activeRecTimer.play();
                composerSwitch.getChildren().setAll(voiceBar);
            } catch (Exception ex) {
                showAlert(Alert.AlertType.WARNING, null, null, ex.getMessage());
            }
        };

        actionBtn.setOnAction(e -> sendAction.run());
        input.setOnAction(e -> sendAction.run());

        attachBtn.setOnAction(e -> {
            FileChooser chooser = new FileChooser();
            chooser.setTitle("Send Media or Document");
            chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("All Supported Media & Docs", "*.*"),
                new FileChooser.ExtensionFilter("Images", "*.png", "*.jpg", "*.jpeg", "*.webp", "*.gif"),
                new FileChooser.ExtensionFilter("Videos", "*.mp4", "*.mov", "*.mkv", "*.avi", "*.webm"),
                new FileChooser.ExtensionFilter("Audio / Music", "*.mp3", "*.wav", "*.ogg", "*.m4a"),
                new FileChooser.ExtensionFilter("Documents", "*.pdf", "*.docx", "*.doc", "*.xlsx", "*.xls", "*.pptx", "*.ppt", "*.txt", "*.zip")
            );
            File file = chooser.showOpenDialog(getScene() != null ? getScene().getWindow() : null);
            if (file != null) {
                if (WaylinkSocketClient.isDangerousFileName(file.getName())) {
                    showAlert(Alert.AlertType.WARNING, null, "Blocked Attachment Type",
                        "Executable and script files cannot be sent for security reasons.");
                    return;
                }
                sendMediaFile(file, null, thread, messagesBox, msgScroll);
            }
        });

        pane.setTop(topStack);
        pane.setCenter(chatCenterStack);
        pane.setBottom(bottomContainer);
        Platform.runLater(() -> {
            scrollToBottom(msgScroll);
            if (!composerLocked) input.requestFocus();
        });
        return pane;
    }

    private void sendMediaFile(File file, String forcedType, Models.ChatThread thread, VBox messagesBox, ScrollPane msgScroll) {
        if (thread == null || thread.contact.blocked || thread.contact.blockedByPeer) return;
        // Strict client-side 100 MB single-file limit check BEFORE reading bytes into memory
        if (file.length() > WaylinkSocketClient.MAX_FILE_SIZE_BYTES) {
            showAlert(Alert.AlertType.ERROR, "File Too Large", "100 MB File Size Limit Exceeded",
                "The selected file exceeds the maximum allowed size of 100 MB and cannot be sent.");
            return;
        }
        try {
            String name = file.getName();
            String subCat = MediaStorageManager.resolveSubfolder(name, forcedType);
            String mediaType = forcedType != null ? forcedType
                : switch (subCat) {
                    case MediaStorageManager.SUB_PHOTOS -> "IMAGE";
                    case MediaStorageManager.SUB_VIDEO -> "VIDEO";
                    case MediaStorageManager.SUB_AUDIO -> "AUDIO";
                    case MediaStorageManager.SUB_DOCUMENTS -> "DOC";
                    default -> "FILE";
                };

            byte[] bytes = "IMAGE".equals(mediaType) ? MediaHelper.compressImageIfNeeded(file) : Files.readAllBytes(file.toPath());
            if (bytes == null || bytes.length == 0) return;
            if (bytes.length > WaylinkSocketClient.MAX_FILE_SIZE_BYTES) {
                showAlert(Alert.AlertType.ERROR, "File Too Large", "100 MB File Size Limit Exceeded",
                    "The selected file exceeds the maximum allowed size of 100 MB and cannot be sent.");
                return;
            }
            String size = bytes.length >= 1024 * 1024
                ? String.format(Locale.US, "%.1f MB", bytes.length / (1024.0 * 1024.0))
                : Math.max(1, bytes.length / 1024) + " KB";

            // Route sent media into categorized user media storage folder (avoid duplicating freshly recorded voice WAVs)
            String localPathStr;
            Path activeRoot = MediaStorageManager.isStorageHealthy() ? MediaStorageManager.getActiveMediaRoot() : null;
            Path fileAbs = file.toPath().toAbsolutePath().normalize();
            if ("AUDIO".equals(mediaType) && activeRoot != null && fileAbs.startsWith(activeRoot)) {
                localPathStr = fileAbs.toString();
            } else {
                String saved = MediaStorageManager.saveMediaBytes(name, bytes, mediaType, false);
                localPathStr = (saved != null && !saved.isBlank()) ? saved : fileAbs.toString();
            }

            long now = System.currentTimeMillis();
            Models.DeliveryStatus st = (!thread.contact.isGroup && thread.contact.online)
                ? Models.DeliveryStatus.DELIVERED : Models.DeliveryStatus.SENT;
            Models.Message att = Models.Message.media(null, mediaType, name, size, localPathStr, now, true, st, Color.web("#6415D5"));
            att.isPrivate = thread.privateMode;
            if (thread.privateMode) {
                int effTtl = Math.max(thread.effectiveSecretTtlSec, secretChatTtlSec);
                att.expiresAtEpochMs = now + (effTtl * 1000L);
                thread.secretMessages.add(att);
                if (thread.secretMessages.size() == 1) messagesBox.getChildren().clear();
            } else {
                thread.messages.add(att);
            }
            messagesBox.getChildren().add(createBubbleRow(att, thread));
            refreshRecentChats();
            scrollToBottom(msgScroll);

            if (socketClient != null && socketClient.isOpen()) {
                final String targetId = thread.contact.id;
                final boolean isGroup = thread.contact.isGroup;
                final boolean isPrivate = thread.privateMode;
                final String msgId = att.msgId;
                Thread e2eeSendWorker = new Thread(() -> {
                    try {
                        byte[] encryptedPayload;
                        if (isGroup) {
                            Map<String, String> memberKeys = CloudSession.getGroupE2eePublicKeys(targetId);
                            if (memberKeys.isEmpty()) {
                                throw new IllegalStateException("Group members have not registered E2EE keys yet. Ask them to sign in once to enable encrypted media sharing.");
                            }
                            encryptedPayload = E2eeCrypto.encryptGroup(bytes, memberKeys, currentUserEmail, targetId, name);
                        } else {
                            String peerPub = CloudSession.getPeerE2eePublicKey(targetId, false);
                            if (peerPub == null || peerPub.isBlank()) {
                                peerPub = CloudSession.getPeerE2eePublicKey(targetId, true);
                            }
                            if (peerPub == null || peerPub.isBlank()) {
                                throw new IllegalStateException("Recipient has not published an E2EE public key yet. Ask them to sign in to Waylink once before sending encrypted files.");
                            }
                            encryptedPayload = E2eeCrypto.encryptDirect(bytes, peerPub, currentUserEmail, targetId, name);
                        }
                        socketClient.sendEncryptedMediaChunked(
                            currentUserEmail, targetId, now, msgId, mediaType, name, bytes.length, encryptedPayload, isPrivate
                        );
                    } catch (Exception ex) {
                        Platform.runLater(() -> handleMediaError(msgId, ex.getMessage()));
                    }
                }, "waylink-e2ee-send");
                e2eeSendWorker.setDaemon(true);
                e2eeSendWorker.start();
            }
        } catch (Exception ex) {
            showAlert(Alert.AlertType.ERROR, null, null, "Could not send file: " + ex.getMessage());
        }
    }

    private void promptAddGroupMember(Models.ChatThread groupThread) {
        List<Models.Contact> candidates = contacts.stream()
            .filter(c -> !c.isGroup && !c.blocked && !groupThread.contact.groupMembers.contains(c.id))
            .toList();
        if (candidates.isEmpty()) {
            showAlert(Alert.AlertType.INFORMATION, null, null, "All your contacts are already in this group.");
            return;
        }
        Stage dlg = new Stage();
        dlg.initModality(javafx.stage.Modality.APPLICATION_MODAL);
        if (getScene() != null && getScene().getWindow() != null) dlg.initOwner(getScene().getWindow());
        dlg.setTitle("Add Member");
        Icons.applyStageIcon(dlg);

        Label hdr = new Label("Add a contact to " + groupThread.contact.getDisplayName());
        hdr.getStyleClass().add("row-title");

        ListView<Models.Contact> listView = createContactListView(candidates);

        Button confirmSendBtn = Icons.sendIconButton("Add Selected Contact", () -> {
            Models.Contact chosen = listView.getSelectionModel().getSelectedItem();
            if (chosen == null) return;
            String gid = groupThread.contact.id.substring("group:".length());
            CloudSession.addGroupMember(gid, chosen.id);
            groupThread.contact.groupMembers.add(chosen.id);
            groupThread.contact.status = groupThread.contact.groupMembers.size() + " members";
            if (socketClient != null && socketClient.isOpen()) {
                long now = System.currentTimeMillis();
                String notice = "You have been added to " + groupThread.contact.getDisplayName();
                Models.Message sysMsg = new Models.Message(notice, now, true, Models.DeliveryStatus.DELIVERED);
                groupThread.messages.add(sysMsg);
                socketClient.sendGroupMessage(gid, currentUserEmail, currentUserName, now, sysMsg.msgId, notice);
            }
            rightPane.getChildren().setAll(buildConversationPane(groupThread));
            dlg.close();
        });
        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().add("secondary-btn");
        cancelBtn.setOnAction(e -> dlg.close());

        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        HBox footer = new HBox(10, cancelBtn, sp, confirmSendBtn);
        footer.setAlignment(Pos.CENTER_LEFT);

        VBox content = new VBox(12, hdr, listView, footer);
        content.getStyleClass().add("grouped-bg");
        content.setPadding(new Insets(16));

        Scene scene = new Scene(content, 380, 340);
        ThemeHelper.styleScene(scene, darkMode);
        dlg.setScene(scene);
        dlg.showAndWait();
    }

    private void confirmLeaveGroup(Models.ChatThread groupThread) {
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
            "Leave group \"" + groupThread.contact.getFullName() + "\"?", ButtonType.YES, ButtonType.NO);
        confirm.setHeaderText("Leave Group");
        ThemeHelper.styleDialog(confirm, darkMode);
        confirm.showAndWait().ifPresent(bt -> {
            if (bt == ButtonType.YES) {
                String gid = groupThread.contact.id.substring("group:".length());
                CloudSession.leaveGroup(currentUserEmail, gid);
                threads.remove(groupThread);
                contacts.remove(groupThread.contact);
                onContactsChanged.run();
                if (!threads.isEmpty()) selectThread(threads.get(0));
                else showNewChatScreen();
            }
        });
    }

    private void updateStatusLabel(Label lbl, Models.Contact c) {
        if (c.isGroup) {
            lbl.setText(c.groupMembers.size() + " members");
            lbl.setStyle("-fx-font-size: 12px; -fx-text-fill: " + (darkMode ? "#9CA3AF;" : "#52525B;"));
        } else if (c.typing) {
            lbl.setText("typing...");
            lbl.setStyle("-fx-font-size: 12px; -fx-text-fill: " + (darkMode ? "#27E85A;" : "#15803D;") + " -fx-font-style: italic;");
        } else if (c.online) {
            lbl.setText("online");
            lbl.setStyle("-fx-font-size: 12px; -fx-text-fill: " + (darkMode ? "#27E85A;" : "#15803D;"));
        } else {
            lbl.setText(c.status);
            lbl.setStyle("-fx-font-size: 12px; -fx-text-fill: " + (darkMode ? "#9CA3AF;" : "#52525B;"));
        }
    }

    private HBox createBubbleRow(Models.Message msg, Models.ChatThread thread) {
        VBox bubble = new VBox(4);
        bubble.getStyleClass().add(msg.outgoing ? "bubble-out" : "bubble-in");
        bubble.setMaxWidth(360);

        if (thread.contact.isGroup && !msg.outgoing && msg.senderName != null && !msg.senderName.isBlank()) {
            Label sLbl = new Label(cleanSenderUsername(msg.senderName));
            sLbl.setStyle("-fx-font-size: 11px; -fx-font-weight: bold; -fx-text-fill: " + (darkMode ? "#27E85A;" : "#15803D;"));
            bubble.getChildren().add(sLbl);
        }

        if (msg.replyToPreview != null && !msg.replyToPreview.isBlank()) {
            Label rWho = new Label(msg.replyToSender != null && !msg.replyToSender.isBlank() ? msg.replyToSender : "Reply");
            rWho.setStyle("-fx-font-size: 11px; -fx-font-weight: bold; -fx-text-fill: " + (darkMode ? "#27E85A;" : "#6415D5;"));
            Node rContent;
            if (EmojiUtil.containsEmoji(msg.replyToPreview)) {
                Color subColor = darkMode ? Color.web("#9CA3AF") : Color.web("#52525B");
                javafx.scene.text.TextFlow rf = EmojiUtil.buildMessageFlow(msg.replyToPreview, 13, subColor, 300);
                rf.setMaxWidth(310);
                rContent = rf;
            } else {
                Label rTxt = new Label(msg.replyToPreview);
                rTxt.getStyleClass().add("row-subtitle");
                rTxt.setWrapText(true);
                rTxt.setMaxWidth(310);
                rContent = rTxt;
            }
            VBox quoteBox = new VBox(2, rWho, rContent);
            quoteBox.getStyleClass().add("reply-quote");
            quoteBox.setStyle("-fx-cursor: hand;");
            quoteBox.setOnMouseClicked(e -> scrollToMessage(msg.replyToMsgId));
            bubble.getChildren().add(quoteBox);
        }

        if (msg.attachmentName != null) {
            if ("IMAGE".equals(msg.mediaType) && msg.attachmentPath != null && new File(msg.attachmentPath).exists()) {
                Image img = new Image(new File(msg.attachmentPath).toURI().toString(), 240, 200, true, true);
                ImageView iv = new ImageView(img);
                Rectangle clip = new Rectangle(Math.max(120, img.getWidth()), Math.max(90, img.getHeight()));
                clip.setArcWidth(12);
                clip.setArcHeight(12);
                iv.setClip(clip);
                iv.setStyle("-fx-cursor: hand;");
                iv.setOnMouseClicked(e -> openImagePreview(msg.attachmentPath, msg.attachmentName));
                Label cap = new Label(msg.attachmentName + " (" + msg.attachmentSize + ")");
                cap.getStyleClass().add("row-time");
                bubble.getChildren().addAll(iv, cap);
            } else if ("AUDIO".equals(msg.mediaType)) {
                bubble.getChildren().add(buildVoiceBubblePlayer(msg));
            } else {
                StackPane iconBox;
                if ("VIDEO".equals(msg.mediaType)) {
                    iconBox = new StackPane(new Circle(22, Color.web("#6415D5")), Icons.svg(Icons.PLAY, 20, Color.WHITE));
                } else {
                    Rectangle thumb = new Rectangle(44, 44, Color.web("#6415D5"));
                    thumb.setArcWidth(10);
                    thumb.setArcHeight(10);
                    iconBox = new StackPane(thumb, Icons.svg(Icons.DOC, 20, Color.WHITE));
                }
                Label fName = new Label(msg.attachmentName);
                fName.setStyle("-fx-font-size: 13px; -fx-font-weight: bold; -fx-text-fill: " + (darkMode ? "#27E85A;" : "#15803D;"));
                Label fSize = new Label((msg.mediaType != null ? msg.mediaType : "FILE") + " — " + msg.attachmentSize);
                fSize.getStyleClass().add("row-time");
                VBox fMeta = new VBox(3, fName, fSize);
                fMeta.setAlignment(Pos.CENTER_LEFT);
                HBox attRow = new HBox(10, iconBox, fMeta);
                attRow.setAlignment(Pos.CENTER_LEFT);
                attRow.setStyle("-fx-cursor: hand;");
                attRow.setOnMouseClicked(e -> openExternalFile(msg.attachmentPath));
                bubble.getChildren().add(attRow);
            }
        }

        if (msg.text != null && !msg.text.isEmpty()) {
            boolean hasEmoji = EmojiUtil.containsEmoji(msg.text);

            TextArea body = new TextArea(msg.text);
            body.getStyleClass().add("bubble-selectable");
            body.setEditable(false);
            body.setWrapText(true);

            javafx.scene.text.Text measurer = new javafx.scene.text.Text(msg.text);
            measurer.setFont(javafx.scene.text.Font.font("Segoe UI", 14));
            double textW = Math.min(330, Math.max(40, measurer.getLayoutBounds().getWidth() + (hasEmoji ? 24 : 14)));
            measurer.setWrappingWidth(textW - 8);
            double textH = Math.max(24, measurer.getLayoutBounds().getHeight() + (hasEmoji ? 10 : 6));
            body.setPrefWidth(textW);
            body.setMinWidth(textW);
            body.setMaxWidth(336);
            body.setPrefHeight(textH);
            body.setMinHeight(textH);
            body.setMaxHeight(textH + 6);

            if (hasEmoji) {
                body.setStyle("-fx-text-fill: transparent; -fx-highlight-text-fill: transparent; -fx-highlight-fill: rgba(100, 21, 213, 0.35);");
            }

            body.focusedProperty().addListener((obs, wasFocused, isNowFocused) -> {
                if (!isNowFocused) body.deselect();
            });
            body.setOnMouseReleased(e -> {
                String sel = body.getSelectedText();
                if (sel == null || sel.isEmpty()) {
                    body.deselect();
                } else {
                    ClipboardContent cc = new ClipboardContent();
                    cc.putString(sel);
                    Clipboard.getSystemClipboard().setContent(cc);
                    Platform.runLater(body::deselect);
                }
            });
            body.setOnKeyPressed(e -> {
                if (e.isControlDown() && e.getCode() == javafx.scene.input.KeyCode.C) {
                    String sel = body.getSelectedText();
                    if (sel != null && !sel.isEmpty()) {
                        ClipboardContent cc = new ClipboardContent();
                        cc.putString(sel);
                        Clipboard.getSystemClipboard().setContent(cc);
                    }
                    Platform.runLater(body::deselect);
                }
            });

            ContextMenu textCtx = new ContextMenu();
            MenuItem tReply = new MenuItem("Reply");
            tReply.setOnAction(e -> {
                if (activeReplyHandler != null) activeReplyHandler.accept(msg);
            });
            MenuItem tCopy = new MenuItem("Copy");
            tCopy.setOnAction(e -> {
                String sel = body.getSelectedText();
                ClipboardContent cc = new ClipboardContent();
                cc.putString((sel != null && !sel.isEmpty()) ? sel : msg.text);
                Clipboard.getSystemClipboard().setContent(cc);
                body.deselect();
            });
            MenuItem tAll = new MenuItem("Select All");
            tAll.setOnAction(e -> body.selectAll());
            MenuItem tFwd = new MenuItem("Forward Message");
            tFwd.setOnAction(e -> promptForwardMessage(msg));
            MenuItem tPin = new MenuItem("Pin Message");
            tPin.setOnAction(e -> {
                if (thread.privateMode) {
                    thread.secretPinnedMsgId = msg.msgId;
                    thread.secretPinnedPreview = msg.text;
                } else {
                    thread.pinnedMsgId = msg.msgId;
                    thread.pinnedPreview = msg.text;
                    if (socketClient != null) socketClient.sendPin(currentUserEmail, thread.contact.id, msg.text);
                }
                rightPane.getChildren().setAll(buildConversationPane(thread));
            });
            textCtx.getItems().addAll(tReply, tCopy, tAll, new SeparatorMenuItem(), tFwd, tPin);
            if (msg.outgoing) {
                MenuItem tEdit = new MenuItem("Edit Message");
                tEdit.setOnAction(e -> {
                    if (activeEditHandler != null) activeEditHandler.accept(msg);
                });
                textCtx.getItems().add(tEdit);
            }
            MenuItem tDel = new MenuItem("Delete Message");
            tDel.setOnAction(e -> confirmDeleteMessage(msg, thread));
            textCtx.getItems().add(tDel);
            body.setContextMenu(textCtx);

            if (hasEmoji) {
                Color txtColor = darkMode ? Color.web("#F5F5F7") : Color.web("#111111");
                javafx.scene.text.TextFlow flow = EmojiUtil.buildMessageFlow(msg.text, 14, txtColor, textW - 4);
                flow.setMouseTransparent(true);
                StackPane textStack = new StackPane(flow, body);
                textStack.setAlignment(Pos.TOP_LEFT);
                bubble.getChildren().add(textStack);
            } else {
                bubble.getChildren().add(body);
            }
        }

        Label timeLbl = new Label();
        applyTimeLabelFormat(timeLbl, msg);
        if (msg.msgId != null) {
            timeLabelByMsgId.put(msg.msgId, timeLbl);
        }
        HBox timeRow = new HBox(timeLbl);
        timeRow.setAlignment(Pos.CENTER_RIGHT);
        bubble.getChildren().add(timeRow);

        // Right-click ContextMenu: Reply, Copy, Forward, Pin
        ContextMenu ctx = new ContextMenu();
        MenuItem replyItem = new MenuItem("Reply");
        replyItem.setOnAction(e -> {
            if (activeReplyHandler != null) activeReplyHandler.accept(msg);
        });
        MenuItem copyItem = new MenuItem("Copy Message");
        copyItem.setOnAction(e -> {
            ClipboardContent cc = new ClipboardContent();
            cc.putString(msg.text != null && !msg.text.isEmpty() ? msg.text : msg.attachmentName);
            Clipboard.getSystemClipboard().setContent(cc);
        });
        MenuItem forwardItem = new MenuItem("Forward Message");
        forwardItem.setOnAction(e -> promptForwardMessage(msg));
        MenuItem pinItem = new MenuItem("Pin Message");
        pinItem.setOnAction(e -> {
            String preview = (msg.text != null && !msg.text.isEmpty()) ? msg.text : msg.attachmentName;
            if (thread.privateMode) {
                thread.secretPinnedMsgId = msg.msgId;
                thread.secretPinnedPreview = preview;
            } else {
                thread.pinnedMsgId = msg.msgId;
                thread.pinnedPreview = preview;
                if (socketClient != null) socketClient.sendPin(currentUserEmail, thread.contact.id, preview);
            }
            rightPane.getChildren().setAll(buildConversationPane(thread));
        });
        ctx.getItems().addAll(replyItem, copyItem, forwardItem, pinItem);
        if (msg.outgoing && (msg.mediaType == null || msg.mediaType.isBlank())) {
            MenuItem editItem = new MenuItem("Edit Message");
            editItem.setOnAction(e -> {
                if (activeEditHandler != null) activeEditHandler.accept(msg);
            });
            ctx.getItems().add(editItem);
        }
        MenuItem deleteItem = new MenuItem("Delete Message");
        deleteItem.setOnAction(e -> confirmDeleteMessage(msg, thread));
        ctx.getItems().add(new SeparatorMenuItem());
        ctx.getItems().add(deleteItem);
        bubble.setOnContextMenuRequested(e -> ctx.show(bubble, e.getScreenX(), e.getScreenY()));

        // Hover quick actions: Reply icon + Emoji quick-reply icon
        Button inlineReplyBtn = new Button();
        inlineReplyBtn.setGraphic(Icons.replyIcon(darkMode, 15));
        inlineReplyBtn.getStyleClass().add("hover-action-btn");
        configureIconButton(inlineReplyBtn);
        inlineReplyBtn.setTooltip(new Tooltip("Reply"));
        inlineReplyBtn.setOnAction(e -> {
            if (activeReplyHandler != null) activeReplyHandler.accept(msg);
        });

        Button emojiReplyBtn = new Button();
        emojiReplyBtn.setGraphic(Icons.svg(Icons.EMOJI, 15, Color.web(darkMode ? "#E5E7EB" : "#374151")));
        emojiReplyBtn.getStyleClass().add("hover-action-btn");
        configureIconButton(emojiReplyBtn);
        emojiReplyBtn.setTooltip(new Tooltip("Emoji Reply"));
        emojiReplyBtn.setOnAction(e -> EmojiPicker.show(emojiReplyBtn, darkMode, em -> {
            if (activeEmojiReplyHandler != null) activeEmojiReplyHandler.accept(msg, em);
        }));

        HBox hoverActions = new HBox(4, inlineReplyBtn, emojiReplyBtn);
        hoverActions.setAlignment(Pos.CENTER);
        hoverActions.setOpacity(0.0);
        hoverActions.setMouseTransparent(true);

        HBox row = msg.outgoing ? new HBox(6, hoverActions, bubble) : new HBox(6, bubble, hoverActions);
        row.setAlignment(msg.outgoing ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        row.setOnMouseEntered(e -> {
            hoverActions.setOpacity(1.0);
            hoverActions.setMouseTransparent(false);
        });
        row.setOnMouseExited(e -> {
            hoverActions.setOpacity(0.0);
            hoverActions.setMouseTransparent(true);
        });
        if (msg.msgId != null) {
            bubbleNodeByMsgId.put(msg.msgId, row);
        }
        return row;
    }

    private HBox buildVoiceBubblePlayer(Models.Message msg) {
        final int barCount = 26;
        double[] peaks = MediaHelper.extractWavPeaks(msg.attachmentPath, barCount);
        Rectangle[] waveBars = new Rectangle[barCount];
        HBox waveBox = new HBox(2.5);
        waveBox.setAlignment(Pos.CENTER_LEFT);
        waveBox.setPrefHeight(28);
        waveBox.setStyle("-fx-cursor: hand;");

        Color activeBarColor = Color.web(darkMode ? "#27E85A" : "#6415D5");
        Color idleBarColor = Color.web(darkMode ? "#52586A" : "#B4B8C4");
        for (int i = 0; i < barCount; i++) {
            double h = Math.max(4, Math.min(24, peaks[i] * 24.0));
            Rectangle r = new Rectangle(3, h, idleBarColor);
            r.setArcWidth(3);
            r.setArcHeight(3);
            waveBars[i] = r;
            waveBox.getChildren().add(r);
        }

        Button playPauseBtn = new Button();
        StackPane playCircle = new StackPane(
            new Circle(16, Color.web(darkMode ? "#27E85A" : "#6415D5")),
            Icons.svg(Icons.PLAY, 14, darkMode ? Color.web("#121318") : Color.WHITE)
        );
        playPauseBtn.setGraphic(playCircle);
        playPauseBtn.setStyle("-fx-background-color: transparent; -fx-padding: 0; -fx-cursor: hand;");
        configureIconButton(playPauseBtn);

        double initialDurSec = MediaHelper.getWavDurationSeconds(msg.attachmentPath);
        String[] totalDurText = { MediaHelper.formatDuration(initialDurSec) };
        Label timeLbl = new Label(totalDurText[0]);
        timeLbl.getStyleClass().add("row-time");

        double[] speeds = {1.0, 1.5, 2.0};
        int[] speedIdx = {0};
        Button speedBtn = new Button("1x");
        speedBtn.getStyleClass().add("voice-speed-btn");
        configureIconButton(speedBtn);
        speedBtn.setTooltip(new Tooltip("Playback Speed"));

        final javafx.scene.media.MediaPlayer[] localPlayer = {null};
        final boolean[] playing = {false};

        Runnable setIconPlay = () -> playCircle.getChildren().set(1,
            Icons.svg(Icons.PLAY, 14, darkMode ? Color.web("#121318") : Color.WHITE));
        Runnable setIconPause = () -> playCircle.getChildren().set(1,
            Icons.svg(Icons.PAUSE, 14, darkMode ? Color.web("#121318") : Color.WHITE));

        Runnable updateWaveFraction = () -> {
            if (localPlayer[0] == null || localPlayer[0].getTotalDuration() == null) return;
            double total = localPlayer[0].getTotalDuration().toSeconds();
            double cur = localPlayer[0].getCurrentTime() == null ? 0 : localPlayer[0].getCurrentTime().toSeconds();
            if (total > 0) {
                int filled = (int) Math.round((cur / total) * barCount);
                for (int i = 0; i < barCount; i++) {
                    waveBars[i].setFill(i < filled ? activeBarColor : idleBarColor);
                }
                int cs = (int) Math.floor(cur);
                timeLbl.setText(String.format("%d:%02d", cs / 60, cs % 60));
            }
        };

        Runnable ensurePlayer = () -> {
            if (localPlayer[0] != null || msg.attachmentPath == null) return;
            File f = new File(msg.attachmentPath);
            if (!f.exists()) return;
            try {
                javafx.scene.media.Media media = new javafx.scene.media.Media(f.toURI().toString());
                javafx.scene.media.MediaPlayer mp = new javafx.scene.media.MediaPlayer(media);
                mp.setRate(speeds[speedIdx[0]]);
                mp.currentTimeProperty().addListener((obs, o, n) -> updateWaveFraction.run());
                mp.setOnReady(() -> {
                    Duration tot = mp.getTotalDuration();
                    if (tot != null && !tot.isUnknown() && tot.toSeconds() > 0) {
                        totalDurText[0] = MediaHelper.formatDuration(tot.toSeconds());
                        if (!playing[0]) timeLbl.setText(totalDurText[0]);
                    }
                });
                mp.setOnEndOfMedia(() -> {
                    mp.stop();
                    mp.seek(Duration.ZERO);
                    playing[0] = false;
                    setIconPlay.run();
                    for (Rectangle r : waveBars) r.setFill(idleBarColor);
                    Duration tot = mp.getTotalDuration();
                    if (tot != null && !tot.isUnknown() && tot.toSeconds() > 0) {
                        totalDurText[0] = MediaHelper.formatDuration(tot.toSeconds());
                    }
                    timeLbl.setText(totalDurText[0]);
                });
                localPlayer[0] = mp;
            } catch (Exception ex) {
                MediaHelper.playWav(msg.attachmentPath);
            }
        };

        playPauseBtn.setOnAction(e -> {
            ensurePlayer.run();
            if (localPlayer[0] == null) return;
            if (playing[0]) {
                localPlayer[0].pause();
                playing[0] = false;
                setIconPlay.run();
            } else {
                if (activeVoicePlayer != null && activeVoicePlayer != localPlayer[0]) {
                    try { activeVoicePlayer.pause(); } catch (Exception ignored) {}
                    if (activeVoiceResetUi != null) activeVoiceResetUi.run();
                }
                activeVoicePlayer = localPlayer[0];
                activeVoiceResetUi = () -> {
                    playing[0] = false;
                    setIconPlay.run();
                };
                localPlayer[0].setRate(speeds[speedIdx[0]]);
                localPlayer[0].play();
                playing[0] = true;
                setIconPause.run();
            }
        });

        speedBtn.setOnAction(e -> {
            speedIdx[0] = (speedIdx[0] + 1) % speeds.length;
            double sp = speeds[speedIdx[0]];
            speedBtn.setText(sp == 1.0 ? "1x" : (sp == 1.5 ? "1.5x" : "2x"));
            if (localPlayer[0] != null) localPlayer[0].setRate(sp);
        });

        waveBox.setOnMouseClicked(e -> {
            ensurePlayer.run();
            if (localPlayer[0] != null && localPlayer[0].getTotalDuration() != null && !localPlayer[0].getTotalDuration().isUnknown()) {
                double frac = Math.max(0.0, Math.min(1.0, e.getX() / Math.max(1.0, waveBox.getWidth())));
                localPlayer[0].seek(localPlayer[0].getTotalDuration().multiply(frac));
                updateWaveFraction.run();
            }
        });

        VBox midCol = new VBox(3, waveBox, timeLbl);
        midCol.setAlignment(Pos.CENTER_LEFT);
        HBox row = new HBox(10, playPauseBtn, midCol, speedBtn);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(2, 2, 2, 0));
        return row;
    }

    private void scrollToMessage(String msgId) {
        if (msgId == null || activeMsgScroll == null || activeMessagesBox == null) return;
        Node row = bubbleNodeByMsgId.get(msgId);
        if (row == null) return;

        activeMessagesBox.layout();
        double contentH = activeMessagesBox.getBoundsInLocal().getHeight();
        double viewportH = activeMsgScroll.getViewportBounds().getHeight();
        double maxScroll = Math.max(1.0, contentH - viewportH);
        double targetY = Math.max(0.0, row.getBoundsInParent().getMinY() - 24);
        activeMsgScroll.setVvalue(Math.min(1.0, targetY / maxScroll));

        if (row instanceof HBox hbox) {
            for (Node child : hbox.getChildren()) {
                if (child.getStyleClass().contains("bubble-in") || child.getStyleClass().contains("bubble-out")) {
                    if (!child.getStyleClass().contains("bubble-highlighted")) {
                        child.getStyleClass().add("bubble-highlighted");
                    }
                    PauseTransition flash = new PauseTransition(Duration.seconds(1.8));
                    flash.setOnFinished(e -> child.getStyleClass().remove("bubble-highlighted"));
                    flash.play();
                    break;
                }
            }
        }
    }

    private void promptForwardMessage(Models.Message msg) {
        List<Models.Contact> forwardTargets = contacts.stream().filter(c -> !c.blocked && !c.blockedByPeer).toList();
        if (forwardTargets.isEmpty()) return;

        Stage dlg = new Stage();
        dlg.initModality(javafx.stage.Modality.APPLICATION_MODAL);
        if (getScene() != null && getScene().getWindow() != null) dlg.initOwner(getScene().getWindow());
        dlg.setTitle("Forward Message");
        Icons.applyStageIcon(dlg);

        Label hdr = new Label("Choose a contact or group:");
        hdr.getStyleClass().add("row-title");

        ListView<Models.Contact> listView = createContactListView(forwardTargets);

        Button confirmSendBtn = Icons.sendIconButton("Send Forwarded Message", () -> {
            Models.Contact target = listView.getSelectionModel().getSelectedItem();
            if (target == null) return;
            dlg.close();
            openChatWithContact(target, false);
            long now = System.currentTimeMillis();
            if (msg.attachmentPath != null && new File(msg.attachmentPath).exists()) {
                sendMediaFile(new File(msg.attachmentPath), msg.mediaType, activeThread, activeMessagesBox, activeMsgScroll);
            } else if (msg.text != null && !msg.text.isEmpty()) {
                Models.Message fwd = new Models.Message("Forwarded: " + msg.text, now, true, Models.DeliveryStatus.SENT);
                activeThread.messages.add(fwd);
                activeMessagesBox.getChildren().add(createBubbleRow(fwd, activeThread));
                if (socketClient != null && socketClient.isOpen()) {
                    if (target.isGroup) {
                        socketClient.sendGroupMessage(target.id.substring("group:".length()), currentUserEmail, currentUserName, now, fwd.msgId, fwd.text);
                    } else {
                        socketClient.sendDirectMessage(currentUserEmail, target.id, now, fwd.msgId, fwd.text, false);
                    }
                }
                refreshRecentChats();
            }
        });
        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().add("secondary-btn");
        cancelBtn.setOnAction(e -> dlg.close());

        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        HBox footer = new HBox(10, cancelBtn, sp, confirmSendBtn);
        footer.setAlignment(Pos.CENTER_LEFT);

        VBox content = new VBox(12, hdr, listView, footer);
        content.getStyleClass().add("grouped-bg");
        content.setPadding(new Insets(16));

        Scene scene = new Scene(content, 380, 340);
        ThemeHelper.styleScene(scene, darkMode);
        dlg.setScene(scene);
        dlg.showAndWait();
    }

    private void openImagePreview(String path, String title) {
        File f = new File(path);
        if (!f.exists()) return;
        Stage preview = new Stage();
        preview.setTitle(title);
        Icons.applyStageIcon(preview);
        ImageView iv = new ImageView(new Image(f.toURI().toString()));
        iv.setPreserveRatio(true);
        iv.setFitWidth(720);
        iv.setFitHeight(540);
        StackPane root = new StackPane(iv);
        Scene scene = new Scene(root, 760, 580);
        UITheme.apply(root);
        String css = UITheme.stylesheetUrl();
        if (css != null) scene.getStylesheets().add(css);
        preview.setScene(scene);
        preview.show();
    }

    private void openExternalFile(String path) {
        if (path == null || path.isBlank()) return;
        try {
            File f = new File(path);
            if (!f.exists() || !f.isFile()) return;
            if (WaylinkSocketClient.isDangerousFileName(f.getName())) {
                Alert warn = new Alert(Alert.AlertType.WARNING,
                    "Opening executable, script, or unsupported file types directly from chat is blocked for your safety.", ButtonType.OK);
                warn.setHeaderText("Blocked Unsafe File");
                ThemeHelper.styleDialog(warn, darkMode);
                warn.showAndWait();
                return;
            }
            // SA-04: Confirm before launching external applications for documents/archives/videos
            String lower = f.getName().toLowerCase();
            boolean isSafeInlineMedia = lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                || lower.endsWith(".gif") || lower.endsWith(".webp") || lower.endsWith(".mp3") || lower.endsWith(".wav");
            if (!isSafeInlineMedia) {
                Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                    "Open \"" + f.getName() + "\" using your system application?\n\nOnly open attachments from people you trust.",
                    ButtonType.OK, ButtonType.CANCEL);
                confirm.setHeaderText("Open External Attachment");
                ThemeHelper.styleDialog(confirm, darkMode);
                if (confirm.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
                    return;
                }
            }
            if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(f);
        } catch (Exception ignored) {}
    }

    private String cleanSenderUsername(String raw) {
        if (raw == null) return "";
        for (Models.Contact c : contacts) {
            if (!c.isGroup && (c.id.equalsIgnoreCase(raw) || c.username.equalsIgnoreCase(raw) || c.getFullName().equalsIgnoreCase(raw))) {
                String u = c.username == null ? "" : c.username.replace("@", "").trim();
                return u.isEmpty() ? c.getFullName() : u;
            }
        }
        String s = raw.trim();
        if (s.startsWith("@")) s = s.substring(1);
        int at = s.indexOf('@');
        return at > 0 ? s.substring(0, at) : s;
    }

    private void showCallAlert(Models.Contact contact, boolean video) {
        if (contact.isGroup) {
            Alert alert = new Alert(Alert.AlertType.INFORMATION);
            alert.setTitle(video ? "Video Call" : "Voice Call");
            alert.setHeaderText("Group calling unavailable");
            alert.setContentText("Peer-to-peer WebRTC voice and video calls are currently supported for 1-on-1 chats.");
            UITheme.themeAlert(alert);
            ThemeHelper.styleDialog(alert, darkMode);
            alert.showAndWait();
            return;
        }
        if (onStartCall != null) {
            onStartCall.accept(contact, video);
        }
    }
}
