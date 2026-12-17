package chatapp;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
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

import java.net.URL;
import java.util.function.Consumer;

/**
 * Custom Switch control rendered with Swich_On.svg styling and Switch_Off.png.
 */
public class ToggleSwitch extends HBox {

    private boolean selected;
    private final StackPane switchBox = new StackPane();
    private Consumer<Boolean> onToggle;

    private static Image offImage;

    static {
        URL url = ToggleSwitch.class.getResource("Switch_Off.png");
        if (url != null) {
            offImage = new Image(url.toExternalForm());
        }
    }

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

        switchBox.setMinSize(48, 26);
        switchBox.setPrefSize(48, 26);
        switchBox.setMaxSize(48, 26);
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

    private void renderState() {
        switchBox.getChildren().clear();
        if (selected) {
            LinearGradient trackGrad = new LinearGradient(1, 0, 0, 1, true, CycleMethod.NO_CYCLE,
                new Stop(0, Color.web("#2ce24e")),
                new Stop(1, Color.web("#1abe39"))
            );
            Rectangle track = new Rectangle(48, 26);
            track.setArcWidth(26);
            track.setArcHeight(26);
            track.setFill(trackGrad);
            track.setStroke(Color.web("#1ed841"));
            track.setStrokeWidth(1);

            LinearGradient knobGrad = new LinearGradient(0, 0, 1, 1, true, CycleMethod.NO_CYCLE,
                new Stop(0, Color.web("#ffffff")),
                new Stop(1, Color.web("#e5e7eb"))
            );
            Circle thumb = new Circle(10.5, knobGrad);
            thumb.setTranslateX(11);
            StackPane.setAlignment(thumb, Pos.CENTER);

            switchBox.getChildren().addAll(track, thumb);
        } else {
            Rectangle pillBg = new Rectangle(48, 26);
            pillBg.setArcWidth(26);
            pillBg.setArcHeight(26);
            pillBg.setFill(Color.web("#3A3D4A"));
            pillBg.setStroke(Color.web("#525564"));
            pillBg.setStrokeWidth(1);

            if (offImage != null && !offImage.isError()) {
                ImageView iv = new ImageView(offImage);
                iv.setFitWidth(48);
                iv.setFitHeight(26);
                iv.setPreserveRatio(true);
                switchBox.getChildren().addAll(pillBg, iv);
            } else {
                Circle thumb = new Circle(10.5, Color.web("#E5E7EB"));
                thumb.setTranslateX(-11);
                StackPane.setAlignment(thumb, Pos.CENTER);
                switchBox.getChildren().addAll(pillBg, thumb);
            }
        }
    }
}
