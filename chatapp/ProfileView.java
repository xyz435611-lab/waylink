package chatapp;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;

import java.io.File;
import java.util.function.Consumer;

public final class ProfileView extends BorderPane {

    private final Models.UserProfile user;
    private final Consumer<Models.UserProfile> onProfileUpdated;
    private final Runnable onSwitchAccount;
    private final Runnable onLogout;

    public ProfileView(Models.UserProfile user, Consumer<Models.UserProfile> onProfileUpdated,
                       Runnable onSwitchAccount, Runnable onLogout) {
        this.user = user;
        this.onProfileUpdated = onProfileUpdated;
        this.onSwitchAccount = onSwitchAccount;
        this.onLogout = onLogout;
        getStyleClass().add("grouped-bg");
        render();
    }

    private void render() {
        Label headerTitle = new Label("Profile");
        headerTitle.getStyleClass().add("header-title");
        HBox header = new HBox(headerTitle);
        header.getStyleClass().add("header-bar");
        header.setAlignment(Pos.CENTER);

        StackPane avatar = Icons.avatar(user.getInitials(), user.avatarColor, user.avatarPath, 82, true);
        Label fullName = new Label(user.getFullName());
        fullName.getStyleClass().add("header-title");
        fullName.setStyle("-fx-font-size: 22px;");
        Label status = new Label("Online  " + user.username);
        status.setStyle("-fx-font-size: 13px; -fx-text-fill: #16A34A;");

        Button changePicBtn = new Button("Change Profile Picture");
        changePicBtn.getStyleClass().add("secondary-btn");

        VBox hero = new VBox(8, avatar, changePicBtn, fullName, status);
        hero.setAlignment(Pos.CENTER);
        hero.setPadding(new Insets(20, 16, 16, 16));

        changePicBtn.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("Choose Profile Picture");
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Images", "*.png", "*.jpg", "*.jpeg", "*.gif"));
            File f = fc.showOpenDialog(getScene() != null ? getScene().getWindow() : null);
            if (f != null) {
                user.avatarPath = f.getAbsolutePath();
                CloudSession.updateProfile(user);
                syncSavedVaultMetadata();
                if (onProfileUpdated != null) onProfileUpdated.accept(user);
                hero.getChildren().set(0, Icons.avatar(user.getInitials(), user.avatarColor, user.avatarPath, 82, true));
            }
        });

        TextField firstField = new TextField(user.firstName);
        firstField.getStyleClass().add("search-input");
        TextField lastField = new TextField(user.lastName);
        lastField.getStyleClass().add("search-input");
        TextField phoneField = new TextField(user.phone);
        phoneField.getStyleClass().add("search-input");
        TextField usernameField = new TextField(user.username);
        usernameField.getStyleClass().add("search-input");

        ComboBox<String> countryBox = new ComboBox<>();
        countryBox.getItems().addAll(CountryData.countryNames());
        countryBox.setMaxWidth(Double.MAX_VALUE);
        if (user.country != null && !user.country.isEmpty()) {
            if (!countryBox.getItems().contains(user.country)) {
                countryBox.getItems().add(user.country);
            }
            countryBox.getSelectionModel().select(user.country);
        } else {
            countryBox.getSelectionModel().selectFirst();
        }

        TextField bioField = new TextField(user.bio);
        bioField.getStyleClass().add("search-input");

        Label emailVal = new Label(user.email);
        emailVal.getStyleClass().add("row-title");
        emailVal.setStyle("-fx-font-weight: normal;");

        VBox infoCard = new VBox(
            row("Email", emailVal),
            row("First Name", firstField),
            row("Last Name", lastField),
            row("Contact", phoneField),
            row("Username", usernameField),
            row("Country", countryBox),
            row("Bio", bioField)
        );
        infoCard.getStyleClass().add("card-group");

        Label savedMsg = new Label("Profile updated!");
        savedMsg.getStyleClass().add("status-online");
        savedMsg.setStyle("-fx-font-size: 12px;");
        savedMsg.setVisible(false);
        savedMsg.setManaged(false);

        Button saveBtn = new Button("Save Changes");
        saveBtn.getStyleClass().add("primary-btn");
        saveBtn.setMaxWidth(Double.MAX_VALUE);
        saveBtn.setOnAction(e -> {
            user.firstName = firstField.getText().trim().isEmpty() ? user.firstName : firstField.getText().trim();
            user.lastName = lastField.getText().trim();
            user.phone = phoneField.getText().trim();
            user.username = usernameField.getText().trim();
            user.country = countryBox.getValue() == null ? "" : countryBox.getValue().trim();
            user.bio = bioField.getText().trim();
            CloudSession.updateProfile(user);
            syncSavedVaultMetadata();
            if (onProfileUpdated != null) onProfileUpdated.accept(user);
            fullName.setText(user.getFullName());
            status.setText("Online  " + user.username);
            savedMsg.setVisible(true);
            savedMsg.setManaged(true);
        });

        Button switchAccBtn = new Button("Switch / Add Account", Icons.svg(Icons.SWITCH_ACCOUNT, 16, Color.web("#6415D5")));
        switchAccBtn.getStyleClass().add("secondary-btn");
        switchAccBtn.setMaxWidth(Double.MAX_VALUE);
        switchAccBtn.setAlignment(Pos.CENTER);
        switchAccBtn.setOnAction(e -> {
            if (onSwitchAccount != null) onSwitchAccount.run();
        });

        Button logoutBtn = new Button("Log Out", Icons.svg(Icons.LOGOUT, 16, Color.web("#FF453A")));
        logoutBtn.getStyleClass().add("danger-btn");
        logoutBtn.setMaxWidth(Double.MAX_VALUE);
        logoutBtn.setAlignment(Pos.CENTER);
        logoutBtn.setOnAction(e -> onLogout.run());
        VBox logoutCard = new VBox(8, switchAccBtn, logoutBtn);
        logoutCard.getStyleClass().add("card-group");
        logoutCard.setPadding(new Insets(10));

        VBox container = new VBox(16, hero, infoCard, savedMsg, saveBtn, logoutCard);
        container.setMaxWidth(480);
        container.setPadding(new Insets(0, 20, 32, 20));
        container.setAlignment(Pos.TOP_CENTER);

        StackPane centerWrap = new StackPane(container);
        ScrollPane scroll = new ScrollPane(centerWrap);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("grouped-bg");

        setTop(header);
        setCenter(scroll);
    }

    private void syncSavedVaultMetadata() {
        SessionStore.SavedSession s = SessionStore.getSavedAccount(user.email);
        if (s != null) {
            SessionStore.saveSession(user, s.accessJwt(), s.refreshToken(), s.sessionExpiresAtMs(), s.ttlDays());
        }
    }

    private HBox row(String label, javafx.scene.Node field) {
        Label lbl = new Label(label);
        lbl.getStyleClass().add("row-subtitle");
        lbl.setPrefWidth(100);
        HBox.setHgrow(field, Priority.ALWAYS);
        HBox box = new HBox(12, lbl, field);
        box.getStyleClass().add("card-row");
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }
}
