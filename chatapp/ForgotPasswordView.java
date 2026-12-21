package chatapp;

import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/**
 * Direct Forgot Password flow:
 * 1) Enter email -> immediately sends 6-digit verification code directly to that email.
 * 2) Enter 6-digit code in the 6 boxes.
 * 3) Set New Password & Confirm Password.
 */
public final class ForgotPasswordView extends StackPane {

    private String targetEmail = "";
    private String verifiedResetToken = "";

    public ForgotPasswordView(String prefillEmail, Runnable onBackToLogin) {
        getStyleClass().add("login-bg");
        boolean dark = UITheme.isDark();
        if (!dark) getStyleClass().add("light-auth");

        Node logo = Icons.waylinkLogo(64, true);
        Label title = new Label("Reset Password");
        title.getStyleClass().add("login-title");

        Label infoLbl = new Label("Enter your account email to receive a 6-digit verification code.");
        infoLbl.getStyleClass().add("login-subtitle");
        infoLbl.setWrapText(true);
        infoLbl.setAlignment(Pos.CENTER);

        // ==================== STEP 1: EMAIL INPUT ====================
        Label emailLbl = new Label("Email");
        emailLbl.getStyleClass().add("auth-field-label");
        TextField emailField = new TextField(prefillEmail == null ? "" : prefillEmail.trim());
        emailField.setPromptText("you@gmail.com");
        emailField.getStyleClass().add("login-field");

        Label step1Err = new Label();
        step1Err.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px;");
        step1Err.setWrapText(true);
        step1Err.setVisible(false);
        step1Err.setManaged(false);

        Button sendCodeBtn = new Button("Send Code");
        sendCodeBtn.getStyleClass().add("primary-btn");
        sendCodeBtn.setMaxWidth(Double.MAX_VALUE);

        Button backBtn1 = new Button("\u2190 Back to Sign In");
        backBtn1.getStyleClass().add("link-btn");
        backBtn1.setStyle("-fx-text-fill: #8E92A4;");
        backBtn1.setOnAction(e -> onBackToLogin.run());

        VBox emailStepBox = new VBox(10, emailLbl, emailField, step1Err, sendCodeBtn, backBtn1);
        emailStepBox.setAlignment(Pos.CENTER_LEFT);
        emailStepBox.setMaxWidth(Double.MAX_VALUE);

        // ==================== STEP 2: 6-DIGIT CODE VERIFICATION ====================
        String defaultBoxStyle = dark
            ? "-fx-background-color: #121318; -fx-background-radius: 10; -fx-border-color: #FFFFFF; -fx-border-width: 1.5; -fx-border-radius: 10; -fx-text-fill: #FFFFFF; -fx-font-size: 20px; -fx-font-weight: bold; -fx-padding: 0;"
            : "-fx-background-color: #FFFFFF; -fx-background-radius: 10; -fx-border-color: #111111; -fx-border-width: 1.5; -fx-border-radius: 10; -fx-text-fill: #111111; -fx-font-size: 20px; -fx-font-weight: bold; -fx-padding: 0;";
        String errorBoxStyle = dark
            ? "-fx-background-color: #121318; -fx-background-radius: 10; -fx-border-color: #FF453A; -fx-border-width: 1.8; -fx-border-radius: 10; -fx-text-fill: #FF453A; -fx-font-size: 20px; -fx-font-weight: bold; -fx-padding: 0;"
            : "-fx-background-color: #FFFFFF; -fx-background-radius: 10; -fx-border-color: #FF453A; -fx-border-width: 1.8; -fx-border-radius: 10; -fx-text-fill: #FF453A; -fx-font-size: 20px; -fx-font-weight: bold; -fx-padding: 0;";

        TextField[] codeBoxes = new TextField[6];
        HBox codeRow = new HBox(8);
        codeRow.setAlignment(Pos.CENTER);

        Label step2Status = new Label();
        step2Status.setWrapText(true);
        step2Status.setVisible(false);
        step2Status.setManaged(false);

        Button verifyCodeBtn = new Button("Verify Code");
        verifyCodeBtn.getStyleClass().add("primary-btn");
        verifyCodeBtn.setMaxWidth(Double.MAX_VALUE);

        Button resendBtn = new Button("Resend Code");
        resendBtn.getStyleClass().add("secondary-btn");
        resendBtn.setMaxWidth(Double.MAX_VALUE);

        Button backBtn2 = new Button("\u2190 Back to Sign In");
        backBtn2.getStyleClass().add("link-btn");
        backBtn2.setStyle("-fx-text-fill: #8E92A4;");
        backBtn2.setOnAction(e -> onBackToLogin.run());

        Runnable resetCodeStyles = () -> {
            for (TextField box : codeBoxes) box.setStyle(defaultBoxStyle);
            step2Status.setVisible(false);
            step2Status.setManaged(false);
        };

        Runnable showInvalidCode = () -> {
            for (TextField box : codeBoxes) box.setStyle(errorBoxStyle);
            step2Status.setText("Invalid code");
            step2Status.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 13px; -fx-font-weight: bold;");
            step2Status.setVisible(true);
            step2Status.setManaged(true);
        };

        final boolean[] updating = {false};
        for (int i = 0; i < 6; i++) {
            final int idx = i;
            TextField box = new TextField();
            box.setPrefSize(46, 52);
            box.setMinWidth(46);
            box.setMaxWidth(46);
            box.setAlignment(Pos.CENTER);
            box.setStyle(defaultBoxStyle);

            box.textProperty().addListener((obs, oldVal, newVal) -> {
                if (updating[0]) return;
                updating[0] = true;
                try {
                    resetCodeStyles.run();
                    String digits = newVal == null ? "" : newVal.replaceAll("\\D", "");
                    if (digits.length() > 1) {
                        for (int j = 0; j < 6 && j < digits.length(); j++) {
                            codeBoxes[j].setText(String.valueOf(digits.charAt(j)));
                        }
                        int target = Math.min(5, digits.length() - 1);
                        codeBoxes[target].requestFocus();
                        codeBoxes[target].positionCaret(1);
                    } else if (digits.length() == 1) {
                        box.setText(digits);
                        if (idx < 5) {
                            codeBoxes[idx + 1].requestFocus();
                            codeBoxes[idx + 1].selectAll();
                        }
                    } else {
                        box.setText("");
                    }
                } finally {
                    updating[0] = false;
                }
            });

            box.setOnKeyPressed(ev -> {
                if (ev.getCode() == KeyCode.BACK_SPACE) {
                    if ((box.getText() == null || box.getText().isEmpty()) && idx > 0) {
                        codeBoxes[idx - 1].clear();
                        codeBoxes[idx - 1].requestFocus();
                    }
                } else if (ev.getCode() == KeyCode.ENTER) {
                    verifyCodeBtn.fire();
                }
            });

            codeBoxes[i] = box;
            codeRow.getChildren().add(box);
        }

        VBox codeStepBox = new VBox(12, codeRow, step2Status, verifyCodeBtn, resendBtn, backBtn2);
        codeStepBox.setAlignment(Pos.CENTER);
        codeStepBox.setMaxWidth(Double.MAX_VALUE);
        codeStepBox.setVisible(false);
        codeStepBox.setManaged(false);

        // ==================== STEP 3: NEW PASSWORD & CONFIRM PASSWORD ====================
        Label newPassLbl = new Label("New Password");
        newPassLbl.getStyleClass().add("auth-field-label");
        PasswordField newPassField = new PasswordField();
        newPassField.setPromptText("Enter new password");
        newPassField.getStyleClass().add("login-field");
        StackPane newPassWrap = Icons.passwordFieldWithToggle(newPassField, dark);

        Label strengthLbl = new Label("Min 8 chars with uppercase, lowercase, number & symbol");
        strengthLbl.setStyle("-fx-font-size: 11px; -fx-text-fill: #8E92A4;");
        strengthLbl.setWrapText(true);
        newPassField.textProperty().addListener((obs, o, n) -> {
            String err = SecurityUtil.validatePasswordStrength(n);
            if (n == null || n.isEmpty()) {
                strengthLbl.setText("Min 8 chars with uppercase, lowercase, number & symbol");
                strengthLbl.setStyle("-fx-font-size: 11px; -fx-text-fill: #8E92A4;");
            } else if (err != null) {
                strengthLbl.setText(err);
                strengthLbl.setStyle("-fx-font-size: 11px; -fx-text-fill: #FF453A;");
            } else {
                strengthLbl.setText("Strong password");
                strengthLbl.setStyle("-fx-font-size: 11px; -fx-text-fill: " + (dark ? "#27E85A;" : "#15803D;"));
            }
        });

        Label confirmPassLbl = new Label("Confirm Password");
        confirmPassLbl.getStyleClass().add("auth-field-label");
        PasswordField confirmPassField = new PasswordField();
        confirmPassField.setPromptText("Re-enter new password");
        confirmPassField.getStyleClass().add("login-field");
        StackPane confirmPassWrap = Icons.passwordFieldWithToggle(confirmPassField, dark);

        Label step3Status = new Label();
        step3Status.setWrapText(true);
        step3Status.setVisible(false);
        step3Status.setManaged(false);

        Button resetBtn = new Button("Reset Password");
        resetBtn.getStyleClass().add("primary-btn");
        resetBtn.setMaxWidth(Double.MAX_VALUE);

        Button backBtn3 = new Button("\u2190 Back to Sign In");
        backBtn3.getStyleClass().add("link-btn");
        backBtn3.setStyle("-fx-text-fill: #8E92A4;");
        backBtn3.setOnAction(e -> onBackToLogin.run());

        VBox passwordStepBox = new VBox(8, newPassLbl, newPassWrap, strengthLbl, confirmPassLbl, confirmPassWrap, step3Status, resetBtn, backBtn3);
        passwordStepBox.setAlignment(Pos.CENTER_LEFT);
        passwordStepBox.setMaxWidth(Double.MAX_VALUE);
        passwordStepBox.setVisible(false);
        passwordStepBox.setManaged(false);

        // ==================== ACTIONS ====================
        Runnable submitEmail = () -> {
            String email = emailField.getText() == null ? "" : emailField.getText().trim().toLowerCase();
            if (email.isEmpty() || !email.contains("@") || !email.contains(".")) {
                step1Err.setText("Please enter a valid email address.");
                step1Err.setVisible(true);
                step1Err.setManaged(true);
                return;
            }
            targetEmail = email;
            sendCodeBtn.setDisable(true);
            sendCodeBtn.setText("Sending...");
            step1Err.setVisible(false);
            step1Err.setManaged(false);
            new Thread(() -> {
                try {
                    CloudSession.requestPasswordReset(targetEmail);
                    Platform.runLater(() -> {
                        sendCodeBtn.setDisable(false);
                        sendCodeBtn.setText("Send Code");
                        infoLbl.setText("A Verification Email is Being Sent To " + targetEmail + ". Please enter the 6-digit code in the dialogue box.");
                        emailStepBox.setVisible(false);
                        emailStepBox.setManaged(false);
                        codeStepBox.setVisible(true);
                        codeStepBox.setManaged(true);
                        codeBoxes[0].requestFocus();
                    });
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    String msg = (cause.getMessage() != null && !cause.getMessage().isBlank())
                        ? cause.getMessage() : "Could not send verification email.";
                    Platform.runLater(() -> {
                        sendCodeBtn.setDisable(false);
                        sendCodeBtn.setText("Send Code");
                        step1Err.setText(msg);
                        step1Err.setVisible(true);
                        step1Err.setManaged(true);
                    });
                }
            }).start();
        };

        sendCodeBtn.setOnAction(e -> submitEmail.run());
        emailField.setOnAction(e -> submitEmail.run());

        verifyCodeBtn.setOnAction(e -> {
            StringBuilder sb = new StringBuilder();
            for (TextField box : codeBoxes) {
                if (box.getText() != null) sb.append(box.getText().trim());
            }
            String code = sb.toString();
            if (code.length() != 6) {
                showInvalidCode.run();
                return;
            }
            verifyCodeBtn.setDisable(true);
            verifyCodeBtn.setText("Verifying...");
            new Thread(() -> {
                try {
                    String token = CloudSession.verifyResetCode(targetEmail, code);
                    Platform.runLater(() -> {
                        verifyCodeBtn.setDisable(false);
                        verifyCodeBtn.setText("Verify Code");
                        verifiedResetToken = token;
                        title.setText("Create New Password");
                        infoLbl.setText("Enter and confirm your new password for " + targetEmail);
                        codeStepBox.setVisible(false);
                        codeStepBox.setManaged(false);
                        passwordStepBox.setVisible(true);
                        passwordStepBox.setManaged(true);
                        newPassField.requestFocus();
                    });
                } catch (Exception ex) {
                    Platform.runLater(() -> {
                        verifyCodeBtn.setDisable(false);
                        verifyCodeBtn.setText("Verify Code");
                        showInvalidCode.run();
                    });
                }
            }).start();
        });

        resendBtn.setOnAction(e -> {
            resendBtn.setDisable(true);
            new Thread(() -> {
                try {
                    CloudSession.requestPasswordReset(targetEmail);
                    Platform.runLater(() -> {
                        resendBtn.setDisable(false);
                        step2Status.setText("A Verification Email is Being Sent To " + targetEmail + ".");
                        step2Status.setStyle("-fx-text-fill: " + (dark ? "#27E85A;" : "#15803D;") + " -fx-font-size: 12px;");
                        step2Status.setVisible(true);
                        step2Status.setManaged(true);
                    });
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    String msg = (cause.getMessage() != null && !cause.getMessage().isBlank())
                        ? cause.getMessage() : "Could not resend code.";
                    Platform.runLater(() -> {
                        resendBtn.setDisable(false);
                        step2Status.setText(msg);
                        step2Status.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px;");
                        step2Status.setVisible(true);
                        step2Status.setManaged(true);
                    });
                }
            }).start();
        });

        Runnable submitNewPassword = () -> {
            String newPass = newPassField.getText() == null ? "" : newPassField.getText();
            String confirmPass = confirmPassField.getText() == null ? "" : confirmPassField.getText();
            String strengthErr = SecurityUtil.validatePasswordStrength(newPass);
            if (strengthErr != null) {
                step3Status.setText(strengthErr);
                step3Status.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px;");
                step3Status.setVisible(true);
                step3Status.setManaged(true);
                return;
            }
            if (!newPass.equals(confirmPass)) {
                step3Status.setText("Passwords do not match.");
                step3Status.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px;");
                step3Status.setVisible(true);
                step3Status.setManaged(true);
                return;
            }
            resetBtn.setDisable(true);
            resetBtn.setText("Updating...");
            step3Status.setVisible(false);
            step3Status.setManaged(false);
            new Thread(() -> {
                try {
                    CloudSession.resetPassword(targetEmail, verifiedResetToken, newPass);
                    SessionStore.removeAccount(targetEmail);
                    Platform.runLater(() -> {
                        step3Status.setText("Password updated successfully! Redirecting to Sign In...");
                        step3Status.setStyle("-fx-text-fill: " + (dark ? "#27E85A;" : "#15803D;") + " -fx-font-size: 12px; -fx-font-weight: bold;");
                        step3Status.setVisible(true);
                        step3Status.setManaged(true);
                        PauseTransition pause = new PauseTransition(Duration.seconds(1.4));
                        pause.setOnFinished(ev -> onBackToLogin.run());
                        pause.play();
                    });
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    String msg = (cause.getMessage() != null && !cause.getMessage().isBlank())
                        ? cause.getMessage() : "Could not reset password.";
                    Platform.runLater(() -> {
                        resetBtn.setDisable(false);
                        resetBtn.setText("Reset Password");
                        step3Status.setText(msg);
                        step3Status.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px;");
                        step3Status.setVisible(true);
                        step3Status.setManaged(true);
                    });
                }
            }).start();
        };

        resetBtn.setOnAction(e -> submitNewPassword.run());
        confirmPassField.setOnAction(e -> submitNewPassword.run());

        VBox card = new VBox(14, logo, title, infoLbl, emailStepBox, codeStepBox, passwordStepBox);
        card.getStyleClass().add("login-card");
        card.setAlignment(Pos.CENTER);
        card.setPadding(new Insets(30, 34, 26, 34));
        card.setMaxWidth(420);
        card.setMaxHeight(520);

        getChildren().add(card);

        // If the user already typed their email on LoginView, skip email entry and send directly!
        if (prefillEmail != null && prefillEmail.contains("@") && prefillEmail.contains(".")) {
            targetEmail = prefillEmail.trim().toLowerCase();
            infoLbl.setText("A Verification Email is Being Sent To " + targetEmail + ". Please enter the 6-digit code in the dialogue box.");
            emailStepBox.setVisible(false);
            emailStepBox.setManaged(false);
            codeStepBox.setVisible(true);
            codeStepBox.setManaged(true);
            Platform.runLater(() -> codeBoxes[0].requestFocus());
            new Thread(() -> {
                try {
                    CloudSession.requestPasswordReset(targetEmail);
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    String msg = (cause.getMessage() != null && !cause.getMessage().isBlank())
                        ? cause.getMessage() : "Could not send verification email.";
                    Platform.runLater(() -> {
                        step2Status.setText(msg);
                        step2Status.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px;");
                        step2Status.setVisible(true);
                        step2Status.setManaged(true);
                    });
                }
            }).start();
        }
    }
}
