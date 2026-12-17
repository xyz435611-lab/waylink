package chatapp;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;

import java.util.function.Consumer;

public final class SettingsView extends BorderPane {

    private final Models.UserProfile currentUser;
    private final Consumer<Boolean> onToggleDarkMode;
    private final Consumer<Boolean> onToggle24Hour;
    private final Consumer<String> onUnblockUser;
    private final Runnable onOpenProfile;
    private boolean darkMode;
    private boolean use24Hour;

    private final StackPane rightPane = new StackPane();
    private final TextField searchField = new TextField();

    public SettingsView(Models.UserProfile currentUser, boolean initialDarkMode, boolean initial24Hour,
                        Consumer<Boolean> onToggleDarkMode, Consumer<Boolean> onToggle24Hour,
                        Consumer<String> onUnblockUser, Runnable onOpenProfile) {
        this.currentUser = currentUser;
        this.darkMode = initialDarkMode;
        this.use24Hour = initial24Hour;
        this.onToggleDarkMode = onToggleDarkMode;
        this.onToggle24Hour = onToggle24Hour;
        this.onUnblockUser = onUnblockUser;
        this.onOpenProfile = onOpenProfile;

        setLeft(buildSidebar());
        setCenter(rightPane);

        showAppearanceDetail();
    }

    private VBox buildSidebar() {
        VBox sidebar = new VBox();
        sidebar.getStyleClass().addAll("sidebar", "grouped-bg");
        sidebar.setPrefWidth(330);
        sidebar.setMinWidth(290);

        Label title = new Label("Settings");
        title.getStyleClass().add("header-title");
        Region s1 = new Region();
        HBox.setHgrow(s1, Priority.ALWAYS);

        Button editBtn = new Button("Edit");
        editBtn.getStyleClass().add("link-btn");
        editBtn.setOnAction(e -> onOpenProfile.run());

        HBox header = new HBox(8, s1, title, new Region(), editBtn);
        HBox.setHgrow(header.getChildren().get(2), Priority.ALWAYS);
        header.getStyleClass().add("header-bar");
        header.setAlignment(Pos.CENTER);

        searchField.setPromptText("Search");
        searchField.getStyleClass().add("search-input");
        HBox.setHgrow(searchField, Priority.ALWAYS);

        HBox searchBox = new HBox(8, Icons.svg(Icons.SEARCH, 16, Color.web("#8E92A4")), searchField);
        searchBox.getStyleClass().add("search-box");
        searchBox.setAlignment(Pos.CENTER_LEFT);
        VBox searchWrap = new VBox(searchBox);
        searchWrap.setPadding(new Insets(8, 12, 8, 12));

        // User Profile Card
        StackPane avatar = Icons.avatar(currentUser.getInitials(), currentUser.avatarColor, currentUser.avatarPath, 54, true);
        Label nameLbl = new Label(currentUser.getFullName());
        nameLbl.getStyleClass().add("row-title");
        nameLbl.setStyle("-fx-font-size: 16px;");
        Label phoneLbl = new Label(currentUser.phone);
        phoneLbl.getStyleClass().add("row-subtitle");
        Label userLbl = new Label(currentUser.username);
        userLbl.getStyleClass().add("row-subtitle");
        VBox userCol = new VBox(2, nameLbl, phoneLbl, userLbl);
        Region pSpacer = new Region();
        HBox.setHgrow(pSpacer, Priority.ALWAYS);

        HBox profileCard = new HBox(14, avatar, userCol, pSpacer, Icons.svg(Icons.CHEVRON_RIGHT, 16, Color.web("#8E92A4")));
        profileCard.getStyleClass().add("card-row-clickable");
        profileCard.setAlignment(Pos.CENTER_LEFT);
        profileCard.setOnMouseClicked(e -> onOpenProfile.run());
        VBox profileGroup = new VBox(profileCard);
        profileGroup.getStyleClass().add("card-group");

        // Feature Group
        record SettingItem(String keywords, HBox row) {}
        java.util.List<SettingItem> featureItems = java.util.List.of(
            new SettingItem("saved messages notes files", settingRow(Icons.settingsBadgeIcon(Icons.BOOKMARK, Color.web("#6415D5")), "Saved Messages", null,
                () -> showSimpleDetail("Saved Messages", "Forward messages or store personal notes and files here."))),
            new SettingItem("recent calls voice video", settingRow(Icons.settingsBadgeIcon(Icons.CALL, Color.web("#27E85A")), "Recent Calls", null,
                () -> showSimpleDetail("Recent Calls", "Your recent voice and video calls appear here."))),
            new SettingItem("stickers packs", settingRow(Icons.settingsBadgeIcon(Icons.STICKER, Color.web("#6415D5")), "Stickers", "15",
                () -> showSimpleDetail("Stickers", "15 sticker packs installed and synced across devices.")))
        );

        // Preferences Group
        java.util.List<SettingItem> prefItems = java.util.List.of(
            new SettingItem("notifications sounds alerts", settingRow(Icons.settingsBadgeIcon(Icons.BELL, Color.web("#FF453A")), "Notifications and Sounds", null,
                this::showNotificationsDetail)),
            new SettingItem("privacy security 2-step verification phone online", settingRow(Icons.settingsBadgeIcon(Icons.LOCK, Color.web("#6415D5")), "Privacy and Security", null,
                this::showPrivacyDetail)),
            new SettingItem("blocked users unblock block", settingRow(Icons.settingsBadgeIcon(Icons.BLOCK, Color.web("#FF453A")), "Blocked Users", null,
                this::showBlockedUsersDetail)),
            new SettingItem("data storage media cache", settingRow(Icons.settingsBadgeIcon(Icons.STORAGE, Color.web("#27E85A")), "Data and Storage", null,
                () -> showSimpleDetail("Data and Storage", "Auto-download media: Wi-Fi & Cellular"))),
            new SettingItem("appearance dark mode light theme time format 24-hour 12-hour clock", settingRow(Icons.settingsBadgeIcon(Icons.BRUSH, Color.web("#6415D5")), "Appearance & Time Format", null,
                this::showAppearanceDetail))
        );

        VBox featureGroup = new VBox();
        featureGroup.getStyleClass().add("card-group");
        VBox prefsGroup = new VBox();
        prefsGroup.getStyleClass().add("card-group");

        VBox settingsGroupsBox = new VBox(16);
        settingsGroupsBox.setPadding(new Insets(0, 0, 20, 0));

        Runnable applyFilter = () -> {
            String q = searchField.getText() == null ? "" : searchField.getText().trim().toLowerCase();
            settingsGroupsBox.getChildren().clear();

            boolean showProfile = q.isEmpty()
                || currentUser.getFullName().toLowerCase().contains(q)
                || currentUser.username.toLowerCase().contains(q)
                || currentUser.phone.toLowerCase().contains(q)
                || "profile account edit".contains(q);
            if (showProfile) {
                settingsGroupsBox.getChildren().add(profileGroup);
            }

            featureGroup.getChildren().clear();
            for (SettingItem item : featureItems) {
                if (q.isEmpty() || item.keywords().contains(q)) {
                    featureGroup.getChildren().add(item.row());
                }
            }
            if (!featureGroup.getChildren().isEmpty()) {
                settingsGroupsBox.getChildren().add(featureGroup);
            }

            prefsGroup.getChildren().clear();
            for (SettingItem item : prefItems) {
                if (q.isEmpty() || item.keywords().contains(q)) {
                    prefsGroup.getChildren().add(item.row());
                }
            }
            if (!prefsGroup.getChildren().isEmpty()) {
                settingsGroupsBox.getChildren().add(prefsGroup);
            }

            if (settingsGroupsBox.getChildren().isEmpty()) {
                Label noRes = new Label("No matching settings found.");
                noRes.getStyleClass().add("row-subtitle");
                noRes.setPadding(new Insets(20));
                settingsGroupsBox.getChildren().add(noRes);
            }
        };

        searchField.textProperty().addListener((obs, o, n) -> applyFilter.run());
        applyFilter.run();

        ScrollPane scroll = new ScrollPane(settingsGroupsBox);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        sidebar.getChildren().addAll(header, searchWrap, scroll);
        return sidebar;
    }

    private HBox settingRow(Node icon, String title, String badgeText, Runnable onClick) {
        Label lbl = new Label(title);
        lbl.getStyleClass().add("row-title");
        lbl.setStyle("-fx-font-weight: normal;");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox row = new HBox(14, icon, lbl, spacer);
        if (badgeText != null) {
            Label badge = new Label(badgeText);
            badge.setStyle("-fx-background-color: #6415D5; -fx-text-fill: #FFFFFF; -fx-font-size: 11px; -fx-font-weight: bold; -fx-background-radius: 10; -fx-padding: 1 7 1 7;");
            row.getChildren().add(badge);
        }
        row.getChildren().add(Icons.svg(Icons.CHEVRON_RIGHT, 16, Color.web("#8E92A4")));
        row.getStyleClass().add("card-row-clickable");
        row.setAlignment(Pos.CENTER_LEFT);
        row.setOnMouseClicked(e -> onClick.run());
        return row;
    }

    private void showAppearanceDetail() {
        VBox card = new VBox(16);
        card.setPadding(new Insets(24));
        card.setMaxWidth(480);

        Label title = new Label("Appearance & Time Format");
        title.getStyleClass().add("header-title");
        title.setStyle("-fx-font-size: 20px;");

        Label desc = new Label("Customize your Waylink theme and message clock format.");
        desc.getStyleClass().add("row-subtitle");
        desc.setWrapText(true);

        ToggleSwitch darkToggle = new ToggleSwitch("Dark Mode (Waylink Default)", darkMode);
        darkToggle.setOnToggle(val -> {
            darkMode = val;
            onToggleDarkMode.accept(darkMode);
            showAppearanceDetail();
        });

        ToggleSwitch timeToggle = new ToggleSwitch("24-Hour Time Format", use24Hour);
        timeToggle.setOnToggle(val -> {
            use24Hour = val;
            onToggle24Hour.accept(use24Hour);
        });

        VBox appearanceGroup = new VBox(12, darkToggle, new Separator(), timeToggle);
        appearanceGroup.getStyleClass().add("card-group");
        appearanceGroup.setPadding(new Insets(14, 16, 14, 16));

        card.getChildren().addAll(title, desc, appearanceGroup);
        setRightCard(card);
    }

    private void showNotificationsDetail() {
        VBox card = new VBox(14);
        card.setPadding(new Insets(24));
        card.setMaxWidth(480);

        Label title = new Label("Notifications and Sounds");
        title.getStyleClass().add("header-title");
        title.setStyle("-fx-font-size: 20px;");

        ToggleSwitch msgNotif = new ToggleSwitch("Message Notifications", true);
        ToggleSwitch preview = new ToggleSwitch("Show Message Preview", true);
        ToggleSwitch sound = new ToggleSwitch("In-App Sounds", true);

        VBox group = new VBox(12, msgNotif, preview, sound);
        group.getStyleClass().add("card-group");
        group.setPadding(new Insets(16));

        card.getChildren().addAll(title, group);
        setRightCard(card);
    }

    private void showPrivacyDetail() {
        VBox card = new VBox(14);
        card.setPadding(new Insets(24));
        card.setMaxWidth(480);

        Label title = new Label("Privacy and Security");
        title.getStyleClass().add("header-title");
        title.setStyle("-fx-font-size: 20px;");

        ToggleSwitch twoFaToggle = new ToggleSwitch("2-Step Verification (Email Code on Login)", currentUser.twoFactorEnabled);
        twoFaToggle.setOnToggle(val -> {
            currentUser.twoFactorEnabled = val;
            CloudSession.updatePrivacy(currentUser.email, currentUser.twoFactorEnabled, currentUser.hidePhone);
        });

        ToggleSwitch hidePhoneToggle = new ToggleSwitch("Hide Phone Number from Other Users", currentUser.hidePhone);
        hidePhoneToggle.setOnToggle(val -> {
            currentUser.hidePhone = val;
            CloudSession.updatePrivacy(currentUser.email, currentUser.twoFactorEnabled, currentUser.hidePhone);
        });

        ToggleSwitch lastSeen = new ToggleSwitch("Share Last Seen & Online Status", true);

        VBox group = new VBox(14, twoFaToggle, hidePhoneToggle, lastSeen);
        group.getStyleClass().add("card-group");
        group.setPadding(new Insets(16));

        card.getChildren().addAll(title, group);
        setRightCard(card);
    }

    private void showBlockedUsersDetail() {
        VBox card = new VBox(14);
        card.setPadding(new Insets(24));
        card.setMaxWidth(480);

        Label title = new Label("Blocked Users");
        title.getStyleClass().add("header-title");
        title.setStyle("-fx-font-size: 20px;");

        VBox listBox = new VBox(8);
        listBox.getStyleClass().add("card-group");
        listBox.setPadding(new Insets(12));

        java.util.List<Models.Contact> blocked = CloudSession.loadBlocked(currentUser.email);
        if (blocked.isEmpty()) {
            Label empty = new Label("You have not blocked any users.");
            empty.getStyleClass().add("row-subtitle");
            listBox.getChildren().add(empty);
        } else {
            for (Models.Contact b : blocked) {
                Label name = new Label(b.getFullName() + " (" + b.username + ")");
                name.getStyleClass().add("row-title");
                Region sp = new Region();
                HBox.setHgrow(sp, Priority.ALWAYS);
                Button unblockBtn = new Button("Unblock");
                unblockBtn.getStyleClass().add("secondary-btn");
                HBox row = new HBox(10, Icons.avatar(b.getInitials(), b.avatarColor, b.avatarPath, 34, false), name, sp, unblockBtn);
                row.setAlignment(Pos.CENTER_LEFT);
                unblockBtn.setOnAction(e -> {
                    CloudSession.unblockUser(currentUser.email, b.id);
                    if (onUnblockUser != null) onUnblockUser.accept(b.id);
                    showBlockedUsersDetail();
                });
                listBox.getChildren().add(row);
            }
        }

        card.getChildren().addAll(title, listBox);
        setRightCard(card);
    }

    private void showSimpleDetail(String heading, String bodyText) {
        VBox card = new VBox(12);
        card.setPadding(new Insets(24));
        card.setMaxWidth(480);

        Label title = new Label(heading);
        title.getStyleClass().add("header-title");
        title.setStyle("-fx-font-size: 20px;");

        Label body = new Label(bodyText);
        body.getStyleClass().add("row-subtitle");
        body.setWrapText(true);

        card.getChildren().addAll(title, body);
        setRightCard(card);
    }

    private void setRightCard(VBox card) {
        ScrollPane scroll = new ScrollPane(card);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("grouped-bg");
        rightPane.getChildren().setAll(scroll);
    }
}
