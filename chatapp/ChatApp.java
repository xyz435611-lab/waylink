package chatapp;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class ChatApp extends Application {

    private enum MenuTab {
        CHAT, CONTACTS, SETTINGS, PROFILE
    }

    private Stage primaryStage;
    private Scene mainScene;
    private BorderPane appShell;
    private StackPane contentArea;

    private Models.UserProfile currentUser;
    private List<Models.Contact> contacts;
    private List<Models.ChatThread> chatThreads;
    private WaylinkSocketClient socketClient;

    private ChatView chatView;
    private ContactsView contactsView;
    private SettingsView settingsView;
    private ProfileView profileView;

    private MenuTab activeTab = MenuTab.CHAT;
    private boolean darkMode = true;       // Default: Dark Mode
    private boolean use24Hour = false;     // Default: 12-Hour Format
    private String selectedLanguage = "English";
    private final Set<String> currentOnlineEmails = new HashSet<>();

    private VBox chatTabBtn, contactsTabBtn, settingsTabBtn, profileTabBtn;
    private Label chatBadgeLbl;
    private Timeline sessionHeartbeatTimer;
    private volatile boolean refreshingJwt = false;
    private CallWindow activeCallWindow;

    @Override
    public void start(Stage stage) {
        this.primaryStage = stage;
        stage.setTitle("waylink");
        Icons.applyStageIcon(stage);
        stage.setMinWidth(820);
        stage.setMinHeight(580);

        // Attempt to auto-resume session on startup
        new Thread(() -> {
            try {
                Models.UserProfile resumedUser = CloudSession.resume();
                if (resumedUser != null) {
                    Platform.runLater(() -> {
                        this.currentUser = resumedUser;
                        showMainChatInterface();
                        stage.show();
                    });
                    return;
                }
            } catch (Exception ignored) {
            }
            // If resume fails, show welcome screen
            Platform.runLater(() -> {
                showWelcomeScreen();
                stage.show();
            });
        }).start();
    }

    @Override
    public void stop() {
        if (activeCallWindow != null) {
            activeCallWindow.endCall(true);
            activeCallWindow = null;
        }
        disconnectSocket();
        WebRtcCallEngine.shutdownFactory();
    }

    private void showWelcomeScreen() {
        disconnectSocket();
        primaryStage.setTitle("waylink");
        WelcomeView welcome = new WelcomeView(
            selectedLanguage,
            lang -> selectedLanguage = lang,
            this::showLoginScreen,
            this::showSignUpScreen,
            quickUser -> {
                this.currentUser = quickUser;
                showMainChatInterface();
            }
        );
        Scene scene = new Scene(welcome, 980, 680);
        applyStylesheet(scene);
        primaryStage.setScene(scene);
    }

    private void showLoginScreen() {
        LoginView loginView = new LoginView(
            user -> {
                this.currentUser = user;
                showMainChatInterface();
            },
            this::showVerifyScreen,
            this::showWelcomeScreen,
            this::showSignUpScreen,
            this::showForgotPasswordScreen
        );
        Scene loginScene = new Scene(loginView, 980, 680);
        applyStylesheet(loginScene);
        primaryStage.setScene(loginScene);
    }

    private void showForgotPasswordScreen(String prefillEmail) {
        ForgotPasswordView forgotView = new ForgotPasswordView(
            prefillEmail,
            this::showLoginScreen
        );
        Scene scene = new Scene(forgotView, 980, 680);
        applyStylesheet(scene);
        primaryStage.setScene(scene);
    }

    private void showSignUpScreen() {
        SignUpView signUpView = new SignUpView(
            this::showVerifyScreen,
            this::showWelcomeScreen
        );
        Scene scene = new Scene(signUpView, 980, 680);
        applyStylesheet(scene);
        primaryStage.setScene(scene);
    }

    private void showVerifyScreen(Models.UserProfile user) {
        VerifyEmailView verifyView = new VerifyEmailView(
            user,
            verifiedUser -> {
                this.currentUser = verifiedUser;
                showMainChatInterface();
            },
            this::showWelcomeScreen
        );
        Scene scene = new Scene(verifyView, 980, 680);
        applyStylesheet(scene);
        primaryStage.setScene(scene);
    }

    private void showMainChatInterface() {
        // Initialize per-user X25519 E2EE identity keypair (DPAPI-protected on Windows) before socket/media handling
        String myE2eePubKey = "";
        try {
            myE2eePubKey = E2eeCrypto.initializeForUser(currentUser.email);
        } catch (Exception ex) {
            System.err.println("[waylink-e2ee] Could not initialize E2EE keypair: " + ex.getMessage());
        }

        // Verify / create per-user media storage folders (with C:<->D: fallback) on every launch
        String storageUser = (currentUser.username != null && !currentUser.username.isBlank())
            ? currentUser.username : currentUser.email;
        MediaStorageManager.initializeForUser(storageUser);

        contacts = CloudSession.loadContacts(currentUser.email);
        contacts.addAll(CloudSession.loadGroups(currentUser.email));
        chatThreads = new ArrayList<>();
        for (Models.Contact c : contacts) {
            List<Models.Message> history = CloudSession.loadMessages(currentUser.email, c.id);
            if (!history.isEmpty() || c.isGroup) {
                chatThreads.add(new Models.ChatThread(c, 0, history));
            }
        }

        appShell = new BorderPane();
        appShell.getStyleClass().add("app-root");
        if (darkMode) {
            appShell.getStyleClass().add("dark-theme");
        }

        contentArea = new StackPane();
        appShell.setCenter(contentArea);
        appShell.setBottom(buildBottomNav());

        contactsView = new ContactsView(
            currentUser.email,
            contacts,
            contact -> {
                switchTab(MenuTab.CHAT);
                chatView.openChatWithContact(contact, false);
            },
            contact -> {
                switchTab(MenuTab.CHAT);
                chatView.openChatWithContact(contact, true);
            },
            contact -> chatView.openSharedMediaDialog(contact),
            (sharedContact, recipient) -> {
                switchTab(MenuTab.CHAT);
                chatView.shareContactTo(sharedContact, recipient);
            },
            () -> {
                if (chatView != null) chatView.refreshAllViews();
            }
        );

        chatView = new ChatView(
            currentUser.email,
            currentUser.getFullName(),
            chatThreads,
            contacts,
            contact -> {
                switchTab(MenuTab.CONTACTS);
                contactsView.showContactInfo(contact);
            },
            this::updateUnreadBadge,
            () -> {
                applyOnlineSetToContacts();
                contactsView.refresh();
                if (socketClient != null) socketClient.requestOnlineList();
            }
        );
        chatView.setUse24HourFormat(use24Hour);
        chatView.setSecretChatTtlSec(currentUser.secretChatTtlSec);
        chatView.setOnStartCall(this::startOutgoingCall);
        contactsView.setOnStartCall(this::startOutgoingCall);

        new Thread(() -> {
            int persistedSec = CloudSession.getSecretChatTimerSeconds();
            currentUser.secretChatTtlSec = persistedSec;
            Platform.runLater(() -> {
                if (chatView != null) chatView.setSecretChatTtlSec(persistedSec);
            });
        }).start();

        settingsView = new SettingsView(
            currentUser,
            darkMode,
            use24Hour,
            isDark -> {
                darkMode = isDark;
                UITheme.setDark(isDark);
                if (darkMode) {
                    if (!appShell.getStyleClass().contains("dark-theme")) {
                        appShell.getStyleClass().add("dark-theme");
                    }
                } else {
                    appShell.getStyleClass().remove("dark-theme");
                }
                chatView.setDarkMode(darkMode);
                contactsView.setDarkMode(darkMode);
            },
            is24 -> {
                use24Hour = is24;
                chatView.setUse24HourFormat(use24Hour);
            },
            unblockedEmail -> {
                for (Models.Contact c : contacts) {
                    if (c.id.equalsIgnoreCase(unblockedEmail)) c.blocked = false;
                }
                contactsView.refresh();
                chatView.refreshAllViews();
            },
            () -> switchTab(MenuTab.PROFILE),
            this::handleSessionExpiredOrRevoked
        );
        settingsView.setOnStartCall(this::startOutgoingCall);

        profileView = new ProfileView(
            currentUser,
            updatedUser -> {
                if (socketClient != null && socketClient.isOpen()) {
                    socketClient.broadcastProfileUpdate(updatedUser);
                }
            },
            () -> {
                CloudSession.switchAccount();
                currentUser = null;
                showWelcomeScreen();
            },
            () -> {
                String emailToLogout = currentUser != null ? currentUser.email : "";
                CloudSession.logout(emailToLogout);
                currentUser = null;
                showWelcomeScreen();
            }
        );

        connectWebSocket(myE2eePubKey);
        startSessionHeartbeat();
        updateUnreadBadge();
        switchTab(MenuTab.CHAT);

        mainScene = new Scene(appShell, 980, 680);
        applyStylesheet(mainScene);
        primaryStage.setScene(mainScene);
    }

    private void connectWebSocket(String myE2eePubKey) {
        try {
            socketClient = CloudSession.ensureConnected();
            socketClient.setHandlers(
                this::handleOnlineUsersUpdate,
                (fromEmail, msgId, timestamp, text, isPrivate, expiresAtMs, effectiveTtlSec) ->
                    chatView.receiveDirectMessage(fromEmail, msgId, timestamp, text, isPrivate, expiresAtMs, effectiveTtlSec),
                (groupId, fromEmail, fromName, msgId, timestamp, text) ->
                    chatView.receiveGroupMessage(groupId, fromEmail, fromName, msgId, timestamp, text),
                (fromUser, msgId, status) -> chatView.updateMessageStatus(fromUser, msgId, status),
                (fromUser, msgId) -> chatView.handlePrivateSeen(fromUser, msgId),
                (chatKey, preview) -> chatView.handleRemotePin(chatKey, preview),
                (fromEmail, isTyping) -> chatView.handleTyping(fromEmail, isTyping),
                (chatKey, fromEmail, msgId, timestamp, mediaType, fileName, fileSize, savedPath, isPrivate) ->
                    chatView.receiveMediaMessage(chatKey, fromEmail, msgId, timestamp, mediaType, fileName, fileSize, savedPath, isPrivate),
                this::handleRemoteProfileUpdate,
                () -> primaryStage.setTitle("waylink \u2014 " + currentUser.username + " (Online)")
            );
            socketClient.setSessionCallbacks(
                this::handleSessionExpiredOrRevoked,
                this::refreshJwtInBackground
            );
            socketClient.setRtcSignalHandler(this::handleIncomingRtcSignal);
            socketClient.setChatManagementHandlers(
                (chatKey, msgId, isPrivate) -> chatView.handleRemoteMessageDeleted(chatKey, msgId, isPrivate),
                (chatKey, msgId, newBody, isPrivate) -> chatView.handleRemoteMessageEdited(chatKey, msgId, newBody, isPrivate),
                chatKey -> chatView.handleRemoteChatCleared(chatKey)
            );
            socketClient.setSyncAndSecurityHandlers(
                (peerEmail, msgId, expiresAtMs, effectiveTtlSec) -> chatView.handlePrivateAck(peerEmail, msgId, expiresAtMs, effectiveTtlSec),
                (peerEmail, active, effectiveTtlSec) -> chatView.handleRemoteSecretState(peerEmail, active, effectiveTtlSec),
                (peerEmail, blockedByPeer) -> chatView.handleRemoteBlockStatus(peerEmail, blockedByPeer),
                (msgId, reason) -> chatView.handleMediaError(msgId, reason)
            );
            String activeJwt = CloudSession.getActiveAccessJwt(currentUser.email);
            socketClient.authenticateSession(currentUser.email, activeJwt);
            primaryStage.setTitle("waylink \u2014 " + currentUser.username + " (Online)");
            chatView.setSocketClient(socketClient);
            if (myE2eePubKey != null && !myE2eePubKey.isBlank()) {
                final String pubToUpload = myE2eePubKey;
                Thread keyReg = new Thread(() -> CloudSession.registerE2eePublicKey(pubToUpload), "waylink-e2ee-reg");
                keyReg.setDaemon(true);
                keyReg.start();
            }
            // Pull any offline E2EE media files queued while this user was disconnected
            socketClient.requestPendingMedia();
        } catch (Exception e) {
            System.err.println("[waylink-ws] Could not connect client: " + e.getMessage());
        }
    }

    private void startSessionHeartbeat() {
        stopSessionHeartbeat();
        sessionHeartbeatTimer = new Timeline(new KeyFrame(Duration.seconds(60), e -> {
            if (currentUser == null || currentUser.email == null) return;
            SessionStore.SavedSession s = SessionStore.getSavedAccount(currentUser.email);
            if (s == null || s.isSessionExpired()) {
                handleSessionExpiredOrRevoked();
                return;
            }
            long nowSec = System.currentTimeMillis() / 1000L;
            if (s.exp() > 0 && nowSec + 180 >= s.exp()) {
                refreshJwtInBackground();
            }
        }));
        sessionHeartbeatTimer.setCycleCount(Timeline.INDEFINITE);
        sessionHeartbeatTimer.play();
    }

    private void stopSessionHeartbeat() {
        if (sessionHeartbeatTimer != null) {
            sessionHeartbeatTimer.stop();
            sessionHeartbeatTimer = null;
        }
    }

    private void refreshJwtInBackground() {
        Models.UserProfile u = this.currentUser;
        if (u == null || u.email == null || refreshingJwt) return;
        refreshingJwt = true;
        Thread t = new Thread(() -> {
            try {
                boolean valid = CloudSession.refreshActiveJwt(u.email);
                if (!valid) {
                    Platform.runLater(this::handleSessionExpiredOrRevoked);
                } else {
                    String freshJwt = CloudSession.getActiveAccessJwt(u.email);
                    WaylinkSocketClient ws = this.socketClient;
                    if (ws != null && ws.isOpen() && !freshJwt.isBlank()) {
                        ws.authenticateSession(u.email, freshJwt);
                    }
                }
            } finally {
                refreshingJwt = false;
            }
        }, "waylink-jwt-refresh");
        t.setDaemon(true);
        t.start();
    }

    private void handleSessionExpiredOrRevoked() {
        if (currentUser == null) return;
        String expiredEmail = currentUser.email;
        currentUser = null;
        SessionStore.removeAccount(expiredEmail);
        showWelcomeScreen();
    }

    private void handleRemoteProfileUpdate(String email, String first, String last,
                                           String username, String bio, String savedAvatarPath) {
        if (contacts == null) return;
        for (Models.Contact c : contacts) {
            if (c.id.equalsIgnoreCase(email)) {
                c.firstName = first;
                c.lastName = last;
                c.username = username;
                c.bio = bio;
                if (savedAvatarPath != null && !savedAvatarPath.isBlank()) {
                    c.avatarPath = savedAvatarPath;
                }
            }
        }
        if (chatView != null) chatView.refreshAllViews();
        if (contactsView != null) contactsView.refresh();
    }

    private void startOutgoingCall(Models.Contact peer, boolean videoCall) {
        if (currentUser == null || socketClient == null || !socketClient.isOpen()) return;
        if (activeCallWindow != null) {
            javafx.scene.control.Alert busy = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.INFORMATION);
            busy.setTitle("Call In Progress");
            busy.setHeaderText("Already on a call");
            busy.setContentText("End your current call before starting a new one.");
            UITheme.themeAlert(busy);
            ThemeHelper.styleDialog(busy, darkMode);
            busy.showAndWait();
            return;
        }
        activeCallWindow = CallWindow.openOutgoing(
            primaryStage, peer, currentUser.email, videoCall, socketClient,
            () -> activeCallWindow = null
        );
    }

    private void handleIncomingRtcSignal(String fromEmail, String callId, String signalType, String payload) {
        if (currentUser == null || socketClient == null) return;
        if ("INVITE".equals(signalType)) {
            if (activeCallWindow != null) {
                socketClient.sendRtcSignal(currentUser.email, fromEmail, callId, "REJECT", "BUSY");
                return;
            }
            boolean isVideo = "VIDEO".equalsIgnoreCase(payload);
            Models.Contact caller = findContactByEmail(fromEmail);
            activeCallWindow = CallWindow.openIncoming(
                primaryStage, caller, currentUser.email, callId, isVideo, socketClient,
                () -> activeCallWindow = null
            );
            return;
        }
        if (activeCallWindow != null
            && callId.equals(activeCallWindow.getCallId())
            && fromEmail.equalsIgnoreCase(activeCallWindow.getPeerEmail())) {
            activeCallWindow.handleSignal(signalType, payload);
        }
    }

    private Models.Contact findContactByEmail(String email) {
        if (contacts != null) {
            for (Models.Contact c : contacts) {
                if (!c.isGroup && c.id.equalsIgnoreCase(email)) return c;
            }
        }
        String fallbackName = email.contains("@") ? email.substring(0, email.indexOf('@')) : email;
        return new Models.Contact(
            email, fallbackName, "", "", "", "", "", "@" + fallbackName, "",
            "online", true, 0, Color.web("#6415D5")
        );
    }

    private void disconnectSocket() {
        if (activeCallWindow != null) {
            activeCallWindow.endCall(true);
            activeCallWindow = null;
        }
        stopSessionHeartbeat();
        CloudSession.close();
        socketClient = null;
    }

    private void handleOnlineUsersUpdate(Set<String> onlineEmails) {
        currentOnlineEmails.clear();
        currentOnlineEmails.addAll(onlineEmails);
        applyOnlineSetToContacts();
        if (chatView != null) {
            chatView.refreshOnlineStatuses();
        }
        if (contactsView != null) {
            contactsView.refresh();
        }
    }

    private void applyOnlineSetToContacts() {
        if (contacts == null) return;
        for (Models.Contact c : contacts) {
            boolean isOnline = currentOnlineEmails.contains(c.id.toLowerCase());
            c.online = isOnline;
            c.status = isOnline ? "online" : "offline";
            if (!isOnline) {
                c.typing = false;
            }
        }
    }

    private HBox buildBottomNav() {
        chatBadgeLbl = new Label("0");
        chatBadgeLbl.getStyleClass().add("unread-badge");

        chatTabBtn = createNavTab("Chat", Icons.CHAT_BUBBLE, MenuTab.CHAT, true);
        contactsTabBtn = createNavTab("Contacts", Icons.CONTACTS_GROUP, MenuTab.CONTACTS, false);
        settingsTabBtn = createNavTab("Settings", Icons.SETTINGS_GEAR, MenuTab.SETTINGS, false);
        profileTabBtn = createNavTab("Profile", Icons.PROFILE_CIRCLE, MenuTab.PROFILE, false);

        HBox nav = new HBox(12, chatTabBtn, contactsTabBtn, settingsTabBtn, profileTabBtn);
        nav.getStyleClass().add("bottom-nav");
        nav.setAlignment(Pos.CENTER);

        for (Node n : nav.getChildren()) {
            HBox.setHgrow(n, Priority.ALWAYS);
        }
        return nav;
    }

    private VBox createNavTab(String labelText, String svgPath, MenuTab tab, boolean withBadge) {
        Node icon = Icons.svg(svgPath, 22, Color.web("#8E92A4"));
        StackPane iconWrap = new StackPane(icon);
        iconWrap.setMinSize(36, 26);

        if (withBadge) {
            StackPane.setAlignment(chatBadgeLbl, Pos.TOP_RIGHT);
            iconWrap.getChildren().add(chatBadgeLbl);
        }

        Label lbl = new Label(labelText);
        lbl.getStyleClass().add("nav-label");

        VBox box = new VBox(2, iconWrap, lbl);
        box.getStyleClass().add("nav-tab");
        box.setAlignment(Pos.CENTER);
        box.setUserData(svgPath);
        box.setOnMouseClicked(e -> switchTab(tab));
        return box;
    }

    private void switchTab(MenuTab tab) {
        this.activeTab = tab;
        switch (tab) {
            case CHAT -> {
                chatView.setSecretChatTtlSec(currentUser.secretChatTtlSec);
                chatView.refreshRecentChats();
                contentArea.getChildren().setAll(chatView);
            }
            case CONTACTS -> contentArea.getChildren().setAll(contactsView);
            case SETTINGS -> contentArea.getChildren().setAll(settingsView);
            case PROFILE -> contentArea.getChildren().setAll(profileView);
        }
        updateNavStyles();
    }

    private void updateNavStyles() {
        styleTab(chatTabBtn, activeTab == MenuTab.CHAT);
        styleTab(contactsTabBtn, activeTab == MenuTab.CONTACTS);
        styleTab(settingsTabBtn, activeTab == MenuTab.SETTINGS);
        styleTab(profileTabBtn, activeTab == MenuTab.PROFILE);
    }

    private void styleTab(VBox tabBox, boolean isActive) {
        String svgPath = (String) tabBox.getUserData();
        StackPane iconWrap = (StackPane) tabBox.getChildren().get(0);
        Color c = isActive ? Color.web("#27E85A") : Color.web("#8E92A4");
        iconWrap.getChildren().set(0, Icons.svg(svgPath, 22, c));

        Label lbl = (Label) tabBox.getChildren().get(1);
        lbl.getStyleClass().removeAll("nav-label", "nav-label-active");
        lbl.getStyleClass().add(isActive ? "nav-label-active" : "nav-label");
    }

    private void updateUnreadBadge() {
        int totalUnread = chatThreads.stream().mapToInt(t -> t.unreadCount).sum();
        chatBadgeLbl.setText(String.valueOf(totalUnread));
        chatBadgeLbl.setVisible(totalUnread > 0);
        chatBadgeLbl.setManaged(totalUnread > 0);
    }

    private void applyStylesheet(Scene scene) {
        URL css = getClass().getResource("styles.css");
        if (css != null) {
            scene.getStylesheets().add(css.toExternalForm());
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
