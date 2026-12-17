package chatapp;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.function.Consumer;

public final class WelcomeView extends StackPane {

    public WelcomeView(String currentLanguage, Consumer<String> onLanguageChange,
                       Runnable onSignIn, Runnable onSignUp) {
        getStyleClass().add("login-bg");
        if (!UITheme.isDark()) getStyleClass().add("light-auth");

        Node logo = Icons.waylinkLogo(96, true);
        HBox wordmark = Icons.waylinkWordmark(34, UITheme.isDark());

        Label tagline = new Label("Connect. Chat. Share");
        tagline.setStyle("-fx-font-size: 16px; -fx-font-weight: bold; -fx-text-fill: " + (UITheme.isDark() ? "#27E85A;" : "#6415D5;"));

        Label desc = new Label("Fast, encrypted messaging with real-time presence.");
        desc.getStyleClass().add("login-subtitle");
        desc.setWrapText(true);

        // Choose Language selector
        Label langLbl = new Label("Choose Language");
        langLbl.setStyle("-fx-font-size: 12px; -fx-font-weight: bold; -fx-text-fill: #9CA3AF;");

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
                setStyle("-fx-text-fill: " + (UITheme.isDark() ? "#F5F5F7;" : "#111111;"));
            }
        });
        langBox.valueProperty().addListener((obs, o, n) -> {
            if (n != null) {
                onLanguageChange.accept(n);
            }
        });

        VBox langWrap = new VBox(6, langLbl, langBox);
        langWrap.setAlignment(Pos.CENTER_LEFT);
        langWrap.setPadding(new Insets(6, 0, 2, 0));

        Button signInBtn = new Button("Sign In");
        signInBtn.getStyleClass().add("primary-btn");
        signInBtn.setMaxWidth(Double.MAX_VALUE);
        signInBtn.setOnAction(e -> onSignIn.run());

        Button signUpBtn = new Button("Create Account");
        signUpBtn.getStyleClass().add("secondary-btn");
        signUpBtn.setMaxWidth(Double.MAX_VALUE);
        signUpBtn.setOnAction(e -> onSignUp.run());

        VBox buttons = new VBox(10, signInBtn, signUpBtn);
        buttons.setPadding(new Insets(6, 0, 0, 0));

        VBox card = new VBox(14, logo, wordmark, tagline, desc, langWrap, buttons);
        card.getStyleClass().add("login-card");
        card.setAlignment(Pos.CENTER);
        card.setPadding(new Insets(34, 36, 32, 36));
        card.setMaxWidth(420);
        card.setMaxHeight(540);

        getChildren().add(card);
    }
}
