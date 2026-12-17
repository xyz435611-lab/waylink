package chatapp;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.*;
import javafx.stage.Popup;
import javafx.stage.Window;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;

/**
 * Categorized Noto Emoji picker displaying 12 emojis per row and 8 visible rows,
 * scaling proportionally with the application window.
 */
public class EmojiPicker {

    private static final int COLS = 12;
    private static final int VISIBLE_ROWS = 8;

    private static final LinkedHashMap<String, List<String>> CATEGORIES = new LinkedHashMap<>();

    static {
        loadEmojis();
    }

    private static void loadEmojis() {
        try (InputStream is = EmojiPicker.class.getResourceAsStream("emojis.txt")) {
            if (is == null) return;
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    int sep = line.indexOf('|');
                    if (sep <= 0) continue;
                    String cat = line.substring(0, sep).trim();
                    String rest = line.substring(sep + 1).trim();
                    if (rest.isEmpty()) continue;
                    List<String> list = Arrays.asList(rest.split("\\s+"));
                    CATEGORIES.put(cat, list);
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static void show(javafx.scene.Node anchor, boolean darkMode, Consumer<String> onEmojiSelected) {
        if (CATEGORIES.isEmpty()) return;
        Window win = anchor.getScene() != null ? anchor.getScene().getWindow() : null;
        if (win == null) return;

        Popup popup = new Popup();
        popup.setAutoHide(true);

        // Proportional sizing relative to window (min 440x330, scales with window)
        double winW = win.getWidth() > 0 ? win.getWidth() : 980;
        double winH = win.getHeight() > 0 ? win.getHeight() : 680;
        double pickerW = Math.max(430, Math.min(640, winW * 0.48));
        double cellSize = (pickerW - 42) / COLS;
        double pickerH = Math.max(320, cellSize * VISIBLE_ROWS + 92);

        VBox root = new VBox(8);
        root.getStyleClass().addAll("app-root", "emoji-picker-box");
        if (darkMode) root.getStyleClass().add("dark-theme");
        if (anchor.getScene().getStylesheets() != null) {
            root.getStylesheets().addAll(anchor.getScene().getStylesheets());
        }
        root.setPadding(new Insets(10));
        root.setPrefSize(pickerW, pickerH);
        root.setMaxSize(pickerW, pickerH);

        Label catTitle = new Label();
        catTitle.getStyleClass().add("row-title");
        catTitle.setStyle("-fx-font-size: 12px;");

        GridPane grid = new GridPane();
        grid.setHgap(2);
        grid.setVgap(2);
        grid.setAlignment(Pos.TOP_CENTER);

        ScrollPane gridScroll = new ScrollPane(grid);
        gridScroll.setFitToWidth(true);
        gridScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        gridScroll.setPrefViewportHeight(cellSize * VISIBLE_ROWS + 12);
        VBox.setVgrow(gridScroll, Priority.ALWAYS);

        HBox tabBar = new HBox(4);
        tabBar.setAlignment(Pos.CENTER_LEFT);
        ScrollPane tabScroll = new ScrollPane(tabBar);
        tabScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        tabScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        tabScroll.setFitToHeight(true);
        tabScroll.setMinHeight(34);

        List<Button> tabButtons = new ArrayList<>();
        Runnable[] selectFirst = new Runnable[1];

        for (String cat : CATEGORIES.keySet()) {
            String shortName = cat.contains("&") ? cat.substring(0, cat.indexOf('&')).trim() : cat;
            Button tabBtn = new Button(shortName);
            tabBtn.getStyleClass().add("emoji-cat-btn");
            tabButtons.add(tabBtn);

            Runnable openCat = () -> {
                for (Button b : tabButtons) {
                    b.getStyleClass().removeAll("emoji-cat-btn", "emoji-cat-btn-active");
                    b.getStyleClass().add(b == tabBtn ? "emoji-cat-btn-active" : "emoji-cat-btn");
                }
                catTitle.setText(cat);
                grid.getChildren().clear();
                List<String> list = CATEGORIES.get(cat);
                double fontSize = Math.max(15, Math.min(24, cellSize * 0.54));
                for (int i = 0; i < list.size(); i++) {
                    String em = list.get(i);
                    Button eb = new Button(em);
                    eb.getStyleClass().add("emoji-cell-btn");
                    eb.setPrefSize(cellSize, cellSize);
                    eb.setMinSize(cellSize, cellSize);
                    eb.setMaxSize(cellSize, cellSize);
                    eb.setStyle("-fx-font-size: " + String.format(Locale.US, "%.1f", fontSize) + "px;");
                    eb.setOnAction(ev -> onEmojiSelected.accept(em));
                    grid.add(eb, i % COLS, i / COLS);
                }
                gridScroll.setVvalue(0);
            };
            tabBtn.setOnAction(e -> openCat.run());
            if (selectFirst[0] == null) selectFirst[0] = openCat;
            tabBar.getChildren().add(tabBtn);
        }

        if (selectFirst[0] != null) selectFirst[0].run();
        root.getChildren().addAll(tabScroll, catTitle, gridScroll);
        popup.getContent().add(root);

        javafx.geometry.Bounds b = anchor.localToScreen(anchor.getBoundsInLocal());
        double x = Math.max(win.getX() + 12, b.getMaxX() - pickerW);
        double y = Math.max(win.getY() + 12, b.getMinY() - pickerH - 8);
        popup.show(win, x, y);
    }
}
