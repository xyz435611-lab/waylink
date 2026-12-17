package chatapp;

import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;

import java.net.URL;
import java.util.List;

/**
 * Tracks the active dark/light theme so that popups, dialogs and alerts
 * created outside the main scene can be styled consistently.
 */
public class UITheme {

    private static final String STYLESHEET = "chatapp/styles.css";
    private static boolean dark = true;

    private UITheme() {}

    public static void setDark(boolean isDark) {
        dark = isDark;
    }

    public static boolean isDark() {
        return dark;
    }

    public static String stylesheetUrl() {
        URL css = UITheme.class.getResource("styles.css");
        return css != null ? css.toExternalForm() : null;
    }

    public static void apply(Parent root) {
        if (root == null) return;
        List<String> classes = root.getStyleClass();
        if (!classes.contains("app-root")) classes.add("app-root");
        classes.remove("dark-theme");
        if (dark) classes.add("dark-theme");
    }

    public static Scene themedScene(Parent root, double width, double height) {
        apply(root);
        Scene scene = new Scene(root, width, height);
        String css = stylesheetUrl();
        if (css != null) scene.getStylesheets().add(css);
        return scene;
    }

    public static void themeDialog(Dialog<?> dialog) {
        if (dialog == null || dialog.getDialogPane() == null) return;
        themePane(dialog.getDialogPane());
    }

    public static void themeAlert(Alert alert) {
        if (alert == null || alert.getDialogPane() == null) return;
        themePane(alert.getDialogPane());
    }

    private static void themePane(Parent pane) {
        apply(pane);
        String css = stylesheetUrl();
        if (css != null && !pane.getStylesheets().contains(css)) {
            pane.getStylesheets().add(css);
        }
    }

    public static Alert info(String title, String message) {
        Alert a = new Alert(Alert.AlertType.INFORMATION, message, ButtonType.OK);
        a.setTitle(title);
        a.setHeaderText(null);
        themeAlert(a);
        return a;
    }

    public static Alert warn(String message) {
        Alert a = new Alert(Alert.AlertType.WARNING, message, ButtonType.OK);
        a.setHeaderText(null);
        themeAlert(a);
        return a;
    }

    public static Alert error(String message) {
        Alert a = new Alert(Alert.AlertType.ERROR, message, ButtonType.OK);
        a.setHeaderText(null);
        themeAlert(a);
        return a;
    }

    public static void iconify(Node n) {
        // placeholder for future shared icon styling
    }
}
