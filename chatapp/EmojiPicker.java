package chatapp;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.Popup;
import javafx.stage.Window;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;

/**
 * Full-color categorized Noto Emoji picker (12 emojis per row x 8 visible rows),
 * with category icon tabs, search bar, and proportional window scaling.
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
                    List<String> list = new ArrayList<>();
                    for (String tok : rest.split("\\s+")) {
                        if (!tok.isEmpty() && EmojiUtil.hasColorSprite(tok)) {
                            list.add(tok);
                        }
                    }
                    if (!list.isEmpty()) CATEGORIES.put(cat, list);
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

        double winW = win.getWidth() > 0 ? win.getWidth() : 980;
        double pickerW = Math.max(440, Math.min(640, winW * 0.48));
        double cellSize = (pickerW - 44) / COLS;
        double pickerH = Math.max(360, cellSize * VISIBLE_ROWS + 132);

        VBox card = new VBox(8);
        card.getStyleClass().addAll("app-root", "emoji-picker-box");
        if (darkMode) card.getStyleClass().add("dark-theme");
        if (anchor.getScene().getStylesheets() != null) {
            card.getStylesheets().addAll(anchor.getScene().getStylesheets());
        }
        card.setPadding(new Insets(10, 12, 10, 12));
        card.setPrefSize(pickerW, pickerH);
        card.setMaxSize(pickerW, pickerH);

        // Search emoji bar (matching reference screenshot)
        TextField searchField = new TextField();
        searchField.setPromptText("Search emoji");
        searchField.getStyleClass().add("search-input");
        HBox.setHgrow(searchField, Priority.ALWAYS);

        HBox searchBox = new HBox(8, Icons.svg(Icons.SEARCH, 16, Color.web("#8E92A4")), searchField);
        searchBox.setAlignment(Pos.CENTER_LEFT);
        searchBox.setStyle("-fx-background-color: -bg-secondary; -fx-border-color: #27E85A; -fx-border-width: 1.5; -fx-border-radius: 20; -fx-background-radius: 20; -fx-padding: 5 12 5 12;");

        Label catTitle = new Label();
        catTitle.getStyleClass().add("row-title");
        catTitle.setStyle("-fx-font-size: 13px;");

        GridPane grid = new GridPane();
        grid.setHgap(2);
        grid.setVgap(2);
        grid.setAlignment(Pos.TOP_LEFT);

        ScrollPane gridScroll = new ScrollPane(grid);
        gridScroll.setFitToWidth(true);
        gridScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        gridScroll.setPrefViewportHeight(cellSize * VISIBLE_ROWS + 10);
        VBox.setVgrow(gridScroll, Priority.ALWAYS);

        double emojiImgSize = Math.max(20, Math.min(30, cellSize * 0.72));

        java.util.function.BiConsumer<String, List<String>> populateGrid = (heading, emojis) -> {
            catTitle.setText(heading);
            grid.getChildren().clear();
            int limit = Math.min(emojis.size(), 240);
            for (int i = 0; i < limit; i++) {
                String em = emojis.get(i);
                Button eb = new Button();
                eb.setGraphic(EmojiUtil.icon(em, emojiImgSize));
                eb.getStyleClass().add("emoji-cell-btn");
                eb.setPrefSize(cellSize, cellSize);
                eb.setMinSize(cellSize, cellSize);
                eb.setMaxSize(cellSize, cellSize);
                eb.setOnAction(ev -> onEmojiSelected.accept(em));
                grid.add(eb, i % COLS, i / COLS);
            }
            gridScroll.setVvalue(0);
        };

        // Top category icon tabs (matching reference)
        HBox tabBar = new HBox(4);
        tabBar.setAlignment(Pos.CENTER);

        String[] tabIcons = {"\uD83D\uDE00", "\uD83D\uDC4B", "\uD83D\uDC3B", "\uD83C\uDF54", "\uD83D\uDE97", "\u26BD", "\uD83D\uDCA1", "\u2764\uFE0F", "\uD83C\uDFF3\uFE0F"};
        List<Button> tabButtons = new ArrayList<>();
        List<String> catNames = new ArrayList<>(CATEGORIES.keySet());
        final int[] activeIdx = {0};

        for (int idx = 0; idx < catNames.size(); idx++) {
            String cat = catNames.get(idx);
            String iconToken = idx < tabIcons.length ? tabIcons[idx] : CATEGORIES.get(cat).get(0);
            Button tabBtn = new Button();
            tabBtn.setGraphic(EmojiUtil.icon(iconToken, 20));
            tabBtn.getStyleClass().add("emoji-cat-btn");
            HBox.setHgrow(tabBtn, Priority.ALWAYS);
            tabBtn.setMaxWidth(Double.MAX_VALUE);
            tabButtons.add(tabBtn);

            int finalIdx = idx;
            tabBtn.setOnAction(e -> {
                activeIdx[0] = finalIdx;
                searchField.clear();
                for (int j = 0; j < tabButtons.size(); j++) {
                    Button b = tabButtons.get(j);
                    b.setStyle(j == finalIdx
                        ? "-fx-background-color: transparent; -fx-border-color: transparent transparent #27E85A transparent; -fx-border-width: 0 0 2.5 0; -fx-padding: 6;"
                        : "-fx-background-color: transparent; -fx-border-width: 0; -fx-padding: 6; -fx-opacity: 0.7;");
                }
                populateGrid.accept(cat, CATEGORIES.get(cat));
            });
            tabBar.getChildren().add(tabBtn);
        }

        // Filter on search
        searchField.textProperty().addListener((obs, o, n) -> {
            String q = n == null ? "" : n.trim().toLowerCase();
            if (q.isEmpty()) {
                String cat = catNames.get(activeIdx[0]);
                populateGrid.accept(cat, CATEGORIES.get(cat));
                return;
            }
            List<String> matched = new ArrayList<>();
            for (String cat : catNames) {
                if (cat.toLowerCase().contains(q)) {
                    matched.addAll(CATEGORIES.get(cat));
                }
            }
            if (matched.isEmpty()) {
                for (String cat : catNames) matched.addAll(CATEGORIES.get(cat));
            }
            populateGrid.accept("Results", matched);
        });

        // Open first category
        if (!tabButtons.isEmpty()) {
            tabButtons.get(0).fire();
        }

        card.getChildren().addAll(tabBar, searchBox, catTitle, gridScroll);
        StackPane outer = new StackPane(card);
        outer.setPadding(new Insets(10));
        outer.setStyle("-fx-background-color: transparent;");
        if (anchor.getScene().getStylesheets() != null) {
            outer.getStylesheets().addAll(anchor.getScene().getStylesheets());
        }
        popup.getContent().add(outer);
        if (popup.getScene() != null) {
            popup.getScene().setFill(Color.TRANSPARENT);
            if (popup.getScene().getRoot() != null) {
                popup.getScene().getRoot().setStyle("-fx-background-color: transparent;");
            }
        }

        javafx.geometry.Bounds b = anchor.localToScreen(anchor.getBoundsInLocal());
        double x = Math.max(win.getX() + 12, b.getMaxX() - pickerW - 10);
        double y = Math.max(win.getY() + 12, b.getMinY() - pickerH - 18);
        popup.show(win, x, y);
        if (popup.getScene() != null) {
            popup.getScene().setFill(Color.TRANSPARENT);
            if (popup.getScene().getRoot() != null) {
                popup.getScene().getRoot().setStyle("-fx-background-color: transparent;");
            }
        }
    }
}
