package chatapp;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.function.Consumer;

public final class VerifyEmailView extends StackPane {

    public VerifyEmailView(Models.UserProfile user, Consumer<Models.UserProfile> onVerified, Runnable onBackToWelcome) {
        getStyleClass().add("login-bg");

        Node logo = Icons.waylinkLogo(64, true);
        Label title = new Label("Verify Your Email");
        title.getStyleClass().add("login-title");

        Label info = new Label("We sent a 6-digit verification code to:\n" + user.email);
        info.getStyleClass().add("login-subtitle");
        info.setWrapText(true);
        info.setAlignment(Pos.CENTER);

        TextField codeField = new TextField();
        codeField.setPromptText("Enter 6-digit code");
        codeField.getStyleClass().add("login-field");
        codeField.setAlignment(Pos.CENTER);
        codeField.setStyle("-fx-font-size: 20px; -fx-font-weight: bold;");

        Label statusLbl = new Label();
        statusLbl.setWrapText(true);
        statusLbl.setVisible(false);
        statusLbl.setManaged(false);

        Button verifyBtn = new Button("Verify & Enter Waylink");
        verifyBtn.getStyleClass().add("primary-btn");
        verifyBtn.setMaxWidth(Double.MAX_VALUE);

        verifyBtn.setOnAction(e -> {
            String code = codeField.getText() == null ? "" : codeField.getText().trim();
            if (code.length() != 6) {
                statusLbl.setText("Please enter the 6-digit code from your email.");
                statusLbl.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px;");
                statusLbl.setVisible(true);
                statusLbl.setManaged(true);
                return;
            }
            verifyBtn.setDisable(true);
            verifyBtn.setText("Verifying...");
            new Thread(() -> {
                try {
                    boolean ok = CloudSession.verifyCode(user.email, code);
                    Platform.runLater(() -> {
                        verifyBtn.setDisable(false);
                        verifyBtn.setText("Verify & Enter Waylink");
                        if (ok) {
                            user.verified = true;
                            onVerified.accept(user);
                        } else {
                            statusLbl.setText("Invalid or expired verification code.");
                            statusLbl.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px;");
                            statusLbl.setVisible(true);
                            statusLbl.setManaged(true);
                        }
                    });
                } catch (Exception ex) {
                    Platform.runLater(() -> {
                        verifyBtn.setDisable(false);
                        verifyBtn.setText("Verify & Enter Waylink");
                        statusLbl.setText(ex.getMessage());
                        statusLbl.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px;");
                        statusLbl.setVisible(true);
                        statusLbl.setManaged(true);
                    });
                }
            }).start();
        });

        Button resendBtn = new Button("Resend Verification Code");
        resendBtn.getStyleClass().add("secondary-btn");
        resendBtn.setMaxWidth(Double.MAX_VALUE);
        resendBtn.setOnAction(e -> {
            resendBtn.setDisable(true);
            new Thread(() -> {
                try {
                    CloudSession.resendCode(user.email);
                    Platform.runLater(() -> {
                        resendBtn.setDisable(false);
                        statusLbl.setText("A new verification code was sent to " + user.email);
                        statusLbl.setStyle("-fx-text-fill: #27E85A; -fx-font-size: 12px;");
                        statusLbl.setVisible(true);
                        statusLbl.setManaged(true);
                    });
                } catch (Exception ex) {
                    Platform.runLater(() -> {
                        resendBtn.setDisable(false);
                        statusLbl.setText(ex.getMessage());
                        statusLbl.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px;");
                        statusLbl.setVisible(true);
                        statusLbl.setManaged(true);
                    });
                }
            }).start();
        });

        Button backBtn = new Button("\u2190 Back to Welcome");
        backBtn.getStyleClass().add("link-btn");
        backBtn.setStyle("-fx-text-fill: #8E92A4;");
        backBtn.setOnAction(e -> onBackToWelcome.run());

        VBox card = new VBox(14, logo, title, info, codeField, statusLbl, verifyBtn, resendBtn, backBtn);
        card.getStyleClass().add("login-card");
        card.setAlignment(Pos.CENTER);
        card.setPadding(new Insets(32, 34, 26, 34));
        card.setMaxWidth(400);
        card.setMaxHeight(480);

        getChildren().add(card);
    }
}
