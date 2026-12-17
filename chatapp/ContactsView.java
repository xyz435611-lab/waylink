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
    private final Runnable onBlockChanged;
    private boolean darkMode = true;

    private final VBox contactListBox = new VBox();
    private final TextField searchField = new TextField();
    private final StackPane rightPane = new StackPane();
    private Models.Contact selectedContact;

    public ContactsView(String currentUserEmail, List<Models.Contact> contacts,
                        Consumer<Models.Contact> onSendMessage,
                        Consumer<Models.Contact> onStartSecretChat,
                        Consumer<Models.Contact> onOpenSharedMedia,
                        Runnable onBlockChanged) {
        this.currentUserEmail = currentUserEmail;
        this.contacts = contacts;
        this.onSendMessage = onSendMessage;
        this.onStartSecretChat = onStartSecretChat;
        this.onOpenSharedMedia = onOpenSharedMedia;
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
            status.setStyle(c.online ? "-fx-font-size: 12px; -fx-text-fill: #27E85A;" : "-fx-font-size: 12px; -fx-text-fill: #8E92A4;");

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
        onlineLbl.setStyle(c.online ? "-fx-font-size: 13px; -fx-text-fill: #27E85A;" : "-fx-font-size: 13px; -fx-text-fill: #8E92A4;");
        VBox nameBox = new VBox(3, nameLbl, onlineLbl);
        nameBox.setAlignment(Pos.CENTER_LEFT);

        Region pSpacer = new Region();
        HBox.setHgrow(pSpacer, Priority.ALWAYS);

        Button videoBtn = new Button();
        videoBtn.setGraphic(Icons.svg(Icons.VIDEO_CALL, 22, Color.web("#27E85A")));
        videoBtn.getStyleClass().add("icon-btn");
        videoBtn.setOnAction(e -> {
            Alert a = new Alert(Alert.AlertType.INFORMATION, "Starting video call with " + c.getVisiblePhone(), ButtonType.OK);
            a.setHeaderText(c.getFullName());
            ThemeHelper.styleDialog(a, darkMode);
            a.showAndWait();
        });

        Button callBtn = new Button();
        callBtn.setGraphic(Icons.svg(Icons.CALL, 20, Color.web("#6415D5")));
        callBtn.getStyleClass().add("icon-btn");
        callBtn.setOnAction(e -> {
            Alert a = new Alert(Alert.AlertType.INFORMATION, "Calling " + c.getVisiblePhone(), ButtonType.OK);
            a.setHeaderText(c.getFullName());
            ThemeHelper.styleDialog(a, darkMode);
            a.showAndWait();
        });

        HBox topProfile = new HBox(16, avatar, nameBox, pSpacer, videoBtn, callBtn);
        topProfile.getStyleClass().add("card-row");
        topProfile.setAlignment(Pos.CENTER_LEFT);

        VBox detailsCard = new VBox(
            topProfile,
            detailField("Contact", c.getVisiblePhone(), "#27E85A"),
            detailField("country", c.country, "#6415D5"),
            detailField("bio", c.bio, null),
            detailField("username", c.username, "#27E85A")
        );
        detailsCard.getStyleClass().add("card-group");

        Button sendMsgBtn = actionLink("Send Message", () -> onSendMessage.accept(c));
        Button shareBtn = actionLink("Share Contact", () -> showToast("Shared contact " + c.getFullName()));
        Button secretBtn = actionLink("Start Secret Chat", () -> onStartSecretChat.accept(c));

        VBox actionsCard = new VBox(sendMsgBtn, shareBtn, secretBtn);
        actionsCard.getStyleClass().add("card-group");

        HBox mediaRow = navRow("Shared Media & Links", "");
        mediaRow.setOnMouseClicked(e -> onOpenSharedMedia.accept(c));
        HBox notifRow = navRow("Notifications", c.notificationsEnabled ? "Enabled" : "Muted");
        notifRow.setOnMouseClicked(e -> {
            c.notificationsEnabled = !c.notificationsEnabled;
            rightPane.getChildren().setAll(buildInfoView(c));
        });

        VBox prefsCard = new VBox(mediaRow, notifRow);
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
        mainField.setStyle("-fx-background-color: transparent; -fx-text-fill: #27E85A; -fx-font-size: 14px;");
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

    private void showToast(String msg) {
        Alert a = new Alert(Alert.AlertType.INFORMATION, msg, ButtonType.OK);
        a.setHeaderText(null);
        ThemeHelper.styleDialog(a, darkMode);
        a.showAndWait();
    }
}
