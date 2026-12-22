package chatapp;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public final class SettingsView extends BorderPane {

    private static final DateTimeFormatter SESSION_TIME_FMT =
        DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a").withZone(ZoneId.systemDefault());

    private final Models.UserProfile currentUser;
    private final Consumer<Boolean> onToggleDarkMode;
    private final Consumer<Boolean> onToggle24Hour;
    private final Consumer<String> onUnblockUser;
    private final Runnable onOpenProfile;
    private final Runnable onSessionInvalidated;
    private java.util.function.BiConsumer<Models.Contact, Boolean> onStartCall;
    private boolean darkMode;
    private boolean use24Hour;

    private final StackPane rightPane = new StackPane();
    private final TextField searchField = new TextField();

    public SettingsView(Models.UserProfile currentUser, boolean initialDarkMode, boolean initial24Hour,
                        Consumer<Boolean> onToggleDarkMode, Consumer<Boolean> onToggle24Hour,
                        Consumer<String> onUnblockUser, Runnable onOpenProfile,
                        Runnable onSessionInvalidated) {
        this.currentUser = currentUser;
        this.darkMode = initialDarkMode;
        this.use24Hour = initial24Hour;
        this.onToggleDarkMode = onToggleDarkMode;
        this.onToggle24Hour = onToggle24Hour;
        this.onUnblockUser = onUnblockUser;
        this.onOpenProfile = onOpenProfile;
        this.onSessionInvalidated = onSessionInvalidated;

        setLeft(buildSidebar());
        setCenter(rightPane);

        showAppearanceDetail();
    }

    public void setOnStartCall(java.util.function.BiConsumer<Models.Contact, Boolean> onStartCall) {
        this.onStartCall = onStartCall;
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
            new SettingItem("recent calls voice video history", settingRow(Icons.settingsBadgeIcon(Icons.CALL, Color.web("#27E85A")), "Recent Calls", null,
                this::showRecentCallsDetail)),
            new SettingItem("stickers packs", settingRow(Icons.settingsBadgeIcon(Icons.STICKER, Color.web("#6415D5")), "Stickers", null,
                () -> showSimpleDetail("Stickers", "Sticker packs sync across your Waylink devices.")))
        );

        // Preferences Group
        java.util.List<SettingItem> prefItems = java.util.List.of(
            new SettingItem("notifications sounds alerts", settingRow(Icons.settingsBadgeIcon(Icons.BELL, Color.web("#FF453A")), "Notifications and Sounds", null,
                this::showNotificationsDetail)),
            new SettingItem("privacy security 2-step verification phone online secret chat timer auto-delete expire", settingRow(Icons.settingsBadgeIcon(Icons.LOCK, Color.web("#6415D5")), "Privacy and Security", null,
                this::showPrivacyDetail)),
            new SettingItem("devices sessions active login terminate revoke ttl expiration auto-expire jwt", settingRow(Icons.settingsBadgeIcon(Icons.DEVICES, Color.web("#27E85A")), "Devices", null,
                this::showDevicesDetail)),
            new SettingItem("blocked users unblock block", settingRow(Icons.settingsBadgeIcon(Icons.BLOCK, Color.web("#FF453A")), "Blocked Users", null,
                this::showBlockedUsersDetail)),
            new SettingItem("data storage media cache folder path drive audio video photos documents others", settingRow(Icons.settingsBadgeIcon(Icons.STORAGE, Color.web("#27E85A")), "Data and Storage", null,
                this::showDataAndStorageDetail)),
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
            badge.getStyleClass().add("unread-badge");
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

        // Secret Chat Auto-Delete Timer (default 5 min)
        Label timerTitle = new Label("Secret Chat Timer");
        timerTitle.getStyleClass().add("row-title");
        Label timerHint = new Label("Auto-delete secret chat messages from the database after:");
        timerHint.getStyleClass().add("row-subtitle");
        timerHint.setWrapText(true);

        record TimerOption(String label, int seconds) {
            @Override public String toString() { return label; }
        }
        java.util.List<TimerOption> timerOptions = java.util.List.of(
            new TimerOption("5 min", 300),
            new TimerOption("10 min", 600),
            new TimerOption("30 min", 1800),
            new TimerOption("3 hours", 10800),
            new TimerOption("6 hours", 21600),
            new TimerOption("1 day", 86400)
        );
        ComboBox<TimerOption> secretTimerBox = new ComboBox<>();
        secretTimerBox.getItems().addAll(timerOptions);
        secretTimerBox.setMaxWidth(Double.MAX_VALUE);
        TimerOption initialOpt = timerOptions.stream()
            .filter(o -> o.seconds() == currentUser.secretChatTtlSec)
            .findFirst().orElse(timerOptions.get(0));
        secretTimerBox.setValue(initialOpt);

        Label timerStatusLbl = new Label("");
        timerStatusLbl.setStyle("-fx-text-fill: #27E85A; -fx-font-size: 12px;");

        final boolean[] loadingTimer = {true};
        new Thread(() -> {
            int persistedSec = CloudSession.getSecretChatTimerSeconds();
            currentUser.secretChatTtlSec = persistedSec;
            Platform.runLater(() -> {
                TimerOption match = timerOptions.stream()
                    .filter(o -> o.seconds() == persistedSec)
                    .findFirst().orElse(timerOptions.get(0));
                secretTimerBox.setValue(match);
                loadingTimer[0] = false;
            });
        }).start();

        secretTimerBox.setOnAction(e -> {
            if (loadingTimer[0]) return;
            TimerOption sel = secretTimerBox.getValue();
            if (sel == null) return;
            currentUser.secretChatTtlSec = sel.seconds();
            CloudSession.setSecretChatTimerSeconds(sel.seconds());
            timerStatusLbl.setText("Saved: Secret messages auto-delete after " + sel.label());
        });

        VBox secretTimerSection = new VBox(6, timerTitle, timerHint, secretTimerBox, timerStatusLbl);

        VBox group = new VBox(14, twoFaToggle, hidePhoneToggle, lastSeen, new Separator(), secretTimerSection);
        group.getStyleClass().add("card-group");
        group.setPadding(new Insets(16));

        card.getChildren().addAll(title, group);
        setRightCard(card);
    }

    private void showDevicesDetail() {
        VBox card = new VBox(16);
        card.setPadding(new Insets(24));
        card.setMaxWidth(540);

        Label title = new Label("Devices & Active Sessions");
        title.getStyleClass().add("header-title");
        title.setStyle("-fx-font-size: 20px;");

        // Configurable Session TTL Card
        Label ttlHdr = new Label("SESSION EXPIRATION");
        ttlHdr.getStyleClass().add("section-header");

        Label ttlLbl = new Label("Session Expiration Period");
        ttlLbl.getStyleClass().add("row-title");
        ttlLbl.setStyle("-fx-font-weight: normal;");

        ComboBox<String> ttlBox = new ComboBox<>();
        ttlBox.getItems().addAll("1 Day", "7 Days", "14 Days", "30 Days (Default)", "90 Days");
        SessionStore.SavedSession localSess = SessionStore.getSavedAccount(currentUser.email);
        int initialTtl = localSess != null ? localSess.ttlDays() : 30;
        ttlBox.getSelectionModel().select(ttlOptionForDays(initialTtl));

        Region ttlSpacer = new Region();
        HBox.setHgrow(ttlSpacer, Priority.ALWAYS);

        HBox ttlRow = new HBox(12, ttlLbl, ttlSpacer, ttlBox);
        ttlRow.setAlignment(Pos.CENTER_LEFT);

        Label statusMsg = new Label();
        statusMsg.setWrapText(true);
        statusMsg.setVisible(false);
        statusMsg.setManaged(false);

        VBox ttlGroup = new VBox(10, ttlRow, statusMsg);
        ttlGroup.getStyleClass().add("card-group");
        ttlGroup.setPadding(new Insets(14, 16, 14, 16));

        // This Device & Other Active Sessions Containers
        Label thisDeviceHdr = new Label("THIS DEVICE");
        thisDeviceHdr.getStyleClass().add("section-header");

        VBox thisDeviceGroup = new VBox(10);
        thisDeviceGroup.getStyleClass().add("card-group");
        thisDeviceGroup.setPadding(new Insets(14, 16, 14, 16));

        Label loadingLbl = new Label("Loading active sessions...");
        loadingLbl.getStyleClass().add("row-subtitle");
        thisDeviceGroup.getChildren().add(loadingLbl);

        Label otherHdr = new Label("ACTIVE SESSIONS");
        otherHdr.getStyleClass().add("section-header");

        VBox otherSessionsGroup = new VBox(10);
        otherSessionsGroup.getStyleClass().add("card-group");
        otherSessionsGroup.setPadding(new Insets(14, 16, 14, 16));

        final boolean[] suppressTtlEvent = {false};

        Runnable reloadSessions = () -> new Thread(() -> {
            try {
                CloudSession.SessionsListResult result = CloudSession.listSessions(currentUser.email);
                Platform.runLater(() -> {
                    suppressTtlEvent[0] = true;
                    try {
                        ttlBox.getSelectionModel().select(ttlOptionForDays(result.ttlDays()));
                    } finally {
                        suppressTtlEvent[0] = false;
                    }
                    renderDeviceSessions(result.sessions(), thisDeviceGroup, otherSessionsGroup, statusMsg);
                });
            } catch (IllegalStateException ex) {
                if ("SESSION_EXPIRED".equals(ex.getMessage()) && onSessionInvalidated != null) {
                    Platform.runLater(onSessionInvalidated);
                }
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    thisDeviceGroup.getChildren().clear();
                    if (localSess != null) {
                        thisDeviceGroup.getChildren().add(buildDeviceRow(
                            new Models.DeviceSession(
                                parseLongOrZero(localSess.sid()),
                                localSess.deviceId(),
                                SessionStore.getDeviceName(),
                                localSess.lastIp(),
                                "",
                                localSess.lastLoginMs(),
                                System.currentTimeMillis(),
                                localSess.sessionExpiresAtMs(),
                                true
                            ),
                            true,
                            null
                        ));
                    } else {
                        Label err = new Label("Unable to load sessions right now.");
                        err.getStyleClass().add("row-subtitle");
                        thisDeviceGroup.getChildren().add(err);
                    }
                    otherSessionsGroup.getChildren().clear();
                    Label offlineNote = new Label("Connect to Waylink Cloud to view or terminate remote devices.");
                    offlineNote.getStyleClass().add("row-subtitle");
                    offlineNote.setWrapText(true);
                    otherSessionsGroup.getChildren().add(offlineNote);
                });
            }
        }).start();

        ttlBox.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (suppressTtlEvent[0] || newVal == null) return;
            int days = parseDaysFromOption(newVal);
            ttlBox.setDisable(true);
            new Thread(() -> {
                try {
                    CloudSession.setSessionTtl(currentUser.email, days);
                    Platform.runLater(() -> {
                        ttlBox.setDisable(false);
                        statusMsg.setText("Session TTL updated to " + days + (days == 1 ? " day." : " days."));
                        statusMsg.setStyle("-fx-font-size: 12px; -fx-text-fill: " + (darkMode ? "#27E85A;" : "#16A34A;"));
                        statusMsg.setVisible(true);
                        statusMsg.setManaged(true);
                        reloadSessions.run();
                    });
                } catch (IllegalStateException ex) {
                    if ("SESSION_EXPIRED".equals(ex.getMessage()) && onSessionInvalidated != null) {
                        Platform.runLater(onSessionInvalidated);
                    }
                } catch (Exception ex) {
                    Platform.runLater(() -> {
                        ttlBox.setDisable(false);
                        statusMsg.setText("Failed to update TTL. Please check your connection.");
                        statusMsg.setStyle("-fx-font-size: 12px; -fx-text-fill: #FF453A;");
                        statusMsg.setVisible(true);
                        statusMsg.setManaged(true);
                    });
                }
            }).start();
        });

        card.getChildren().addAll(
            title,
            ttlHdr, ttlGroup,
            thisDeviceHdr, thisDeviceGroup,
            otherHdr, otherSessionsGroup
        );
        setRightCard(card);
        reloadSessions.run();
    }

    private void renderDeviceSessions(List<Models.DeviceSession> sessions,
                                      VBox thisDeviceGroup,
                                      VBox otherSessionsGroup,
                                      Label statusMsg) {
        thisDeviceGroup.getChildren().clear();
        otherSessionsGroup.getChildren().clear();

        Models.DeviceSession current = null;
        List<Models.DeviceSession> others = new ArrayList<>();
        for (Models.DeviceSession s : sessions) {
            if (s.currentDevice() && current == null) {
                current = s;
            } else {
                others.add(s);
            }
        }

        if (current != null) {
            thisDeviceGroup.getChildren().add(buildDeviceRow(current, true, null));
        } else {
            Label none = new Label("Current device session active.");
            none.getStyleClass().add("row-subtitle");
            thisDeviceGroup.getChildren().add(none);
        }

        if (others.isEmpty()) {
            Label empty = new Label("No other active devices.");
            empty.getStyleClass().add("row-subtitle");
            empty.setWrapText(true);
            otherSessionsGroup.getChildren().add(empty);
        } else {
            Button terminateAllBtn = new Button("Terminate All Other Sessions (" + others.size() + ")");
            terminateAllBtn.getStyleClass().add("danger-btn");
            terminateAllBtn.setMaxWidth(Double.MAX_VALUE);
            terminateAllBtn.setOnAction(e -> {
                terminateAllBtn.setDisable(true);
                new Thread(() -> {
                    try {
                        int count = CloudSession.revokeOtherSessions(currentUser.email);
                        Platform.runLater(() -> {
                            statusMsg.setText("Terminated " + count + " other active session" + (count == 1 ? "." : "s."));
                            statusMsg.setStyle("-fx-font-size: 12px; -fx-text-fill: " + (darkMode ? "#27E85A;" : "#16A34A;"));
                            statusMsg.setVisible(true);
                            statusMsg.setManaged(true);
                            showDevicesDetail();
                        });
                    } catch (IllegalStateException ex) {
                        if ("SESSION_EXPIRED".equals(ex.getMessage()) && onSessionInvalidated != null) {
                            Platform.runLater(onSessionInvalidated);
                        }
                    } catch (Exception ex) {
                        Platform.runLater(() -> terminateAllBtn.setDisable(false));
                    }
                }).start();
            });
            otherSessionsGroup.getChildren().add(terminateAllBtn);

            for (Models.DeviceSession other : others) {
                otherSessionsGroup.getChildren().add(new Separator());
                Button termBtn = new Button("Terminate");
                termBtn.getStyleClass().add("danger-btn");
                termBtn.setOnAction(e -> {
                    termBtn.setDisable(true);
                    new Thread(() -> {
                        try {
                            CloudSession.revokeSession(currentUser.email, other.sessionId());
                            Platform.runLater(this::showDevicesDetail);
                        } catch (IllegalStateException ex) {
                            if ("SESSION_EXPIRED".equals(ex.getMessage()) && onSessionInvalidated != null) {
                                Platform.runLater(onSessionInvalidated);
                            }
                        } catch (Exception ex) {
                            Platform.runLater(() -> termBtn.setDisable(false));
                        }
                    }).start();
                });
                otherSessionsGroup.getChildren().add(buildDeviceRow(other, false, termBtn));
            }
        }
    }

    private HBox buildDeviceRow(Models.DeviceSession s, boolean isCurrent, Button actionBtn) {
        Node badge = Icons.settingsBadgeIcon(Icons.DEVICES, isCurrent ? Color.web("#27E85A") : Color.web("#6415D5"));

        String devTitle = (s.deviceName() == null || s.deviceName().isBlank()) ? "Waylink Desktop" : s.deviceName();
        Label nameLbl = new Label(devTitle);
        nameLbl.getStyleClass().add("row-title");

        String rawIp = (s.ipAddress() == null || s.ipAddress().isBlank()) ? "" : s.ipAddress().trim();
        String rawLoc = (s.location() == null || s.location().isBlank()) ? "" : s.location().trim();
        String activePart = isCurrent ? "Online now" : ("Last active " + formatEpoch(s.lastActiveEpochMs()));

        boolean needsLookup = rawLoc.isEmpty() || (isCurrent && isPrivateOrEmptyIp(rawIp));
        String initialIpLocText = (isCurrent && isPrivateOrEmptyIp(rawIp))
            ? "Detecting public IP & location..."
            : formatIpLocationText(rawIp, rawLoc);
        Label ipLocLbl = new Label(initialIpLocText);
        ipLocLbl.getStyleClass().add("row-subtitle");
        ipLocLbl.setStyle("-fx-font-size: 12px;");
        ipLocLbl.setWrapText(true);

        Label statusLbl = new Label(activePart);
        statusLbl.getStyleClass().add("row-subtitle");
        statusLbl.setStyle(isCurrent
            ? ("-fx-font-size: 12px; -fx-text-fill: " + (darkMode ? "#27E85A;" : "#15803D;"))
            : "-fx-font-size: 12px;");

        Label expLbl = new Label("Expires " + formatEpoch(s.expiresAtEpochMs()));
        expLbl.getStyleClass().add("row-subtitle");
        expLbl.setStyle("-fx-font-size: 11px;");

        if (needsLookup) {
            resolveIpAndLocationAsync(rawIp, isCurrent, (resolvedIp, resolvedLoc) ->
                Platform.runLater(() -> ipLocLbl.setText(formatIpLocationText(
                    (resolvedIp != null && !resolvedIp.isBlank()) ? resolvedIp : rawIp,
                    (resolvedLoc != null && !resolvedLoc.isBlank()) ? resolvedLoc : rawLoc
                )))
            );
        }

        VBox infoCol = new VBox(2, nameLbl, ipLocLbl, statusLbl, expLbl);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox row = new HBox(12, badge, infoCol, spacer);
        if (actionBtn != null) {
            row.getChildren().add(actionBtn);
        }
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, String[]> CLIENT_GEO_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.regex.Pattern GEO_JSON_FIELD = java.util.regex.Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*\"([^\"]*)\"");

    private static String formatIpLocationText(String ip, String location) {
        String ipText = (ip == null || ip.isBlank()) ? "Detecting IP..." : ("IP: " + ip);
        if (location != null && !location.isBlank()) {
            return ipText + "  |  " + location;
        }
        return ipText;
    }

    private static boolean isPrivateOrEmptyIp(String ip) {
        if (ip == null || ip.isBlank()) return true;
        String lower = ip.toLowerCase(java.util.Locale.ROOT);
        if (lower.equals("0.0.0.0") || lower.equals("::1") || lower.equals("0:0:0:0:0:0:0:1")) return true;
        if (lower.startsWith("127.") || lower.startsWith("10.") || lower.startsWith("192.168.") || lower.startsWith("169.254.")) return true;
        if (lower.startsWith("fc") || lower.startsWith("fd") || lower.startsWith("fe80:")) return true;
        if (lower.startsWith("172.")) {
            String[] oct = lower.split("\\.");
            if (oct.length >= 2) {
                try {
                    int second = Integer.parseInt(oct[1]);
                    if (second >= 16 && second <= 31) return true;
                } catch (NumberFormatException ignored) {}
            }
        }
        return false;
    }

    private static void resolveIpAndLocationAsync(String ip, boolean isCurrent, java.util.function.BiConsumer<String, String> onResolved) {
        boolean querySelf = isCurrent && isPrivateOrEmptyIp(ip);
        if (!querySelf && (isPrivateOrEmptyIp(ip) || !ip.matches("^[0-9a-fA-F:.]{3,45}$"))) {
            if (!isCurrent && isPrivateOrEmptyIp(ip)) {
                onResolved.accept(ip, "Local Network");
            }
            return;
        }
        String cacheKey = querySelf ? "__SELF__" : ip;
        String[] cached = CLIENT_GEO_CACHE.get(cacheKey);
        if (cached != null) {
            onResolved.accept(cached[0], cached[1]);
            return;
        }
        Thread t = new Thread(() -> {
            try {
                String url = querySelf ? "https://ipwho.is/" : ("https://ipwho.is/" + ip);
                java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder()
                    .connectTimeout(java.time.Duration.ofSeconds(4))
                    .build();
                java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                    .timeout(java.time.Duration.ofSeconds(4))
                    .header("Accept", "application/json")
                    .GET()
                    .build();
                java.net.http.HttpResponse<String> resp = http.send(req, java.net.http.HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
                if (resp.statusCode() == 200 && resp.body() != null && resp.body().matches("(?s).*\"success\"\\s*:\\s*true.*")) {
                    String foundIp = ip;
                    String city = "";
                    String region = "";
                    String country = "";
                    java.util.regex.Matcher m = GEO_JSON_FIELD.matcher(resp.body());
                    while (m.find()) {
                        String k = m.group(1);
                        String v = m.group(2).trim();
                        if ("ip".equals(k) && !v.isEmpty()) foundIp = v;
                        else if ("city".equals(k)) city = v;
                        else if ("region".equals(k)) region = v;
                        else if ("country".equals(k)) country = v;
                    }
                    java.util.List<String> parts = new java.util.ArrayList<>();
                    if (!city.isEmpty()) parts.add(city);
                    if (!region.isEmpty() && !region.equalsIgnoreCase(city)) parts.add(region);
                    if (!country.isEmpty()) parts.add(country);
                    String loc = String.join(", ", parts);
                    if (!loc.isEmpty() || (foundIp != null && !foundIp.isBlank())) {
                        CLIENT_GEO_CACHE.put(cacheKey, new String[]{foundIp == null ? "" : foundIp, loc});
                        onResolved.accept(foundIp, loc);
                        return;
                    }
                }
                // SA-10: HTTPS-only fallback (ipapi.co) — never fall back to cleartext HTTP
                String fbUrl = querySelf
                    ? "https://ipapi.co/json/"
                    : ("https://ipapi.co/" + ip + "/json/");
                java.net.http.HttpRequest fbReq = java.net.http.HttpRequest.newBuilder(java.net.URI.create(fbUrl))
                    .timeout(java.time.Duration.ofSeconds(4))
                    .header("Accept", "application/json")
                    .header("User-Agent", "WaylinkDesktop/2.0")
                    .GET()
                    .build();
                java.net.http.HttpResponse<String> fbResp = http.send(fbReq, java.net.http.HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
                if (fbResp.statusCode() == 200 && fbResp.body() != null && !fbResp.body().contains("\"error\"")) {
                    String foundIp = ip;
                    String city = "";
                    String region = "";
                    String country = "";
                    java.util.regex.Matcher m = GEO_JSON_FIELD.matcher(fbResp.body());
                    while (m.find()) {
                        String k = m.group(1);
                        String v = m.group(2).trim();
                        if ("ip".equals(k) && !v.isEmpty()) foundIp = v;
                        else if ("city".equals(k)) city = v;
                        else if ("region".equals(k)) region = v;
                        else if ("country_name".equals(k)) country = v;
                    }
                    java.util.List<String> parts = new java.util.ArrayList<>();
                    if (!city.isEmpty()) parts.add(city);
                    if (!region.isEmpty() && !region.equalsIgnoreCase(city)) parts.add(region);
                    if (!country.isEmpty()) parts.add(country);
                    String loc = String.join(", ", parts);
                    if (!loc.isEmpty() || (foundIp != null && !foundIp.isBlank())) {
                        CLIENT_GEO_CACHE.put(cacheKey, new String[]{foundIp == null ? "" : foundIp, loc});
                        onResolved.accept(foundIp, loc);
                    }
                }
            } catch (Exception ignored) {}
        }, "waylink-geo-lookup");
        t.setDaemon(true);
        t.start();
    }

    private static String ttlOptionForDays(int days) {
        return switch (days) {
            case 1 -> "1 Day";
            case 7 -> "7 Days";
            case 14 -> "14 Days";
            case 90 -> "90 Days";
            default -> "30 Days (Default)";
        };
    }

    private static int parseDaysFromOption(String option) {
        if (option == null) return 30;
        if (option.startsWith("1 ")) return 1;
        if (option.startsWith("7 ")) return 7;
        if (option.startsWith("14 ")) return 14;
        if (option.startsWith("90 ")) return 90;
        return 30;
    }

    private static String formatEpoch(long epochMs) {
        if (epochMs <= 0) return "Unknown";
        return SESSION_TIME_FMT.format(Instant.ofEpochMilli(epochMs));
    }

    private static long parseLongOrZero(String s) {
        if (s == null || s.isBlank()) return 0L;
        try { return Long.parseLong(s.trim()); } catch (NumberFormatException e) { return 0L; }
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
                HBox person = Icons.personRow(b, 34, null);
                Region sp = new Region();
                HBox.setHgrow(sp, Priority.ALWAYS);
                Button unblockBtn = new Button("Unblock");
                unblockBtn.getStyleClass().add("secondary-btn");
                HBox row = new HBox(10, person, sp, unblockBtn);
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

    private void showRecentCallsDetail() {
        VBox card = new VBox(14);
        card.setPadding(new Insets(24));
        card.setMaxWidth(540);

        Label title = new Label("Recent Calls");
        title.getStyleClass().add("header-title");
        title.setStyle("-fx-font-size: 20px;");

        Region hdrSpacer = new Region();
        HBox.setHgrow(hdrSpacer, Priority.ALWAYS);

        Button clearBtn = new Button("Clear");
        clearBtn.getStyleClass().add("danger-btn");
        clearBtn.setVisible(false);
        clearBtn.setManaged(false);

        HBox hdrRow = new HBox(10, title, hdrSpacer, clearBtn);
        hdrRow.setAlignment(Pos.CENTER_LEFT);

        VBox listBox = new VBox(6);
        listBox.getStyleClass().add("card-group");
        listBox.setPadding(new Insets(12));

        Label loading = new Label("Loading recent calls...");
        loading.getStyleClass().add("row-subtitle");
        listBox.getChildren().add(loading);

        clearBtn.setOnAction(e -> {
            clearBtn.setDisable(true);
            new Thread(() -> {
                CloudSession.clearCallHistory();
                Platform.runLater(this::showRecentCallsDetail);
            }).start();
        });

        card.getChildren().addAll(hdrRow, listBox);
        setRightCard(card);

        new Thread(() -> {
            List<Models.CallRecord> calls = CloudSession.loadCallHistory(null);
            Platform.runLater(() -> {
                listBox.getChildren().clear();
                if (calls.isEmpty()) {
                    Label empty = new Label("No recent calls yet.");
                    empty.getStyleClass().add("row-subtitle");
                    listBox.getChildren().add(empty);
                    return;
                }
                clearBtn.setVisible(true);
                clearBtn.setManaged(true);
                for (int i = 0; i < calls.size(); i++) {
                    if (i > 0) listBox.getChildren().add(new Separator());
                    listBox.getChildren().add(buildCallRecordRow(calls.get(i)));
                }
            });
        }).start();
    }

    private HBox buildCallRecordRow(Models.CallRecord rec) {
        String initials = (rec.peerName() != null && !rec.peerName().isBlank())
            ? rec.peerName().substring(0, 1).toUpperCase() : "U";
        StackPane avatar = Icons.avatar(initials, rec.peerAvatarColor(), rec.peerAvatarPath(), 38, false);

        Label nameLbl = new Label(rec.peerName());
        nameLbl.getStyleClass().add("row-title");

        boolean isMissedOrDeclined = "MISSED".equals(rec.outcome()) || "DECLINED".equals(rec.outcome())
            || (!rec.outgoing() && !"ANSWERED".equals(rec.outcome()));
        String dur = rec.formatDuration();
        String when = Models.formatTime(rec.startedAtEpochMs(), use24Hour);
        String typeLabel = "VIDEO".equals(rec.callType()) ? "Video" : "Voice";
        String metaText = rec.outcomeLabel() + " " + typeLabel + " — " + when + (dur.isEmpty() ? "" : " (" + dur + ")");

        Label metaLbl = new Label(metaText);
        metaLbl.setStyle("-fx-font-size: 12px; -fx-text-fill: "
            + (isMissedOrDeclined ? "#FF453A;" : (darkMode ? "#9CA3AF;" : "#52525B;")));

        VBox infoCol = new VBox(2, nameLbl, metaLbl);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button voiceBtn = new Button();
        voiceBtn.setGraphic(Icons.svg(Icons.CALL, 16, Color.web("#6415D5")));
        voiceBtn.getStyleClass().add("icon-btn");
        voiceBtn.setTooltip(new Tooltip("Voice Call"));
        voiceBtn.setOnAction(e -> triggerCallBack(rec, false));

        Button videoBtn = new Button();
        videoBtn.setGraphic(Icons.svg(Icons.VIDEO_CALL, 18, Color.web("#27E85A")));
        videoBtn.getStyleClass().add("icon-btn");
        videoBtn.setTooltip(new Tooltip("Video Call"));
        videoBtn.setOnAction(e -> triggerCallBack(rec, true));

        HBox row = new HBox(10, avatar, infoCol, spacer, voiceBtn, videoBtn);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(4, 2, 4, 2));
        return row;
    }

    private void triggerCallBack(Models.CallRecord rec, boolean video) {
        if (onStartCall == null) return;
        Models.Contact peer = new Models.Contact(
            rec.peerEmail(), rec.peerName(), "", "", "", "", "",
            rec.peerUsername(), rec.peerAvatarPath(), "online", true, 0, rec.peerAvatarColor()
        );
        onStartCall.accept(peer, video);
    }

    private void showDataAndStorageDetail() {
        VBox card = new VBox(16);
        card.setPadding(new Insets(24));
        card.setMaxWidth(560);

        Label title = new Label("Data and Storage");
        title.getStyleClass().add("header-title");
        title.setStyle("-fx-font-size: 20px;");

        Label desc = new Label("Configure where Waylink saves sent and received media files. Files are automatically organized into Audio, Video, Photos, Documents, and Others.");
        desc.getStyleClass().add("row-subtitle");
        desc.setWrapText(true);

        String userKey = (currentUser.username != null && !currentUser.username.isBlank())
            ? currentUser.username : currentUser.email;

        // Error Banner (shown when both primary & fallback drives fail)
        Label errorBanner = new Label();
        errorBanner.setWrapText(true);
        errorBanner.setStyle("-fx-background-color: rgba(255, 69, 58, 0.14); -fx-border-color: #FF453A; -fx-border-radius: 8; -fx-background-radius: 8; -fx-padding: 10 12 10 12; -fx-text-fill: #FF453A; -fx-font-size: 13px; -fx-font-weight: bold;");
        errorBanner.setMaxWidth(Double.MAX_VALUE);

        Label pathTitle = new Label("Media Storage Folder");
        pathTitle.getStyleClass().add("row-title");

        Label statusBadge = new Label();
        statusBadge.setStyle("-fx-font-size: 11.5px; -fx-font-weight: bold;");

        HBox pathHdr = new HBox(10, pathTitle, statusBadge);
        pathHdr.setAlignment(Pos.CENTER_LEFT);

        TextField pathDisplay = new TextField();
        pathDisplay.setEditable(false);
        pathDisplay.getStyleClass().add("login-field");
        pathDisplay.setStyle("-fx-font-size: 12.5px;");

        Label defaultHint = new Label("Default: " + MediaStorageManager.getDefaultMediaRoot(userKey));
        defaultHint.getStyleClass().add("row-subtitle");
        defaultHint.setStyle("-fx-font-size: 11.5px;");
        defaultHint.setWrapText(true);

        Button chooseBtn = new Button("Choose Folder...");
        chooseBtn.getStyleClass().add("primary-btn");

        Button openBtn = new Button("Open Folder");
        openBtn.getStyleClass().add("secondary-btn");

        Button resetBtn = new Button("Reset to Default");
        resetBtn.getStyleClass().add("secondary-btn");

        HBox btnRow = new HBox(10, chooseBtn, openBtn, resetBtn);
        btnRow.setAlignment(Pos.CENTER_LEFT);

        VBox locationGroup = new VBox(10, pathHdr, pathDisplay, defaultHint, btnRow);
        locationGroup.getStyleClass().add("card-group");
        locationGroup.setPadding(new Insets(16));

        Label breakdownHdr = new Label("MEDIA SUBFOLDERS");
        breakdownHdr.getStyleClass().add("section-header");

        VBox statsGroup = new VBox(8);
        statsGroup.getStyleClass().add("card-group");
        statsGroup.setPadding(new Insets(14, 16, 14, 16));

        Runnable refreshView = () -> {
            boolean healthy = MediaStorageManager.isStorageHealthy();
            java.nio.file.Path activeRoot = healthy ? MediaStorageManager.getActiveMediaRoot() : null;

            if (!healthy) {
                String err = MediaStorageManager.getLastErrorMessage();
                errorBanner.setText(err.isBlank() ? MediaStorageManager.FAILURE_NOTICE : err);
                errorBanner.setVisible(true);
                errorBanner.setManaged(true);
                statusBadge.setText("Unavailable");
                statusBadge.setStyle("-fx-font-size: 11.5px; -fx-font-weight: bold; -fx-text-fill: #FF453A;");
                pathDisplay.setText("No writable media folder available");
                openBtn.setDisable(true);
            } else {
                errorBanner.setVisible(false);
                errorBanner.setManaged(false);
                if (MediaStorageManager.isUsingFallbackDrive()) {
                    statusBadge.setText("Fallback Drive Active");
                    statusBadge.setStyle("-fx-font-size: 11.5px; -fx-font-weight: bold; -fx-text-fill: #F59E0B;");
                } else if (MediaStorageManager.hasCustomFolder(userKey)) {
                    statusBadge.setText("Custom Folder");
                    statusBadge.setStyle("-fx-font-size: 11.5px; -fx-font-weight: bold; -fx-text-fill: " + (darkMode ? "#27E85A;" : "#15803D;"));
                } else {
                    statusBadge.setText("Default Active");
                    statusBadge.setStyle("-fx-font-size: 11.5px; -fx-font-weight: bold; -fx-text-fill: " + (darkMode ? "#27E85A;" : "#15803D;"));
                }
                pathDisplay.setText(activeRoot.toString());
                openBtn.setDisable(false);
            }

            statsGroup.getChildren().clear();
            long grandTotalBytes = 0L;
            int grandTotalFiles = 0;
            List<MediaStorageManager.FolderStat> stats = MediaStorageManager.getFolderStats();
            for (int i = 0; i < stats.size(); i++) {
                MediaStorageManager.FolderStat st = stats.get(i);
                grandTotalBytes += st.totalBytes();
                grandTotalFiles += st.fileCount();
                if (i > 0) statsGroup.getChildren().add(new Separator());
                Label catLbl = new Label(st.category());
                catLbl.getStyleClass().add("row-title");
                catLbl.setStyle("-fx-font-size: 13.5px;");
                Region sp = new Region();
                HBox.setHgrow(sp, Priority.ALWAYS);
                Label meta = new Label(st.fileCount() + (st.fileCount() == 1 ? " file" : " files") + "  |  " + MediaStorageManager.formatBytes(st.totalBytes()));
                meta.getStyleClass().add("row-subtitle");
                HBox row = new HBox(10, catLbl, sp, meta);
                row.setAlignment(Pos.CENTER_LEFT);
                statsGroup.getChildren().add(row);
            }
            statsGroup.getChildren().add(new Separator());
            Label totLbl = new Label("Total Stored Media");
            totLbl.getStyleClass().add("row-title");
            Region totSp = new Region();
            HBox.setHgrow(totSp, Priority.ALWAYS);
            Label totVal = new Label(grandTotalFiles + (grandTotalFiles == 1 ? " file" : " files") + "  |  " + MediaStorageManager.formatBytes(grandTotalBytes));
            totVal.setStyle("-fx-font-size: 13px; -fx-font-weight: bold; -fx-text-fill: " + (darkMode ? "#27E85A;" : "#6415D5;"));
            HBox totRow = new HBox(10, totLbl, totSp, totVal);
            totRow.setAlignment(Pos.CENTER_LEFT);
            statsGroup.getChildren().add(totRow);
        };

        chooseBtn.setOnAction(e -> {
            javafx.stage.DirectoryChooser chooser = new javafx.stage.DirectoryChooser();
            chooser.setTitle("Select Waylink Media Storage Folder");
            java.nio.file.Path cur = MediaStorageManager.isStorageHealthy() ? MediaStorageManager.getActiveMediaRoot() : null;
            if (cur != null && java.nio.file.Files.isDirectory(cur)) {
                chooser.setInitialDirectory(cur.toFile());
            }
            java.io.File chosen = chooser.showDialog(getScene() != null ? getScene().getWindow() : null);
            if (chosen != null) {
                MediaStorageManager.setCustomFolder(userKey, chosen.toPath());
                refreshView.run();
            }
        });

        openBtn.setOnAction(e -> {
            if (!MediaStorageManager.isStorageHealthy()) return;
            try {
                java.io.File dir = MediaStorageManager.getActiveMediaRoot().toFile();
                if (dir.exists() && java.awt.Desktop.isDesktopSupported()) {
                    java.awt.Desktop.getDesktop().open(dir);
                }
            } catch (Exception ignored) {}
        });

        resetBtn.setOnAction(e -> {
            MediaStorageManager.resetToDefaultFolder(userKey);
            refreshView.run();
        });

        refreshView.run();
        card.getChildren().addAll(title, desc, errorBanner, locationGroup, breakdownHdr, statsGroup);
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
