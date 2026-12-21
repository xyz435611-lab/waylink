package chatapp;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.function.Consumer;

public final class LoginView extends StackPane {

    public LoginView(Consumer<Models.UserProfile> onLoginSuccess,
                     Consumer<Models.UserProfile> onNeedsVerification,
                     Runnable onBackToWelcome,
                     Runnable onGoToSignUp,
                     Consumer<String> onForgotPassword) {
        getStyleClass().add("login-bg");
        if (!UITheme.isDark()) getStyleClass().add("light-auth");

        Node logo = Icons.waylinkLogo(64, true);
        HBox wordmark = Icons.waylinkWordmark(26, UITheme.isDark());

        Label subtitle = new Label("Sign in to your Waylink account");
        subtitle.getStyleClass().add("login-subtitle");

        Label emailLabel = new Label("Email");
        emailLabel.getStyleClass().add("auth-field-label");
        TextField emailField = new TextField();
        emailField.setPromptText("you@gmail.com");
        emailField.getStyleClass().add("login-field");

        Label passLabel = new Label("Password");
        passLabel.getStyleClass().add("auth-field-label");
        PasswordField passwordField = new PasswordField();
        passwordField.setPromptText("Enter your password");
        passwordField.getStyleClass().add("login-field");
        StackPane passwordWrap = Icons.passwordFieldWithToggle(passwordField, UITheme.isDark());

        Label errorLabel = new Label();
        errorLabel.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px;");
        errorLabel.setWrapText(true);
        errorLabel.setVisible(false);
        errorLabel.setManaged(false);

        Button loginBtn = new Button("Sign In");
        loginBtn.getStyleClass().add("primary-btn");
        loginBtn.setMaxWidth(Double.MAX_VALUE);

        Runnable submit = () -> {
            String email = emailField.getText() == null ? "" : emailField.getText().trim();
            String pass = passwordField.getText() == null ? "" : passwordField.getText();
            if (email.isEmpty() || !email.contains("@") || !email.contains(".")) {
                errorLabel.setText("Please enter a valid email address.");
                errorLabel.setVisible(true);
                errorLabel.setManaged(true);
                return;
            }
            if (pass.isEmpty()) {
                errorLabel.setText("Please enter your password.");
                errorLabel.setVisible(true);
                errorLabel.setManaged(true);
                return;
            }
            loginBtn.setDisable(true);
            loginBtn.setText("Signing in...");
            errorLabel.setVisible(false);
            errorLabel.setManaged(false);
            new Thread(() -> {
                try {
                    CloudSession.LoginResult res = CloudSession.login(email, pass);
                    Platform.runLater(() -> {
                        loginBtn.setDisable(false);
                        loginBtn.setText("Sign In");
                        if (res.needsVerification()) {
                            onNeedsVerification.accept(res.user());
                        } else {
                            onLoginSuccess.accept(res.user());
                        }
                    });
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    String msg = (cause.getMessage() != null && !cause.getMessage().isBlank())
                        ? cause.getMessage()
                        : "Unable to sign in. Please try again.";
                    Platform.runLater(() -> {
                        loginBtn.setDisable(false);
                        loginBtn.setText("Sign In");
                        errorLabel.setText(msg);
                        errorLabel.setVisible(true);
                        errorLabel.setManaged(true);
                    });
                }
            }).start();
        };

        loginBtn.setOnAction(e -> submit.run());
        passwordField.setOnAction(e -> submit.run());
        emailField.setOnAction(e -> passwordField.requestFocus());

        Button backBtn = new Button("\u2190 Back");
        backBtn.getStyleClass().add("link-btn");
        backBtn.setStyle("-fx-text-fill: #8E92A4;");
        backBtn.setOnAction(e -> onBackToWelcome.run());

        Button signUpLink = new Button("Create Account");
        signUpLink.getStyleClass().add("link-btn");
        signUpLink.setStyle("-fx-text-fill: " + (UITheme.isDark() ? "#27E85A;" : "#6415D5;"));
        signUpLink.setOnAction(e -> onGoToSignUp.run());

        HBox footerRow = new HBox(12, backBtn, signUpLink);
        footerRow.setAlignment(Pos.CENTER);

        Button forgotBtn = new Button("Forgot Password?");
        forgotBtn.getStyleClass().add("link-btn");
        forgotBtn.setStyle("-fx-font-size: 12.5px; -fx-padding: 2 0 2 0; -fx-text-fill: " + (UITheme.isDark() ? "#27E85A;" : "#6415D5;"));
        forgotBtn.setOnAction(e -> {
            if (onForgotPassword != null) {
                onForgotPassword.accept(emailField.getText() == null ? "" : emailField.getText().trim());
            }
        });
        HBox forgotRow = new HBox(forgotBtn);
        forgotRow.setAlignment(Pos.CENTER_RIGHT);

        VBox form = new VBox(8, emailLabel, emailField, passLabel, passwordWrap, forgotRow, errorLabel);
        form.setAlignment(Pos.CENTER_LEFT);
        VBox.setMargin(passLabel, new Insets(6, 0, 0, 0));

        VBox card = new VBox(14, logo, wordmark, subtitle, form, loginBtn, footerRow);
        card.getStyleClass().add("login-card");
        card.setAlignment(Pos.CENTER);
        card.setPadding(new Insets(30, 34, 24, 34));
        card.setMaxWidth(400);
        card.setMaxHeight(490);

        getChildren().add(card);
    }
}
