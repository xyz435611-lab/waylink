package chatapp;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;

import java.io.File;
import java.util.function.Consumer;

public final class SignUpView extends StackPane {

    private String selectedAvatarPath = "";

    public SignUpView(Consumer<Models.UserProfile> onSignedUpNeedsVerify, Runnable onBackToWelcome) {
        getStyleClass().add("login-bg");
        if (!UITheme.isDark()) getStyleClass().add("light-auth");

        Node logo = Icons.waylinkLogo(54, true);
        Label title = new Label("Create Waylink Account");
        title.getStyleClass().add("login-title");

        // Profile picture
        StackPane avatarPreview = Icons.avatar("W", Color.web("#6415D5"), 56, false);
        Button pickAvatarBtn = new Button("Choose Profile Picture");
        pickAvatarBtn.getStyleClass().add("secondary-btn");

        HBox avatarRow = new HBox(12, avatarPreview, pickAvatarBtn);
        avatarRow.setAlignment(Pos.CENTER_LEFT);

        pickAvatarBtn.setOnAction(e -> {
            FileChooser chooser = new FileChooser();
            chooser.setTitle("Select Profile Picture");
            chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter("Images", "*.png", "*.jpg", "*.jpeg", "*.gif")
            );
            File file = chooser.showOpenDialog(getScene() != null ? getScene().getWindow() : null);
            if (file != null) {
                selectedAvatarPath = file.getAbsolutePath();
                avatarRow.getChildren().set(0, Icons.avatar("W", Color.web("#6415D5"), selectedAvatarPath, 56, false));
                pickAvatarBtn.setText(file.getName());
            }
        });

        TextField emailField = field("Email (Gmail recommended)", "example@gmail.com");
        PasswordField passField = new PasswordField();
        passField.setPromptText("Min 8 chars, upper, lower, digit, symbol");
        passField.getStyleClass().add("login-field");
        StackPane passWrap = Icons.passwordFieldWithToggle(passField, UITheme.isDark());

        Label strengthLbl = new Label("Password must be 8+ chars with upper, lower, number & symbol");
        strengthLbl.setStyle("-fx-font-size: 11px; -fx-text-fill: #8E92A4;");
        strengthLbl.setWrapText(true);
        passField.textProperty().addListener((obs, o, n) -> {
            String err = SecurityUtil.validatePasswordStrength(n);
            if (n == null || n.isEmpty()) {
                strengthLbl.setText("Password must be 8+ chars with upper, lower, number & symbol");
                strengthLbl.setStyle("-fx-font-size: 11px; -fx-text-fill: #8E92A4;");
            } else if (err != null) {
                strengthLbl.setText(err);
                strengthLbl.setStyle("-fx-font-size: 11px; -fx-text-fill: #FF453A;");
            } else {
                strengthLbl.setText("Strong password");
                strengthLbl.setStyle("-fx-font-size: 11px; -fx-text-fill: " + (UITheme.isDark() ? "#27E85A;" : "#15803D;"));
            }
        });

        TextField usernameField = field("Username", "@username");

        // Phone number with spacious Country Flag + Dial-Code selector (no separate country box)
        ComboBox<CountryData.CountryOption> dialCodeBox = new ComboBox<>();
        dialCodeBox.getItems().addAll(CountryData.COUNTRIES);
        dialCodeBox.getSelectionModel().selectFirst();
        dialCodeBox.getStyleClass().add("login-field");
        dialCodeBox.setPrefWidth(190);
        dialCodeBox.setMinWidth(175);
        dialCodeBox.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(CountryData.CountryOption item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.flag() + "  " + item.name() + " (" + item.dialCode() + ")");
                setPadding(new Insets(8, 12, 8, 12));
            }
        });
        dialCodeBox.setButtonCell(new ListCell<>() {
            @Override
            protected void updateItem(CountryData.CountryOption item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? "\uD83C\uDDFA\uD83C\uDDF8  US (+1)" : item.flag() + "  " + item.iso() + " (" + item.dialCode() + ")");
                setStyle("-fx-text-fill: " + (UITheme.isDark() ? "#F5F5F7;" : "#111111;"));
            }
        });

        TextField phoneField = field("Contact / Phone", "555 010 9988");
        HBox.setHgrow(phoneField, Priority.ALWAYS);
        HBox phoneRow = new HBox(12, dialCodeBox, phoneField);
        phoneRow.setAlignment(Pos.CENTER_LEFT);

        TextField bioField = field("Bio", "Hey there! I am using Waylink.");

        Label errorLbl = new Label();
        errorLbl.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px;");
        errorLbl.setWrapText(true);
        errorLbl.setVisible(false);
        errorLbl.setManaged(false);

        Button submitBtn = new Button("Sign Up");
        submitBtn.getStyleClass().add("primary-btn");
        submitBtn.setMaxWidth(Double.MAX_VALUE);

        Button backBtn = new Button("\u2190 Back to Welcome");
        backBtn.getStyleClass().add("link-btn");
        backBtn.setStyle("-fx-text-fill: #8E92A4;");
        backBtn.setOnAction(e -> onBackToWelcome.run());

        submitBtn.setOnAction(e -> {
            String email = emailField.getText().trim();
            String pass = passField.getText();
            String username = usernameField.getText().trim();
            String dial = dialCodeBox.getValue() != null ? dialCodeBox.getValue().dialCode() : "";
            String rawPhone = phoneField.getText().trim();
            String phone = rawPhone.startsWith("+") ? rawPhone : (dial + " " + rawPhone).trim();
            String country = dialCodeBox.getValue() != null ? dialCodeBox.getValue().name() : "United States";
            String bio = bioField.getText().trim();

            if (!email.contains("@") || !email.contains(".")) {
                showError(errorLbl, "Please enter a valid email address.");
                return;
            }
            if (username.isEmpty() || rawPhone.isEmpty()) {
                showError(errorLbl, "Username and contact phone are required.");
                return;
            }

            submitBtn.setDisable(true);
            submitBtn.setText("Signing up...");
            errorLbl.setVisible(false);
            errorLbl.setManaged(false);

            new Thread(() -> {
                try {
                    Models.UserProfile user = CloudSession.register(
                        email, pass, username, phone, country, bio, selectedAvatarPath
                    );
                    Platform.runLater(() -> onSignedUpNeedsVerify.accept(user));
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    String msg = (cause.getMessage() != null && !cause.getMessage().isBlank())
                        ? cause.getMessage()
                        : "Unable to create account. Please try again.";
                    Platform.runLater(() -> {
                        submitBtn.setDisable(false);
                        submitBtn.setText("Sign Up");
                        showError(errorLbl, msg);
                    });
                }
            }).start();
        });

        VBox form = new VBox(8,
            avatarRow,
            lbl("Email"), emailField,
            lbl("Password"), passWrap, strengthLbl,
            lbl("Username"), usernameField,
            lbl("Contact Number (Country & Phone)"), phoneRow,
            lbl("Bio"), bioField,
            errorLbl,
            submitBtn,
            backBtn
        );
        form.setAlignment(Pos.CENTER_LEFT);

        VBox card = new VBox(12, logo, title, form);
        card.getStyleClass().add("login-card");
        card.setAlignment(Pos.TOP_CENTER);
        card.setPadding(new Insets(24, 30, 24, 30));
        card.setMaxWidth(450);

        ScrollPane scroll = new ScrollPane(card);
        scroll.setFitToWidth(true);
        scroll.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
        StackPane center = new StackPane(card);
        center.setPadding(new Insets(24));
        scroll.setContent(center);

        getChildren().add(scroll);
    }

    private TextField field(String promptTitle, String prompt) {
        TextField tf = new TextField();
        tf.setPromptText(prompt);
        tf.getStyleClass().add("login-field");
        return tf;
    }

    private Label lbl(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("auth-field-label");
        return l;
    }

    private void showError(Label err, String msg) {
        err.setText(msg);
        err.setVisible(true);
        err.setManaged(true);
    }
}
