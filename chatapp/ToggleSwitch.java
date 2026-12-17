package chatapp;

import javafx.geometry.Pos;
import javafx.scene.Group;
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

        switchBox.setMinSize(46, 25);
        switchBox.setPrefSize(46, 25);
        switchBox.setMaxSize(46, 25);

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
            // Exact Switch_On.svg colors & pill geometry
            LinearGradient trackGrad = new LinearGradient(1, 0, 0, 1, true, CycleMethod.NO_CYCLE,
                new Stop(0, Color.web("#2ce24e")),
                new Stop(1, Color.web("#1abe39"))
            );
            Rectangle track = new Rectangle(46, 25);
            track.setArcWidth(25);
            track.setArcHeight(25);
            track.setFill(trackGrad);
            track.setStroke(Color.web("#1ed841"));
            track.setStrokeWidth(1);

            LinearGradient knobGrad = new LinearGradient(0, 0, 1, 1, true, CycleMethod.NO_CYCLE,
                new Stop(0, Color.web("#ffffff")),
                new Stop(1, Color.web("#c2c2c2"))
            );
            Circle thumb = new Circle(10.5, knobGrad);
            thumb.setTranslateX(10);

            switchBox.getChildren().add(new Group(track, thumb));
        } else if (offImage != null && !offImage.isError()) {
            ImageView iv = new ImageView(offImage);
            iv.setFitWidth(46);
            iv.setFitHeight(25);
            iv.setPreserveRatio(true);
            switchBox.getChildren().add(iv);
        } else {
            Rectangle track = new Rectangle(46, 25, Color.web("#52525B"));
            track.setArcWidth(25);
            track.setArcHeight(25);
            Circle thumb = new Circle(10.5, Color.WHITE);
            thumb.setTranslateX(-10);
            switchBox.getChildren().add(new Group(track, thumb));
        }
    }
}
