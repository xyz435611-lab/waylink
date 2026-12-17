package chatapp;

import javafx.scene.Scene;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;

import java.net.URL;

public class ThemeHelper {

    public static void styleScene(Scene scene, boolean darkMode) {
        if (scene == null) return;
        URL css = ThemeHelper.class.getResource("styles.css");
        if (css != null) {
            String form = css.toExternalForm();
            if (!scene.getStylesheets().contains(form)) {
                scene.getStylesheets().add(form);
            }
        }
        if (scene.getRoot() != null) {
            if (!scene.getRoot().getStyleClass().contains("app-root")) {
                scene.getRoot().getStyleClass().add("app-root");
            }
            if (darkMode) {
                if (!scene.getRoot().getStyleClass().contains("dark-theme")) {
                    scene.getRoot().getStyleClass().add("dark-theme");
                }
            } else {
                scene.getRoot().getStyleClass().remove("dark-theme");
            }
        }
    }

    public static void styleDialog(Dialog<?> dialog, boolean darkMode) {
        if (dialog == null) return;
        DialogPane pane = dialog.getDialogPane();
        URL css = ThemeHelper.class.getResource("styles.css");
        if (css != null) {
            String form = css.toExternalForm();
            if (!pane.getStylesheets().contains(form)) {
                pane.getStylesheets().add(form);
            }
        }
        if (!pane.getStyleClass().contains("app-root")) {
            pane.getStyleClass().add("app-root");
        }
        if (darkMode) {
            if (!pane.getStyleClass().contains("dark-theme")) {
                pane.getStyleClass().add("dark-theme");
            }
        } else {
            pane.getStyleClass().remove("dark-theme");
        }
        dialog.setOnShown(e -> {
            if (pane.getScene() != null) {
                styleScene(pane.getScene(), darkMode);
                if (pane.getScene().getWindow() instanceof javafx.stage.Stage st) {
                    st.getIcons().setAll(Icons.renderWaylinkTaskbarIcon(32), Icons.renderWaylinkTaskbarIcon(128));
                }
            }
        });
    }
}
