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
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public class ChatView extends BorderPane {

    private final String currentUserEmail;
    private final List<Models.ChatThread> threads;
    private final List<Models.Contact> contacts;
    private final Consumer<Models.Contact> onOpenContactInfo;
    private final Runnable onUnreadChanged;
    private final Runnable onContactsChanged;
    private WaylinkSocketClient socketClient;

    private final VBox recentChatsList = new VBox();
    private final TextField searchField = new TextField();
    private final StackPane rightPane = new StackPane();

    private Models.ChatThread activeThread;
    private VBox activeMessagesBox;
    private ScrollPane activeMsgScroll;
    private Label activeStatusLbl;
    private boolean showingNewChatPicker = false;
    private boolean use24HourFormat = false; // Default 12-hour

    public ChatView(String currentUserEmail, List<Models.ChatThread> threads, List<Models.Contact> contacts,
                    Consumer<Models.Contact> onOpenContactInfo, Runnable onUnreadChanged, Runnable onContactsChanged) {
        this.currentUserEmail = currentUserEmail;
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
    }

    public void setSocketClient(WaylinkSocketClient socketClient) {
        this.socketClient = socketClient;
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
        if (!showingNewChatPicker && activeThread != null) {
            if (activeStatusLbl != null) {
                updateStatusLabel(activeStatusLbl, activeThread.contact);
            }
            rightPane.getChildren().setAll(buildConversationPane(activeThread));
        }
    }

    public void refreshAllViews() {
        refreshRecentChats();
        if (!showingNewChatPicker && activeThread != null) {
            rightPane.getChildren().setAll(buildConversationPane(activeThread));
        }
    }

    public void handleTyping(String fromEmail, boolean typing) {
        for (Models.Contact c : contacts) {
            if (c.id.equalsIgnoreCase(fromEmail)) {
                c.typing = typing;
            }
        }
        refreshRecentChats();
        if (!showingNewChatPicker && activeThread != null
            && activeThread.contact.id.equalsIgnoreCase(fromEmail) && activeStatusLbl != null) {
            updateStatusLabel(activeStatusLbl, activeThread.contact);
        }
    }

    public void receiveDirectMessage(String fromEmail, long timestamp, String text) {
        Models.ChatThread targetThread = findOrCreateThreadForSender(fromEmail);
        targetThread.contact.typing = false;
        Models.Message incoming = new Models.Message(text, timestamp, false, true);
        targetThread.messages.add(incoming);
        deliverIncomingToUi(targetThread, incoming);
    }

    public void receiveMediaMessage(String fromEmail, long timestamp, String mediaType,
                                    String fileName, String fileSize, String savedPath) {
        Models.ChatThread targetThread = findOrCreateThreadForSender(fromEmail);
        targetThread.contact.typing = false;
        Models.Message incoming = Models.Message.media(mediaType, fileName, fileSize, savedPath, timestamp, false, Color.web("#6415D5"));
        targetThread.messages.add(incoming);
        deliverIncomingToUi(targetThread, incoming);
    }

    private Models.ChatThread findOrCreateThreadForSender(String fromEmail) {
        Models.ChatThread targetThread = threads.stream()
            .filter(t -> t.contact.id.equalsIgnoreCase(fromEmail))
            .findFirst()
            .orElse(null);

        if (targetThread == null) {
            Models.Contact sender = contacts.stream()
                .filter(c -> c.id.equalsIgnoreCase(fromEmail))
                .findFirst()
                .orElseGet(() -> {
                    Models.Contact found = DatabaseManager.findRegisteredUser(fromEmail, currentUserEmail);
                    if (found == null) {
                        String namePart = fromEmail.contains("@") ? fromEmail.substring(0, fromEmail.indexOf('@')) : fromEmail;
                        found = new Models.Contact(fromEmail, namePart, "", "", "", "", "", "@" + namePart, "", "online", true, 0, Color.web("#6415D5"));
                    }
                    found.online = true;
                    found.status = "online";
                    contacts.add(found);
                    DatabaseManager.addContactForUser(currentUserEmail, fromEmail);
                    onContactsChanged.run();
                    return found;
                });
            targetThread = new Models.ChatThread(sender, 0, List.of());
            threads.add(0, targetThread);
        }
        return targetThread;
    }

    private void deliverIncomingToUi(Models.ChatThread targetThread, Models.Message incoming) {
        if (!showingNewChatPicker && activeThread == targetThread && activeMessagesBox != null) {
            activeMessagesBox.getChildren().add(createBubbleRow(incoming));
            updateStatusLabel(activeStatusLbl, activeThread.contact);
            Platform.runLater(() -> activeMsgScroll.setVvalue(1.0));
        } else {
            targetThread.unreadCount++;
            onUnreadChanged.run();
        }
        refreshRecentChats();
    }

    public void openChatWithContact(Models.Contact contact) {
        Models.ChatThread found = threads.stream()
            .filter(t -> t.contact.id.equalsIgnoreCase(contact.id))
            .findFirst()
            .orElse(null);

        if (found == null) {
            List<Models.Message> history = DatabaseManager.loadConversation(currentUserEmail, contact.id);
            found = new Models.ChatThread(contact, 0, history);
            threads.add(0, found);
        }
        showingNewChatPicker = false;
        selectThread(found);
    }

    private VBox buildLeftSidebar() {
        VBox sidebar = new VBox();
        sidebar.getStyleClass().add("sidebar");
        sidebar.setPrefWidth(310);
        sidebar.setMinWidth(270);

        Label title = new Label("Chats");
        title.getStyleClass().add("header-title");

        Button newChatBtn = new Button("New Chat", Icons.svg(Icons.NEW_CHAT, 15, Color.web("#27E85A")));
        newChatBtn.getStyleClass().add("secondary-btn");
        newChatBtn.setOnAction(e -> showNewChatScreen());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox header = new HBox(8, title, spacer, newChatBtn);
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
                thread.contact.getInitials(), thread.contact.avatarColor, thread.contact.avatarPath, 44, thread.contact.online
            );

            Label name = new Label(thread.contact.getFullName());
            name.getStyleClass().add("row-title");
            Label time = new Label(thread.getLastTime(use24HourFormat));
            time.getStyleClass().add("row-time");
            Region topSpacer = new Region();
            HBox.setHgrow(topSpacer, Priority.ALWAYS);
            HBox topLine = new HBox(6, name, topSpacer, time);
            topLine.setAlignment(Pos.CENTER_LEFT);

            Label preview = new Label(thread.getLastMessagePreview());
            if (thread.contact.typing) {
                preview.setStyle("-fx-font-size: 13px; -fx-text-fill: #27E85A; -fx-font-style: italic;");
            } else {
                preview.getStyleClass().add("row-subtitle");
            }
            preview.setMaxWidth(175);
            preview.setEllipsisString("...");

            HBox bottomLine = new HBox(6, preview);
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
            row.setOnMouseClicked(e -> {
                showingNewChatPicker = false;
                selectThread(thread);
            });
            recentChatsList.getChildren().add(row);
        }
    }

    private void selectThread(Models.ChatThread thread) {
        this.activeThread = thread;
        thread.unreadCount = 0;
        onUnreadChanged.run();
        refreshRecentChats();
        rightPane.getChildren().setAll(buildConversationPane(thread));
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

        // Add contact first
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

        ComboBox<Models.Contact> picker = new ComboBox<>();
        picker.getItems().addAll(contacts);
        picker.setMaxWidth(Double.MAX_VALUE);
        picker.setPromptText(contacts.isEmpty() ? "Add a contact above first" : "Select a contact...");
        picker.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(Models.Contact item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.getFullName() + " (" + item.username + ")");
            }
        });
        picker.setButtonCell(new ListCell<>() {
            @Override
            protected void updateItem(Models.Contact item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? (contacts.isEmpty() ? "No contacts added yet" : "Select a contact...") : item.getFullName());
            }
        });
        if (!contacts.isEmpty()) {
            picker.getSelectionModel().selectFirst();
        }

        addBtn.setOnAction(e -> {
            String query = lookupField.getText() == null ? "" : lookupField.getText().trim();
            if (query.isEmpty()) return;
            Models.Contact found = DatabaseManager.findRegisteredUser(query, currentUserEmail);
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
                DatabaseManager.addContactForUser(currentUserEmail, found.id);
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
            if (selected != null) {
                openChatWithContact(selected);
            }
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
        backChatsBtn.setOnAction(e -> showNewChatScreen());

        Label contactName = new Label(thread.contact.getFullName());
        contactName.getStyleClass().add("header-title");
        Label statusLbl = new Label();
        this.activeStatusLbl = statusLbl;
        updateStatusLabel(statusLbl, thread.contact);

        VBox titleBox = new VBox(1, contactName, statusLbl);
        titleBox.setAlignment(Pos.CENTER);
        titleBox.setStyle("-fx-cursor: hand;");
        titleBox.setOnMouseClicked(e -> onOpenContactInfo.accept(thread.contact));

        Button callBtn = new Button();
        callBtn.setGraphic(Icons.svg(Icons.CALL, 18, Color.web("#6415D5")));
        callBtn.getStyleClass().add("icon-btn");
        callBtn.setTooltip(new Tooltip("Voice Call " + thread.contact.getFullName()));
        callBtn.setOnAction(e -> showCallAlert(thread.contact, false));

        Button videoCallBtn = new Button();
        videoCallBtn.setGraphic(Icons.svg(Icons.VIDEO_CALL, 20, Color.web("#27E85A")));
        videoCallBtn.getStyleClass().add("icon-btn");
        videoCallBtn.setTooltip(new Tooltip("Video Call " + thread.contact.getFullName()));
        videoCallBtn.setOnAction(e -> showCallAlert(thread.contact, true));

        StackPane avatar = Icons.avatar(
            thread.contact.getInitials(), thread.contact.avatarColor, thread.contact.avatarPath, 36, thread.contact.online
        );
        avatar.setStyle("-fx-cursor: hand;");
        avatar.setOnMouseClicked(e -> onOpenContactInfo.accept(thread.contact));

        Region leftSpacer = new Region();
        Region rightSpacer = new Region();
        HBox.setHgrow(leftSpacer, Priority.ALWAYS);
        HBox.setHgrow(rightSpacer, Priority.ALWAYS);

        HBox header = new HBox(10, backChatsBtn, leftSpacer, titleBox, rightSpacer, videoCallBtn, callBtn, avatar);
        header.getStyleClass().add("header-bar");
        header.setAlignment(Pos.CENTER);

        VBox messagesBox = new VBox(8);
        messagesBox.setPadding(new Insets(14, 16, 14, 16));
        for (Models.Message msg : thread.messages) {
            messagesBox.getChildren().add(createBubbleRow(msg));
        }

        ScrollPane msgScroll = new ScrollPane(messagesBox);
        msgScroll.setFitToWidth(true);
        msgScroll.getStyleClass().add("chat-canvas");
        this.activeMessagesBox = messagesBox;
        this.activeMsgScroll = msgScroll;
        Platform.runLater(() -> msgScroll.setVvalue(1.0));

        Button attachBtn = new Button();
        attachBtn.setGraphic(Icons.svg(Icons.ATTACH_FILE, 20, Color.web("#8E92A4")));
        attachBtn.getStyleClass().add("icon-btn");
        attachBtn.setTooltip(new Tooltip("Attach photo or file"));

        TextField input = new TextField();
        input.setPromptText("Message");
        input.getStyleClass().add("composer-input");
        HBox.setHgrow(input, Priority.ALWAYS);

        Button emojiBtn = new Button();
        emojiBtn.setGraphic(Icons.svg(Icons.EMOJI, 20, Color.web("#8E92A4")));
        emojiBtn.getStyleClass().add("icon-btn");
        emojiBtn.setOnAction(e -> {
            input.appendText(" \uD83D\uDE0A");
            input.requestFocus();
        });

        HBox inputWrap = new HBox(6, input, emojiBtn);
        inputWrap.getStyleClass().add("composer-input-wrap");
        inputWrap.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(inputWrap, Priority.ALWAYS);

        Button actionBtn = new Button();
        actionBtn.setGraphic(Icons.svg(Icons.MIC, 20, Color.web("#8E92A4")));
        actionBtn.getStyleClass().add("icon-btn");

        PauseTransition typingStopTimer = new PauseTransition(Duration.seconds(1.8));
        typingStopTimer.setOnFinished(ev -> {
            if (socketClient != null && socketClient.isOpen()) {
                socketClient.sendTyping(thread.contact.id, false);
            }
        });

        input.textProperty().addListener((obs, o, n) -> {
            boolean hasText = n != null && !n.trim().isEmpty();
            actionBtn.setGraphic(hasText
                ? Icons.svg(Icons.SEND, 20, Color.web("#27E85A"))
                : Icons.svg(Icons.MIC, 20, Color.web("#8E92A4")));

            if (socketClient != null && socketClient.isOpen()) {
                if (hasText) {
                    socketClient.sendTyping(thread.contact.id, true);
                    typingStopTimer.playFromStart();
                } else {
                    typingStopTimer.stop();
                    socketClient.sendTyping(thread.contact.id, false);
                }
            }
        });

        Runnable sendMessage = () -> {
            String text = input.getText() == null ? "" : input.getText().trim();
            if (text.isEmpty()) return;

            typingStopTimer.stop();
            long now = System.currentTimeMillis();
            Models.Message outgoing = new Models.Message(text, now, true, true);
            thread.messages.add(outgoing);
            messagesBox.getChildren().add(createBubbleRow(outgoing));
            input.clear();
            refreshRecentChats();
            Platform.runLater(() -> msgScroll.setVvalue(1.0));

            DatabaseManager.saveMessage(currentUserEmail, thread.contact.id, text, now);
            if (socketClient != null && socketClient.isOpen()) {
                socketClient.sendTyping(thread.contact.id, false);
                socketClient.sendDirectMessage(thread.contact.id, now, text);
            }
        };

        actionBtn.setOnAction(e -> sendMessage.run());
        input.setOnAction(e -> sendMessage.run());

        attachBtn.setOnAction(e -> {
            FileChooser chooser = new FileChooser();
            chooser.setTitle("Send Photo, Video, or File");
            chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("All Media & Files", "*.*"),
                new FileChooser.ExtensionFilter("Images", "*.png", "*.jpg", "*.jpeg", "*.gif", "*.webp"),
                new FileChooser.ExtensionFilter("Videos", "*.mp4", "*.mov", "*.mkv", "*.avi", "*.webm")
            );
            File file = chooser.showOpenDialog(getScene() != null ? getScene().getWindow() : null);
            if (file == null) return;
            if (file.length() > 15L * 1024 * 1024) {
                Alert a = new Alert(Alert.AlertType.WARNING, "Please choose a file under 15 MB.", ButtonType.OK);
                a.setHeaderText(null);
                a.showAndWait();
                return;
            }
            try {
                byte[] bytes = Files.readAllBytes(file.toPath());
                String name = file.getName();
                String lower = name.toLowerCase();
                String mediaType = (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".gif") || lower.endsWith(".webp"))
                    ? "IMAGE"
                    : (lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".mkv") || lower.endsWith(".avi") || lower.endsWith(".webm"))
                    ? "VIDEO"
                    : "FILE";
                String size = file.length() >= 1024 * 1024
                    ? String.format("%.1f MB", file.length() / (1024.0 * 1024.0))
                    : Math.max(1, file.length() / 1024) + " KB";

                Path mediaDir = Path.of("chatapp_media");
                Files.createDirectories(mediaDir);
                Path localCopy = mediaDir.resolve(System.currentTimeMillis() + "_" + name.replaceAll("[^a-zA-Z0-9._-]", "_"));
                Files.write(localCopy, bytes);

                long now = System.currentTimeMillis();
                Models.Message att = Models.Message.media(mediaType, name, size, localCopy.toAbsolutePath().toString(), now, true, Color.web("#6415D5"));
                thread.messages.add(att);
                messagesBox.getChildren().add(createBubbleRow(att));
                refreshRecentChats();
                Platform.runLater(() -> msgScroll.setVvalue(1.0));

                DatabaseManager.saveMediaMessage(currentUserEmail, thread.contact.id, mediaType, name, size, localCopy.toAbsolutePath().toString(), now);
                if (socketClient != null && socketClient.isOpen()) {
                    socketClient.sendMedia(thread.contact.id, now, mediaType, name, size, bytes);
                }
            } catch (Exception ex) {
                Alert a = new Alert(Alert.AlertType.ERROR, "Could not send file: " + ex.getMessage(), ButtonType.OK);
                a.setHeaderText(null);
                a.showAndWait();
            }
        });

        HBox composer = new HBox(10, attachBtn, inputWrap, actionBtn);
        composer.getStyleClass().add("composer-bar");
        composer.setAlignment(Pos.CENTER);

        pane.setTop(header);
        pane.setCenter(msgScroll);
        pane.setBottom(composer);
        return pane;
    }

    private void updateStatusLabel(Label lbl, Models.Contact c) {
        if (c.typing) {
            lbl.setText("typing...");
            lbl.setStyle("-fx-font-size: 12px; -fx-text-fill: #27E85A; -fx-font-style: italic;");
        } else if (c.online) {
            lbl.setText("online");
            lbl.setStyle("-fx-font-size: 12px; -fx-text-fill: #27E85A;");
        } else {
            lbl.setText(c.status);
            lbl.setStyle("-fx-font-size: 12px; -fx-text-fill: #8E92A4;");
        }
    }

    private HBox createBubbleRow(Models.Message msg) {
        VBox bubble = new VBox(4);
        bubble.getStyleClass().add(msg.outgoing ? "bubble-out" : "bubble-in");
        bubble.setMaxWidth(360);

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
                Label cap = new Label(msg.attachmentName + " \u2022 " + msg.attachmentSize);
                cap.getStyleClass().add("row-time");
                VBox imgBox = new VBox(4, iv, cap);
                bubble.getChildren().add(imgBox);
            } else {
                StackPane iconBox;
                if ("VIDEO".equals(msg.mediaType)) {
                    Circle playBg = new Circle(24, Color.web("#6415D5"));
                    iconBox = new StackPane(playBg, Icons.svg(Icons.PLAY, 22, Color.WHITE));
                } else {
                    Rectangle thumb = new Rectangle(48, 48, msg.attachmentThumbColor != null ? msg.attachmentThumbColor : Color.web("#6415D5"));
                    thumb.setArcWidth(10);
                    thumb.setArcHeight(10);
                    iconBox = new StackPane(thumb, Icons.svg(Icons.ATTACH_FILE, 20, Color.WHITE));
                }
                Label fName = new Label(msg.attachmentName);
                fName.setStyle("-fx-font-size: 13px; -fx-font-weight: bold; -fx-text-fill: #27E85A;");
                Label fSize = new Label(("VIDEO".equals(msg.mediaType) ? "Video \u2022 " : "File \u2022 ") + msg.attachmentSize);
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
            Label body = new Label(msg.text);
            body.getStyleClass().add("bubble-text");
            body.setWrapText(true);
            bubble.getChildren().add(body);
        }

        String formattedTime = Models.formatTime(msg.timestamp, use24HourFormat);
        String meta = msg.outgoing ? (formattedTime + (msg.read ? " \u2713\u2713" : " \u2713")) : formattedTime;
        Label timeLbl = new Label(meta);
        timeLbl.getStyleClass().add(msg.outgoing ? "bubble-time-out" : "bubble-time");
        HBox timeRow = new HBox(timeLbl);
        timeRow.setAlignment(Pos.CENTER_RIGHT);
        bubble.getChildren().add(timeRow);

        HBox row = new HBox(bubble);
        row.setAlignment(msg.outgoing ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        return row;
    }

    private void openImagePreview(String path, String title) {
        File f = new File(path);
        if (!f.exists()) return;
        Stage preview = new Stage();
        preview.setTitle(title);
        ImageView iv = new ImageView(new Image(f.toURI().toString()));
        iv.setPreserveRatio(true);
        iv.setFitWidth(720);
        iv.setFitHeight(540);
        StackPane root = new StackPane(iv);
        root.setStyle("-fx-background-color: #121318;");
        preview.setScene(new Scene(root, 760, 580));
        preview.show();
    }

    private void openExternalFile(String path) {
        if (path == null) return;
        try {
            File f = new File(path);
            if (f.exists() && Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(f);
            }
        } catch (Exception ignored) {
        }
    }

    private void showCallAlert(Models.Contact contact, boolean video) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle(video ? "Video Call" : "Voice Call");
        alert.setHeaderText((video ? "Starting video call with " : "Calling ") + contact.getFullName() + "...");
        alert.setContentText("Ringing " + contact.mainPhone);
        alert.showAndWait();
    }
}
