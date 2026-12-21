package chatapp;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public final class ContactsView extends BorderPane {

    private final String currentUserEmail;
    private final List<Models.Contact> contacts;
    private final Consumer<Models.Contact> onSendMessage;
    private final Consumer<Models.Contact> onStartSecretChat;
    private final Consumer<Models.Contact> onOpenSharedMedia;
    private final java.util.function.BiConsumer<Models.Contact, Models.Contact> onShareContact;
    private final Runnable onBlockChanged;
    private java.util.function.BiConsumer<Models.Contact, Boolean> onStartCall;
    private boolean darkMode = true;

    private final VBox contactListBox = new VBox();
    private final TextField searchField = new TextField();
    private final StackPane rightPane = new StackPane();
    private Models.Contact selectedContact;

    public ContactsView(String currentUserEmail, List<Models.Contact> contacts,
                        Consumer<Models.Contact> onSendMessage,
                        Consumer<Models.Contact> onStartSecretChat,
                        Consumer<Models.Contact> onOpenSharedMedia,
                        java.util.function.BiConsumer<Models.Contact, Models.Contact> onShareContact,
                        Runnable onBlockChanged) {
        this.currentUserEmail = currentUserEmail;
        this.contacts = contacts;
        this.onSendMessage = onSendMessage;
        this.onStartSecretChat = onStartSecretChat;
        this.onOpenSharedMedia = onOpenSharedMedia;
        this.onShareContact = onShareContact;
        this.onBlockChanged = onBlockChanged;

        setLeft(buildSidebar());
        setCenter(rightPane);

        if (!contacts.isEmpty()) {
            showContactInfo(contacts.get(0));
        } else {
            showEmptyState();
        }
    }

    public void setDarkMode(boolean darkMode) {
        this.darkMode = darkMode;
    }

    public void setOnStartCall(java.util.function.BiConsumer<Models.Contact, Boolean> onStartCall) {
        this.onStartCall = onStartCall;
    }

    public void refresh() {
        refreshList();
        if (selectedContact != null) {
            rightPane.getChildren().setAll(buildInfoView(selectedContact));
        }
    }

    public void showContactInfo(Models.Contact contact) {
        this.selectedContact = contact;
        refreshList();
        rightPane.getChildren().setAll(buildInfoView(contact));
    }

    private void showEmptyState() {
        Label empty = new Label("No contacts yet.\nClick + above to add a verified Waylink user by email or @username.");
        empty.getStyleClass().add("row-subtitle");
        empty.setWrapText(true);
        empty.setAlignment(Pos.CENTER);
        StackPane wrap = new StackPane(empty);
        wrap.getStyleClass().add("grouped-bg");
        wrap.setPadding(new Insets(32));
        rightPane.getChildren().setAll(wrap);
    }

    private VBox buildSidebar() {
        VBox sidebar = new VBox();
        sidebar.getStyleClass().add("sidebar");
        sidebar.setPrefWidth(310);
        sidebar.setMinWidth(270);

        Label title = new Label("Contacts");
        title.getStyleClass().add("header-title");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button addBtn = new Button("", Icons.svg(Icons.PLUS, 18, Color.web("#27E85A")));
        addBtn.getStyleClass().add("icon-btn");
        addBtn.setTooltip(new Tooltip("Add Contact"));
        addBtn.setOnAction(e -> promptAddContact());

        HBox header = new HBox(8, title, spacer, addBtn);
        header.getStyleClass().add("header-bar");
        header.setAlignment(Pos.CENTER_LEFT);

        searchField.setPromptText("Search contacts");
        searchField.getStyleClass().add("search-input");
        HBox.setHgrow(searchField, Priority.ALWAYS);
        searchField.textProperty().addListener((obs, o, n) -> refreshList());

        HBox searchBox = new HBox(8, Icons.svg(Icons.SEARCH, 16, Color.web("#8E92A4")), searchField);
        searchBox.getStyleClass().add("search-box");
        searchBox.setAlignment(Pos.CENTER_LEFT);

        VBox searchWrap = new VBox(searchBox);
        searchWrap.setPadding(new Insets(8, 12, 8, 12));

        ScrollPane scroll = new ScrollPane(contactListBox);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        sidebar.getChildren().addAll(header, searchWrap, scroll);
        refreshList();
        return sidebar;
    }

    private void promptAddContact() {
        TextInputDialog dialog = new TextInputDialog();
        dialog.setTitle("Add Waylink Contact");
        dialog.setHeaderText("Find a verified Waylink user");
        dialog.setContentText("Email or @username:");
        ThemeHelper.styleDialog(dialog, darkMode);
        Optional<String> res = dialog.showAndWait();
        res.ifPresent(query -> {
            Models.Contact found = CloudSession.findUser(query.trim(), currentUserEmail);
            if (found == null) {
                Alert a = new Alert(Alert.AlertType.WARNING, "No verified Waylink user found for \"" + query + "\".", ButtonType.OK);
                a.setHeaderText(null);
                ThemeHelper.styleDialog(a, darkMode);
                a.showAndWait();
                return;
            }
            boolean exists = contacts.stream().anyMatch(c -> c.id.equalsIgnoreCase(found.id));
            if (!exists) {
                contacts.add(found);
                CloudSession.addContact(currentUserEmail, found.id);
                if (onBlockChanged != null) onBlockChanged.run();
            }
            showContactInfo(found);
        });
    }

    private void refreshList() {
        contactListBox.getChildren().clear();
        String q = searchField.getText() == null ? "" : searchField.getText().trim().toLowerCase();

        List<Models.Contact> filtered = contacts.stream()
            .filter(c -> !c.blocked)
            .filter(c -> q.isEmpty() || c.getFullName().toLowerCase().contains(q) || c.username.toLowerCase().contains(q))
            .collect(Collectors.toList());

        for (Models.Contact c : filtered) {
            boolean selected = c == selectedContact;
            HBox row = new HBox(12);
            row.getStyleClass().add(selected ? "list-row-selected" : "list-row");
            row.setAlignment(Pos.CENTER_LEFT);

            StackPane avatar = Icons.avatar(c.getInitials(), c.avatarColor, c.avatarPath, 40, c.online);
            Label name = new Label(c.getFullName());
            name.getStyleClass().add("row-title");
            Label status = new Label(c.online ? "online" : c.status);
            status.setStyle(c.online
                ? "-fx-font-size: 12px; -fx-text-fill: " + (darkMode ? "#27E85A;" : "#15803D;")
                : "-fx-font-size: 12px; -fx-text-fill: #8E92A4;");

            VBox info = new VBox(2, name, status);
            row.getChildren().addAll(avatar, info);
            row.setOnMouseClicked(e -> showContactInfo(c));
            contactListBox.getChildren().add(row);
        }
    }

    private BorderPane buildInfoView(Models.Contact c) {
        BorderPane pane = new BorderPane();
        pane.getStyleClass().add("grouped-bg");

        Button backBtn = new Button("Back", Icons.svg(Icons.CHEVRON_LEFT, 18, Color.web("#27E85A")));
        backBtn.getStyleClass().add("link-btn");
        backBtn.setOnAction(e -> refreshList());

        Label title = new Label("Info");
        title.getStyleClass().add("header-title");

        Button editBtn = new Button("Edit");
        editBtn.getStyleClass().add("link-btn");
        editBtn.setOnAction(e -> rightPane.getChildren().setAll(buildEditView(c)));

        Region s1 = new Region();
        Region s2 = new Region();
        HBox.setHgrow(s1, Priority.ALWAYS);
        HBox.setHgrow(s2, Priority.ALWAYS);

        HBox header = new HBox(10, backBtn, s1, title, s2, editBtn);
        header.getStyleClass().add("header-bar");
        header.setAlignment(Pos.CENTER);

        StackPane avatar = Icons.avatar(c.getInitials(), c.avatarColor, c.avatarPath, 64, false);
        Label nameLbl = new Label(c.getFullName());
        nameLbl.setStyle("-fx-font-size: 19px; -fx-font-weight: bold;");
        nameLbl.getStyleClass().add("row-title");
        Label onlineLbl = new Label(c.online ? "online" : c.status);
        onlineLbl.setStyle(c.online
            ? "-fx-font-size: 13px; -fx-text-fill: " + (darkMode ? "#27E85A;" : "#15803D;")
            : "-fx-font-size: 13px; -fx-text-fill: #8E92A4;");
        VBox nameBox = new VBox(3, nameLbl, onlineLbl);
        nameBox.setAlignment(Pos.CENTER_LEFT);

        Region pSpacer = new Region();
        HBox.setHgrow(pSpacer, Priority.ALWAYS);

        Button videoBtn = new Button();
        videoBtn.setGraphic(Icons.svg(Icons.VIDEO_CALL, 22, Color.web("#27E85A")));
        videoBtn.getStyleClass().add("icon-btn");
        videoBtn.setTooltip(new Tooltip("Video Call"));
        videoBtn.setOnAction(e -> {
            if (onStartCall != null) onStartCall.accept(c, true);
        });

        Button callBtn = new Button();
        callBtn.setGraphic(Icons.svg(Icons.CALL, 20, Color.web("#6415D5")));
        callBtn.getStyleClass().add("icon-btn");
        callBtn.setTooltip(new Tooltip("Voice Call"));
        callBtn.setOnAction(e -> {
            if (onStartCall != null) onStartCall.accept(c, false);
        });

        HBox topProfile = new HBox(16, avatar, nameBox, pSpacer, videoBtn, callBtn);
        topProfile.getStyleClass().add("card-row");
        topProfile.setAlignment(Pos.CENTER_LEFT);

        VBox detailsCard = new VBox(
            topProfile,
            detailField("Phone", c.getVisiblePhone(), null),
            detailField("Country", c.country, null),
            detailField("Bio", c.bio, null),
            detailField("Username", c.username, null)
        );
        detailsCard.getStyleClass().add("card-group");

        Button sendMsgBtn = actionLink("Send Message", () -> onSendMessage.accept(c));
        Button shareBtn = actionLink("Share Contact", () -> promptShareContact(c));
        Button secretBtn = actionLink("Start Private Chat", () -> onStartSecretChat.accept(c));

        VBox actionsCard = new VBox(sendMsgBtn, shareBtn, secretBtn);
        actionsCard.getStyleClass().add("card-group");

        HBox mediaRow = navRow("Shared Media & Links", "");
        mediaRow.setOnMouseClicked(e -> onOpenSharedMedia.accept(c));
        HBox callsRow = navRow("Call History", "");
        callsRow.setOnMouseClicked(e -> rightPane.getChildren().setAll(buildContactCallHistoryView(c)));
        HBox notifRow = navRow("Notifications", c.notificationsEnabled ? "Enabled" : "Muted");
        notifRow.setOnMouseClicked(e -> {
            c.notificationsEnabled = !c.notificationsEnabled;
            rightPane.getChildren().setAll(buildInfoView(c));
        });

        VBox prefsCard = new VBox(mediaRow, callsRow, notifRow);
        prefsCard.getStyleClass().add("card-group");

        Button blockBtn = new Button(c.blocked ? "Unblock User" : "Block User");
        blockBtn.getStyleClass().add("danger-btn");
        blockBtn.setMaxWidth(Double.MAX_VALUE);
        blockBtn.setOnAction(e -> {
            c.blocked = !c.blocked;
            if (c.blocked) CloudSession.blockUser(currentUserEmail, c.id);
            else CloudSession.unblockUser(currentUserEmail, c.id);
            refreshList();
            if (onBlockChanged != null) onBlockChanged.run();
            if (c.blocked) {
                selectedContact = null;
                showEmptyState();
            } else {
                rightPane.getChildren().setAll(buildInfoView(c));
            }
        });
        VBox blockCard = new VBox(blockBtn);
        blockCard.getStyleClass().add("card-group");

        VBox content = new VBox(16, detailsCard, actionsCard, prefsCard, blockCard);
        content.setPadding(new Insets(0, 0, 24, 0));

        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);

        pane.setTop(header);
        pane.setCenter(scroll);
        return pane;
    }

    private BorderPane buildContactCallHistoryView(Models.Contact c) {
        BorderPane pane = new BorderPane();
        pane.getStyleClass().add("grouped-bg");

        Button backBtn = new Button("Back", Icons.svg(Icons.CHEVRON_LEFT, 18, Color.web("#27E85A")));
        backBtn.getStyleClass().add("link-btn");
        backBtn.setOnAction(e -> showContactInfo(c));

        Label title = new Label("Call History");
        title.getStyleClass().add("header-title");

        Region s1 = new Region();
        Region s2 = new Region();
        HBox.setHgrow(s1, Priority.ALWAYS);
        HBox.setHgrow(s2, Priority.ALWAYS);

        Button voiceBtn = new Button();
        voiceBtn.setGraphic(Icons.svg(Icons.CALL, 18, Color.web("#6415D5")));
        voiceBtn.getStyleClass().add("icon-btn");
        voiceBtn.setTooltip(new Tooltip("Voice Call"));
        voiceBtn.setOnAction(e -> { if (onStartCall != null) onStartCall.accept(c, false); });

        Button videoBtn = new Button();
        videoBtn.setGraphic(Icons.svg(Icons.VIDEO_CALL, 20, Color.web("#27E85A")));
        videoBtn.getStyleClass().add("icon-btn");
        videoBtn.setTooltip(new Tooltip("Video Call"));
        videoBtn.setOnAction(e -> { if (onStartCall != null) onStartCall.accept(c, true); });

        HBox header = new HBox(8, backBtn, s1, title, s2, videoBtn, voiceBtn);
        header.getStyleClass().add("header-bar");
        header.setAlignment(Pos.CENTER);

        VBox listBox = new VBox(6);
        listBox.getStyleClass().add("card-group");
        listBox.setPadding(new Insets(12));

        Label loading = new Label("Loading call history...");
        loading.getStyleClass().add("row-subtitle");
        listBox.getChildren().add(loading);

        VBox wrap = new VBox(12, listBox);
        wrap.setPadding(new Insets(16));
        ScrollPane scroll = new ScrollPane(wrap);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);

        pane.setTop(header);
        pane.setCenter(scroll);

        new Thread(() -> {
            List<Models.CallRecord> calls = CloudSession.loadCallHistory(c.id);
            javafx.application.Platform.runLater(() -> {
                listBox.getChildren().clear();
                if (calls.isEmpty()) {
                    Label empty = new Label("No calls with " + c.getFullName() + " yet.");
                    empty.getStyleClass().add("row-subtitle");
                    listBox.getChildren().add(empty);
                    return;
                }
                for (int i = 0; i < calls.size(); i++) {
                    if (i > 0) listBox.getChildren().add(new Separator());
                    Models.CallRecord rec = calls.get(i);
                    boolean isVideo = "VIDEO".equals(rec.callType());
                    boolean isMissed = "MISSED".equals(rec.outcome()) || "DECLINED".equals(rec.outcome())
                        || (!rec.outgoing() && !"ANSWERED".equals(rec.outcome()));

                    javafx.scene.Node icon = Icons.svg(isVideo ? Icons.VIDEO_CALL : Icons.CALL, 18,
                        isMissed ? Color.web("#FF453A") : (isVideo ? Color.web("#27E85A") : Color.web("#6415D5")));

                    Label lbl = new Label(rec.outcomeLabel() + (isVideo ? " Video Call" : " Voice Call"));
                    lbl.getStyleClass().add("row-title");
                    lbl.setStyle(isMissed ? "-fx-text-fill: #FF453A;" : "");

                    String dur = rec.formatDuration();
                    Label timeLbl = new Label(Models.formatTime(rec.startedAtEpochMs(), false) + (dur.isEmpty() ? "" : " (" + dur + ")"));
                    timeLbl.getStyleClass().add("row-subtitle");

                    VBox textCol = new VBox(2, lbl, timeLbl);
                    HBox row = new HBox(12, icon, textCol);
                    row.setAlignment(Pos.CENTER_LEFT);
                    row.setPadding(new Insets(4, 2, 4, 2));
                    listBox.getChildren().add(row);
                }
            });
        }).start();

        return pane;
    }

    private BorderPane buildEditView(Models.Contact c) {
        BorderPane pane = new BorderPane();
        pane.getStyleClass().add("grouped-bg");

        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().add("link-btn");
        cancelBtn.setOnAction(e -> showContactInfo(c));

        Label title = new Label("Info");
        title.getStyleClass().add("header-title");

        Button doneBtn = new Button("Done");
        doneBtn.getStyleClass().add("link-btn");
        doneBtn.setStyle("-fx-font-weight: bold;");

        Region s1 = new Region();
        Region s2 = new Region();
        HBox.setHgrow(s1, Priority.ALWAYS);
        HBox.setHgrow(s2, Priority.ALWAYS);

        HBox header = new HBox(10, cancelBtn, s1, title, s2, doneBtn);
        header.getStyleClass().add("header-bar");
        header.setAlignment(Pos.CENTER);

        StackPane avatar = Icons.avatar(c.getInitials(), c.avatarColor, c.avatarPath, 64, false);
        TextField firstField = new TextField(c.firstName);
        firstField.setPromptText("First Name");
        firstField.getStyleClass().add("search-input");
        TextField lastField = new TextField(c.lastName);
        lastField.setPromptText("Last Name");
        lastField.getStyleClass().add("search-input");

        VBox nameFields = new VBox(4, firstField, new Separator(), lastField);
        HBox.setHgrow(nameFields, Priority.ALWAYS);

        HBox topRow = new HBox(16, avatar, nameFields);
        topRow.getStyleClass().add("card-row");
        topRow.setAlignment(Pos.CENTER_LEFT);

        TextField mainField = new TextField(c.mainPhone);
        mainField.getStyleClass().add("search-input");
        mainField.setStyle("-fx-font-size: 14px;");
        TextField bioField = new TextField(c.bio);
        bioField.getStyleClass().add("search-input");

        VBox mainCard = new VBox(
            topRow,
            editableField("main", mainField),
            editableField("bio", bioField)
        );
        mainCard.getStyleClass().add("card-group");

        HBox notifRow = navRow("Notifications", c.notificationsEnabled ? "Enabled" : "Muted");
        notifRow.setOnMouseClicked(e -> {
            c.notificationsEnabled = !c.notificationsEnabled;
            rightPane.getChildren().setAll(buildEditView(c));
        });
        VBox notifCard = new VBox(notifRow);
        notifCard.getStyleClass().add("card-group");

        Button deleteBtn = new Button("Delete Contact");
        deleteBtn.getStyleClass().add("danger-btn");
        deleteBtn.setMaxWidth(Double.MAX_VALUE);
        deleteBtn.setOnAction(e -> {
            contacts.remove(c);
            CloudSession.removeContact(currentUserEmail, c.id);
            selectedContact = contacts.isEmpty() ? null : contacts.get(0);
            refreshList();
            if (selectedContact != null) {
                showContactInfo(selectedContact);
            } else {
                showEmptyState();
            }
        });
        VBox deleteCard = new VBox(deleteBtn);
        deleteCard.getStyleClass().add("card-group");

        doneBtn.setOnAction(e -> {
            c.firstName = firstField.getText().trim().isEmpty() ? c.firstName : firstField.getText().trim();
            c.lastName = lastField.getText().trim();
            c.mainPhone = mainField.getText().trim();
            c.bio = bioField.getText().trim();
            showContactInfo(c);
        });

        VBox content = new VBox(16, mainCard, notifCard, deleteCard);
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);

        pane.setTop(header);
        pane.setCenter(scroll);
        return pane;
    }

    private VBox detailField(String label, String value, String colorHex) {
        Label lbl = new Label(label);
        lbl.getStyleClass().add("row-subtitle");
        lbl.setStyle("-fx-font-size: 12px;");

        Label val = new Label(value == null || value.isEmpty() ? "-" : value);
        val.setWrapText(true);
        if (colorHex != null) {
            val.setStyle("-fx-font-size: 14px; -fx-text-fill: " + colorHex + ";");
        } else {
            val.getStyleClass().add("row-title");
            val.setStyle("-fx-font-weight: normal; -fx-font-size: 14px;");
        }

        VBox box = new VBox(2, lbl, val);
        box.getStyleClass().add("card-row");
        return box;
    }

    private VBox editableField(String label, TextField tf) {
        Label lbl = new Label(label);
        lbl.getStyleClass().add("row-subtitle");
        lbl.setStyle("-fx-font-size: 12px;");
        VBox box = new VBox(2, lbl, tf);
        box.getStyleClass().add("card-row");
        return box;
    }

    private Button actionLink(String text, Runnable action) {
        Button b = new Button(text);
        b.getStyleClass().add("link-btn");
        b.setMaxWidth(Double.MAX_VALUE);
        b.setAlignment(Pos.CENTER_LEFT);
        b.setPadding(new Insets(10, 16, 10, 16));
        b.setOnAction(e -> action.run());
        return b;
    }

    private HBox navRow(String title, String trailingText) {
        Label t = new Label(title);
        t.getStyleClass().add("row-title");
        t.setStyle("-fx-font-weight: normal;");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Label tr = new Label(trailingText);
        tr.getStyleClass().add("row-subtitle");

        HBox row = new HBox(8, t, spacer, tr, Icons.svg(Icons.CHEVRON_RIGHT, 16, Color.web("#8E92A4")));
        row.getStyleClass().add("card-row-clickable");
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private void promptShareContact(Models.Contact contactToShare) {
        List<Models.Contact> recipients = contacts.stream()
            .filter(c -> !c.blocked && !c.id.equalsIgnoreCase(contactToShare.id))
            .collect(Collectors.toList());
        if (recipients.isEmpty()) {
            showToast("No other contacts available to share with.");
            return;
        }
        javafx.stage.Stage dlg = new javafx.stage.Stage();
        dlg.initModality(javafx.stage.Modality.APPLICATION_MODAL);
        if (getScene() != null && getScene().getWindow() != null) dlg.initOwner(getScene().getWindow());
        dlg.setTitle("Share Contact");
        Icons.applyStageIcon(dlg);

        Label hdr = new Label("Share " + contactToShare.getDisplayName() + " with:");
        hdr.getStyleClass().add("row-title");

        ListView<Models.Contact> listView = new ListView<>();
        listView.getItems().addAll(recipients);
        listView.getSelectionModel().selectFirst();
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
                }
            }
        });

        Button confirmSendBtn = Icons.sendIconButton("Share Contact", () -> {
            Models.Contact recipient = listView.getSelectionModel().getSelectedItem();
            if (recipient == null) return;
            dlg.close();
            if (onShareContact != null) {
                onShareContact.accept(contactToShare, recipient);
            }
        });
        Button cancelBtn = new Button("Cancel");
        cancelBtn.getStyleClass().add("secondary-btn");
        cancelBtn.setOnAction(e -> dlg.close());

        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        HBox footer = new HBox(10, confirmSendBtn, sp, cancelBtn);
        footer.setAlignment(Pos.CENTER_LEFT);

        VBox content = new VBox(12, hdr, listView, footer);
        content.getStyleClass().add("grouped-bg");
        content.setPadding(new Insets(16));

        javafx.scene.Scene scene = new javafx.scene.Scene(content, 380, 340);
        ThemeHelper.styleScene(scene, darkMode);
        dlg.setScene(scene);
        dlg.showAndWait();
    }

    private void showToast(String msg) {
        Alert a = new Alert(Alert.AlertType.INFORMATION, msg, ButtonType.OK);
        a.setHeaderText(null);
        ThemeHelper.styleDialog(a, darkMode);
        a.showAndWait();
    }
}
