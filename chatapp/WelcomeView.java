package chatapp;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;

import java.util.List;
import java.util.function.Consumer;

public final class WelcomeView extends StackPane {

    public WelcomeView(String currentLanguage, Consumer<String> onLanguageChange,
                       Runnable onSignIn, Runnable onSignUp,
                       Consumer<Models.UserProfile> onQuickLogin) {
        getStyleClass().add("login-bg");
        boolean dark = UITheme.isDark();
        if (!dark) getStyleClass().add("light-auth");

        Node logo = Icons.waylinkLogo(84, true);
        HBox wordmark = Icons.waylinkWordmark(32, dark);

        Label tagline = new Label("Connect. Chat. Share");
        tagline.setStyle("-fx-font-size: 15px; -fx-font-weight: bold; -fx-text-fill: " + (dark ? "#27E85A;" : "#6415D5;"));

        Label desc = new Label("Fast, encrypted messaging with real-time presence.");
        desc.getStyleClass().add("login-subtitle");
        desc.setWrapText(true);

        // Multi-Account Quick-Login Section (populated from AES-256-GCM local vault)
        VBox quickLoginSection = new VBox(8);
        quickLoginSection.setAlignment(Pos.CENTER_LEFT);

        Label quickStatusLbl = new Label();
        quickStatusLbl.setWrapText(true);
        quickStatusLbl.setVisible(false);
        quickStatusLbl.setManaged(false);

        VBox accountsListBox = new VBox(6);
        List<SessionStore.SavedSession> savedAccounts = SessionStore.listSavedAccounts();

        Runnable refreshVisibility = () -> {
            boolean hasAny = !accountsListBox.getChildren().isEmpty();
            quickLoginSection.setVisible(hasAny);
            quickLoginSection.setManaged(hasAny);
        };

        for (SessionStore.SavedSession acc : savedAccounts) {
            HBox row = buildSavedAccountRow(acc, dark, onQuickLogin, quickStatusLbl, accountsListBox, refreshVisibility);
            accountsListBox.getChildren().add(row);
        }

        if (!savedAccounts.isEmpty()) {
            Label savedHdr = new Label("Saved Accounts");
            savedHdr.getStyleClass().add("auth-field-label");

            Node listNode = accountsListBox;
            if (savedAccounts.size() > 2) {
                ScrollPane sp = new ScrollPane(accountsListBox);
                sp.setFitToWidth(true);
                sp.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
                sp.setMaxHeight(140);
                sp.setStyle("-fx-background-color: transparent; -fx-background: transparent; -fx-border-color: transparent;");
                listNode = sp;
            }
            quickLoginSection.getChildren().addAll(savedHdr, listNode, quickStatusLbl);
        } else {
            quickLoginSection.setVisible(false);
            quickLoginSection.setManaged(false);
        }

        // Choose Language selector
        Label langLbl = new Label("Choose Language");
        langLbl.getStyleClass().add("auth-field-label");

        ComboBox<String> langBox = new ComboBox<>();
        langBox.getItems().addAll(CountryData.LANGUAGES);
        langBox.getSelectionModel().select(currentLanguage != null ? currentLanguage : "English");
        langBox.getStyleClass().add("login-field");
        langBox.setMaxWidth(Double.MAX_VALUE);
        langBox.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item);
                setPadding(new Insets(8, 12, 8, 12));
            }
        });
        langBox.setButtonCell(new ListCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? "English" : item);
                setStyle("-fx-text-fill: " + (dark ? "#F5F5F7;" : "#111111;"));
            }
        });
        langBox.valueProperty().addListener((obs, o, n) -> {
            if (n != null) {
                onLanguageChange.accept(n);
            }
        });

        VBox langWrap = new VBox(6, langLbl, langBox);
        langWrap.setAlignment(Pos.CENTER_LEFT);
        langWrap.setPadding(new Insets(4, 0, 2, 0));

        Button signInBtn = new Button(savedAccounts.isEmpty() ? "Sign In" : "Sign In with Another Account");
        signInBtn.getStyleClass().add("primary-btn");
        signInBtn.setMaxWidth(Double.MAX_VALUE);
        signInBtn.setOnAction(e -> onSignIn.run());

        Button signUpBtn = new Button("Create Account");
        signUpBtn.getStyleClass().add("secondary-btn");
        signUpBtn.setMaxWidth(Double.MAX_VALUE);
        signUpBtn.setOnAction(e -> onSignUp.run());

        VBox buttons = new VBox(10, signInBtn, signUpBtn);
        buttons.setPadding(new Insets(4, 0, 0, 0));

        VBox card = new VBox(12, logo, wordmark, tagline, desc, quickLoginSection, langWrap, buttons);
        card.getStyleClass().add("login-card");
        card.setAlignment(Pos.CENTER);
        card.setPadding(new Insets(28, 34, 28, 34));
        card.setMaxWidth(430);
        card.setMaxHeight(640);

        getChildren().add(card);
    }

    private HBox buildSavedAccountRow(SessionStore.SavedSession acc,
                                      boolean dark,
                                      Consumer<Models.UserProfile> onQuickLogin,
                                      Label statusLbl,
                                      VBox parentList,
                                      Runnable refreshVisibility) {
        String rawName = (acc.displayName() != null && !acc.displayName().isBlank())
            ? acc.displayName().trim()
            : ((acc.username() != null && !acc.username().isBlank()) ? acc.username().replace("@", "") : acc.email());
        String initials = rawName.isEmpty() ? "U" : rawName.substring(0, 1).toUpperCase();
        Color avColor = (acc.avatarColorHex() != null && acc.avatarColorHex().startsWith("#"))
            ? Color.web(acc.avatarColorHex())
            : Color.web("#6415D5");

        StackPane avatar = Icons.avatar(initials, avColor, acc.avatarPath(), 36, false);

        Label nameLbl = new Label(rawName);
        nameLbl.setStyle("-fx-font-size: 13.5px; -fx-font-weight: bold; -fx-text-fill: " + (dark ? "#F5F5F7;" : "#111111;"));

        String subText = (acc.username() != null && !acc.username().isBlank()) ? acc.username() : acc.email();
        Label subLbl = new Label(subText);
        subLbl.setStyle("-fx-font-size: 11.5px; -fx-text-fill: #8E92A4;");

        VBox textCol = new VBox(1, nameLbl, subLbl);
        textCol.setAlignment(Pos.CENTER_LEFT);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button enterBtn = new Button();
        enterBtn.setGraphic(Icons.sendButtonIcon(16));
        enterBtn.getStyleClass().add("icon-btn");
        enterBtn.setTooltip(new Tooltip("Continue as " + rawName));

        Button removeBtn = new Button();
        removeBtn.setGraphic(Icons.svg(Icons.CLOSE, 13, Color.web("#8E92A4")));
        removeBtn.getStyleClass().add("icon-btn");
        removeBtn.setStyle("-fx-padding: 4 6 4 6;");
        removeBtn.setTooltip(new Tooltip("Remove account from this device"));

        String baseStyle = dark
            ? "-fx-background-color: #121318; -fx-background-radius: 10; -fx-border-color: rgba(255,255,255,0.09); -fx-border-radius: 10; -fx-padding: 8 10 8 10;"
            : "-fx-background-color: #F4F4F5; -fx-background-radius: 10; -fx-border-color: rgba(0,0,0,0.09); -fx-border-radius: 10; -fx-padding: 8 10 8 10;";
        String hoverStyle = dark
            ? "-fx-background-color: #1E202B; -fx-background-radius: 10; -fx-border-color: #6415D5; -fx-border-radius: 10; -fx-padding: 8 10 8 10;"
            : "-fx-background-color: #ECEAF6; -fx-background-radius: 10; -fx-border-color: #6415D5; -fx-border-radius: 10; -fx-padding: 8 10 8 10;";

        HBox row = new HBox(10, avatar, textCol, spacer, enterBtn, removeBtn);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setCursor(Cursor.HAND);
        row.setStyle(baseStyle);
        row.setOnMouseEntered(e -> row.setStyle(hoverStyle));
        row.setOnMouseExited(e -> row.setStyle(baseStyle));

        Runnable triggerResume = () -> {
            if (row.isDisabled()) return;
            row.setDisable(true);
            subLbl.setText("Signing in...");
            statusLbl.setVisible(false);
            statusLbl.setManaged(false);
            new Thread(() -> {
                Models.UserProfile resumed = CloudSession.resumeAccount(acc.email());
                Platform.runLater(() -> {
                    row.setDisable(false);
                    if (resumed != null) {
                        if (onQuickLogin != null) onQuickLogin.accept(resumed);
                    } else {
                        parentList.getChildren().remove(row);
                        refreshVisibility.run();
                        statusLbl.setText("Session for " + rawName + " expired or was revoked. Please sign in again.");
                        statusLbl.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px;");
                        statusLbl.setVisible(true);
                        statusLbl.setManaged(true);
                    }
                });
            }).start();
        };

        enterBtn.setOnAction(e -> {
            e.consume();
            triggerResume.run();
        });
        removeBtn.setOnAction(e -> {
            e.consume();
            CloudSession.logout(acc.email());
            parentList.getChildren().remove(row);
            refreshVisibility.run();
        });
        row.setOnMouseClicked(e -> triggerResume.run());

        return row;
    }
}
