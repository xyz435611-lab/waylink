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
        if (!UITheme.isDark()) getStyleClass().add("light-auth");

        Node logo = Icons.waylinkLogo(64, true);
        Label title = new Label("Verify Your Email");
        title.getStyleClass().add("login-title");

        Label info = new Label("Confirm your email address to receive your 6-digit verification code:");
        info.getStyleClass().add("login-subtitle");
        info.setWrapText(true);
        info.setAlignment(Pos.CENTER);

        TextField emailBox = new TextField(user.email == null ? "" : user.email);
        emailBox.setPromptText("you@gmail.com");
        emailBox.getStyleClass().add("login-field");
        emailBox.setEditable(false);

        Label emailStatusLbl = new Label();
        emailStatusLbl.setWrapText(true);
        emailStatusLbl.setVisible(false);
        emailStatusLbl.setManaged(false);

        Button sendVerifyBtn = new Button("Verify");
        sendVerifyBtn.getStyleClass().add("primary-btn");
        sendVerifyBtn.setMaxWidth(Double.MAX_VALUE);

        Button emailBackBtn = new Button("\u2190 Back to Welcome");
        emailBackBtn.getStyleClass().add("link-btn");
        emailBackBtn.setStyle("-fx-text-fill: #8E92A4;");
        emailBackBtn.setOnAction(e -> onBackToWelcome.run());

        VBox emailStepBox = new VBox(12, emailBox, emailStatusLbl, sendVerifyBtn, emailBackBtn);
        emailStepBox.setAlignment(Pos.CENTER);
        emailStepBox.setMaxWidth(Double.MAX_VALUE);

        boolean dark = UITheme.isDark();
        String defaultBoxStyle = dark
            ? "-fx-background-color: #121318; -fx-background-radius: 10; -fx-border-color: #FFFFFF; -fx-border-width: 1.5; -fx-border-radius: 10; -fx-text-fill: #FFFFFF; -fx-font-size: 20px; -fx-font-weight: bold; -fx-padding: 0;"
            : "-fx-background-color: #FFFFFF; -fx-background-radius: 10; -fx-border-color: #111111; -fx-border-width: 1.5; -fx-border-radius: 10; -fx-text-fill: #111111; -fx-font-size: 20px; -fx-font-weight: bold; -fx-padding: 0;";
        String errorBoxStyle = dark
            ? "-fx-background-color: #121318; -fx-background-radius: 10; -fx-border-color: #FF453A; -fx-border-width: 1.8; -fx-border-radius: 10; -fx-text-fill: #FF453A; -fx-font-size: 20px; -fx-font-weight: bold; -fx-padding: 0;"
            : "-fx-background-color: #FFFFFF; -fx-background-radius: 10; -fx-border-color: #FF453A; -fx-border-width: 1.8; -fx-border-radius: 10; -fx-text-fill: #FF453A; -fx-font-size: 20px; -fx-font-weight: bold; -fx-padding: 0;";

        TextField[] codeBoxes = new TextField[6];
        javafx.scene.layout.HBox codeRow = new javafx.scene.layout.HBox(8);
        codeRow.setAlignment(Pos.CENTER);

        Label statusLbl = new Label();
        statusLbl.setWrapText(true);
        statusLbl.setVisible(false);
        statusLbl.setManaged(false);

        Button verifyBtn = new Button("Verify & Enter Waylink");
        verifyBtn.getStyleClass().add("primary-btn");
        verifyBtn.setMaxWidth(Double.MAX_VALUE);

        Runnable resetErrorStyle = () -> {
            for (TextField box : codeBoxes) {
                box.setStyle(defaultBoxStyle);
            }
            statusLbl.setVisible(false);
            statusLbl.setManaged(false);
        };

        Runnable showInvalidCode = () -> {
            for (TextField box : codeBoxes) {
                box.setStyle(errorBoxStyle);
            }
            statusLbl.setText("Invalid code");
            statusLbl.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 13px; -fx-font-weight: bold;");
            statusLbl.setVisible(true);
            statusLbl.setManaged(true);
        };

        final boolean[] updatingBoxes = {false};
        for (int i = 0; i < 6; i++) {
            final int idx = i;
            TextField box = new TextField();
            box.setPrefWidth(46);
            box.setMinWidth(46);
            box.setMaxWidth(46);
            box.setPrefHeight(52);
            box.setAlignment(Pos.CENTER);
            box.setStyle(defaultBoxStyle);

            box.textProperty().addListener((obs, oldVal, newVal) -> {
                if (updatingBoxes[0]) return;
                updatingBoxes[0] = true;
                try {
                    resetErrorStyle.run();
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
                    updatingBoxes[0] = false;
                }
            });

            box.setOnKeyPressed(ev -> {
                if (ev.getCode() == javafx.scene.input.KeyCode.BACK_SPACE) {
                    if ((box.getText() == null || box.getText().isEmpty()) && idx > 0) {
                        codeBoxes[idx - 1].clear();
                        codeBoxes[idx - 1].requestFocus();
                    }
                } else if (ev.getCode() == javafx.scene.input.KeyCode.ENTER) {
                    verifyBtn.fire();
                }
            });

            codeBoxes[i] = box;
            codeRow.getChildren().add(box);
        }

        verifyBtn.setOnAction(e -> {
            StringBuilder sb = new StringBuilder();
            for (TextField box : codeBoxes) {
                String t = box.getText();
                if (t != null) sb.append(t.trim());
            }
            String code = sb.toString();
            if (code.length() != 6) {
                showInvalidCode.run();
                return;
            }
            verifyBtn.setDisable(true);
            verifyBtn.setText("Verifying...");
            new Thread(() -> {
                try {
                    boolean ok = CloudSession.verifyCode(user.email, code, user.pendingAuthChallenge);
                    Platform.runLater(() -> {
                        verifyBtn.setDisable(false);
                        verifyBtn.setText("Verify & Enter Waylink");
                        if (ok) {
                            user.verified = true;
                            onVerified.accept(user);
                        } else {
                            showInvalidCode.run();
                        }
                    });
                } catch (Exception ex) {
                    Platform.runLater(() -> {
                        verifyBtn.setDisable(false);
                        verifyBtn.setText("Verify & Enter Waylink");
                        showInvalidCode.run();
                    });
                }
            }).start();
        });

        Button resendBtn = new Button("Resend Code");
        resendBtn.getStyleClass().add("secondary-btn");
        resendBtn.setMaxWidth(Double.MAX_VALUE);
        resendBtn.setOnAction(e -> {
            resendBtn.setDisable(true);
            new Thread(() -> {
                try {
                    CloudSession.resendCode(user.email, user.pendingAuthChallenge);
                    Platform.runLater(() -> {
                        resendBtn.setDisable(false);
                        statusLbl.setText("A new verification code was sent to " + user.email);
                        statusLbl.setStyle("-fx-text-fill: " + (dark ? "#27E85A;" : "#15803D;") + " -fx-font-size: 12px;");
                        statusLbl.setVisible(true);
                        statusLbl.setManaged(true);
                    });
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    String msg = (cause.getMessage() != null && !cause.getMessage().isBlank())
                        ? cause.getMessage() : "Could not send verification code.";
                    Platform.runLater(() -> {
                        resendBtn.setDisable(false);
                        statusLbl.setText(msg);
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

        VBox codeStepBox = new VBox(12, codeRow, statusLbl, verifyBtn, resendBtn, backBtn);
        codeStepBox.setAlignment(Pos.CENTER);
        codeStepBox.setMaxWidth(Double.MAX_VALUE);
        codeStepBox.setVisible(false);
        codeStepBox.setManaged(false);

        sendVerifyBtn.setOnAction(e -> {
            sendVerifyBtn.setDisable(true);
            sendVerifyBtn.setText("Sending...");
            emailStatusLbl.setVisible(false);
            emailStatusLbl.setManaged(false);
            new Thread(() -> {
                try {
                    CloudSession.resendCode(user.email, user.pendingAuthChallenge);
                    Platform.runLater(() -> {
                        sendVerifyBtn.setDisable(false);
                        sendVerifyBtn.setText("Verify");
                        info.setText("Enter the 6-digit verification code sent to:\n" + user.email);
                        emailStepBox.setVisible(false);
                        emailStepBox.setManaged(false);
                        codeStepBox.setVisible(true);
                        codeStepBox.setManaged(true);
                        codeBoxes[0].requestFocus();
                    });
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    String msg = (cause.getMessage() != null && !cause.getMessage().isBlank())
                        ? cause.getMessage() : "Could not send verification code.";
                    Platform.runLater(() -> {
                        sendVerifyBtn.setDisable(false);
                        sendVerifyBtn.setText("Verify");
                        emailStatusLbl.setText(msg);
                        emailStatusLbl.setStyle("-fx-text-fill: #FF453A; -fx-font-size: 12px;");
                        emailStatusLbl.setVisible(true);
                        emailStatusLbl.setManaged(true);
                    });
                }
            }).start();
        });

        VBox card = new VBox(14, logo, title, info, emailStepBox, codeStepBox);
        card.getStyleClass().add("login-card");
        card.setAlignment(Pos.CENTER);
        card.setPadding(new Insets(32, 34, 26, 34));
        card.setMaxWidth(400);
        card.setMaxHeight(480);

        getChildren().add(card);
    }
}
