package chatapp;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.effect.DropShadow;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Rectangle;

import java.util.function.Consumer;

/**
 * Custom Switch control rendered from Switch_On.svg and Switch_Off.svg.
 */
public final class ToggleSwitch extends HBox {

    private boolean selected;
    private final StackPane switchBox = new StackPane();
    private Consumer<Boolean> onToggle;

    public ToggleSwitch(String labelText, boolean initialSelected) {
        this.selected = initialSelected;
        setAlignment(Pos.CENTER_LEFT);
        setSpacing(12);
        setStyle("-fx-cursor: hand;");

        Label lbl = new Label(labelText);
        lbl.getStyleClass().add("row-title");
        lbl.setStyle("-fx-font-weight: normal;");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        switchBox.setMinSize(48, 24);
        switchBox.setPrefSize(48, 24);
        switchBox.setMaxSize(48, 24);
        switchBox.setAlignment(Pos.CENTER);

        getChildren().addAll(lbl, spacer, switchBox);
        renderState();

        setOnMouseClicked(e -> {
            this.selected = !this.selected;
            renderState();
            if (onToggle != null) onToggle.accept(this.selected);
        });
    }

    public boolean isSelected() {
        return selected;
    }

    public void setSelected(boolean selected) {
        this.selected = selected;
        renderState();
    }

    public void setOnToggle(Consumer<Boolean> onToggle) {
        this.onToggle = onToggle;
    }

    public void refreshTheme() {
        renderState();
    }

    private void renderState() {
        switchBox.getChildren().clear();
        if (selected) {
            // Exact Switch_On.svg (300x150 scaled to 48x24)
            LinearGradient trackGrad = new LinearGradient(0, 0, 1, 1, true, CycleMethod.NO_CYCLE,
                new Stop(0, Color.web("#38d948")),
                new Stop(1, Color.web("#19b82d"))
            );
            Rectangle track = new Rectangle(48, 24);
            track.setArcWidth(24);
            track.setArcHeight(24);
            track.setFill(trackGrad);

            LinearGradient knobGrad = new LinearGradient(0.2, 0.15, 0.9, 0.9, true, CycleMethod.NO_CYCLE,
                new Stop(0, Color.web("#ffffff")),
                new Stop(0.7, Color.web("#f8faf9")),
                new Stop(1, Color.web("#e3e8e5"))
            );
            Circle thumb = new Circle(11.4, knobGrad);
            thumb.setEffect(new DropShadow(2.5, -0.5, 0.5, Color.web("#0a5c14", 0.35)));
            thumb.setTranslateX(12);
            StackPane.setAlignment(thumb, Pos.CENTER);

            switchBox.getChildren().addAll(track, thumb);
        } else {
            // Exact Switch_Off.svg (outline pill + outline circle, themed for dark/light mode)
            Color strokeColor = UITheme.isDark() ? Color.web("#9CA3AF") : Color.web("#111111");
            Rectangle track = new Rectangle(44.8, 20.8);
            track.setArcWidth(20.8);
            track.setArcHeight(20.8);
            track.setFill(Color.TRANSPARENT);
            track.setStroke(strokeColor);
            track.setStrokeWidth(1.6);

            Circle thumb = new Circle(10.2, Color.TRANSPARENT);
            thumb.setStroke(strokeColor);
            thumb.setStrokeWidth(1.6);
            thumb.setTranslateX(-12);
            StackPane.setAlignment(thumb, Pos.CENTER);

            switchBox.getChildren().addAll(track, thumb);
        }
    }
}
