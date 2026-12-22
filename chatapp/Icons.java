package chatapp;

import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.RadialGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.SVGPath;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Vector SVG icon factory (Material / iOS style 24x24 viewBox paths)
 * and circular avatar helpers.
 */
public class Icons {

    // Core 4-menu & chat action SVG paths (24x24 grid)
    public static final String CHAT_BUBBLE =
        "M20 2H4c-1.1 0-2 .9-2 2v18l4-4h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2z";

    public static final String CONTACTS_GROUP =
        "M16 11c1.66 0 2.99-1.34 2.99-3S17.66 5 16 5c-1.66 0-3 1.34-3 3s1.34 3 3 3zm-8 0c1.66 0 2.99-1.34 2.99-3S9.66 5 8 5C6.34 5 5 6.34 5 8s1.34 3 3 3zm0 2c-2.33 0-7 1.17-7 3.5V19h14v-2.5c0-2.33-4.67-3.5-7-3.5zm8 0c-.29 0-.62.02-.97.05 1.16.84 1.97 1.97 1.97 3.45V19h6v-2.5c0-2.33-4.67-3.5-7-3.5z";

    public static final String SETTINGS_GEAR =
        "M19.43 12.98c.04-.32.07-.64.07-.98s-.03-.66-.07-.98l2.11-1.65c.19-.15.24-.42.12-.64l-2-3.46c-.12-.22-.39-.3-.61-.22l-2.49 1c-.52-.4-1.08-.73-1.69-.98l-.38-2.65C14.46 2.18 14.25 2 14 2h-4c-.25 0-.46.18-.49.42l-.38 2.65c-.61.25-1.17.59-1.69.98l-2.49-1c-.23-.09-.49 0-.61.22l-2 3.46c-.13.22-.07.49.12.64l2.11 1.65c-.04.32-.07.65-.07.98s.03.66.07.98l-2.11 1.65c-.19.15-.24.42-.12.64l2 3.46c.12.22.39.3.61.22l2.49-1c.52.4 1.08.73 1.69.98l.38 2.65c.03.24.24.42.49.42h4c.25 0 .46-.18.49-.42l.38-2.65c.61-.25 1.17-.59 1.69-.98l2.49 1c.23.09.49 0 .61-.22l2-3.46c.12-.22.07-.49-.12-.64l-2.11-1.65zM12 15.5c-1.93 0-3.5-1.57-3.5-3.5s1.57-3.5 3.5-3.5 3.5 1.57 3.5 3.5-1.57 3.5-3.5 3.5z";

    public static final String PROFILE_CIRCLE =
        "M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2m0 3c1.66 0 3 1.34 3 3s-1.34 3-3 3-3-1.34-3-3 1.34-3 3-3m0 14.2c-2.5 0-4.71-1.28-6-3.22.03-1.99 4-3.08 6-3.08 1.99 0 5.97 1.09 6 3.08-1.29 1.94-3.5 3.22-6 3.22z";

    public static final String SEARCH =
        "M15.5 14h-.79l-.28-.27C15.41 12.59 16 11.11 16 9.5 16 5.91 13.09 3 9.5 3S3 5.91 3 9.5 5.91 16 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z";

    public static final String SEND =
        "M2.01 21L23 12 2.01 3 2 10l15 2-15 2z";

    public static final String ATTACH_FILE =
        "M16.5 6v11.5c0 2.21-1.79 4-4 4s-4-1.79-4-4V5c0-1.38 1.12-2.5 2.5-2.5s2.5 1.12 2.5 2.5v10.5c0 .55-.45 1-1 1s-1-.45-1-1V6H10v9.5c0 1.38 1.12 2.5 2.5 2.5s2.5-1.12 2.5-2.5V5c0-2.21-1.79-4-4-4S7 2.79 7 5v12.5c0 3.04 2.46 5.5 5.5 5.5s5.5-2.46 5.5-5.5V6h-1.5z";

    public static final String MIC =
        "M12 14c1.66 0 3-1.34 3-3V5c0-1.66-1.34-3-3-3S9 3.34 9 5v6c0 1.66 1.34 3 3 3z M17 11c0 2.76-2.24 5-5 5s-5-2.24-5-5H5c0 3.53 2.61 6.43 6 6.92V21h2v-3.08c3.39-.49 6-3.39 6-6.92h-2z";

    public static final String CALL =
        "M6.62 10.79c1.44 2.83 3.76 5.15 6.59 6.59l2.2-2.2c.27-.27.67-.36 1.02-.24 1.12.37 2.33.57 3.57.57.55 0 1 .45 1 1V20c0 .55-.45 1-1 1-9.39 0-17-7.61-17-17 0-.55.45-1 1-1h3.5c.55 0 1 .45 1 1 0 1.25.2 2.45.57 3.57.11.35.03.74-.25 1.02l-2.2 2.2z";

    public static final String VIDEO_CALL =
        "M17 10.5V7c0-.55-.45-1-1-1H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.55 0 1-.45 1-1v-3.5l4 4v-11l-4 4z";

    public static final String PLAY =
        "M8 5v14l11-7z";

    public static final String PAUSE =
        "M6 19h4V5H6v14zm8-14v14h4V5h-4z";

    public static final String DELETE_TRASH =
        "M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z";

    public static final String SEND_OUTLINE =
        "M3.5 4.5L20.8 11.3C21.4 11.54 21.4 12.46 20.8 12.7L3.5 19.5C2.85 19.76 2.25 19.12 2.55 18.49L5.6 12L2.55 5.51C2.25 4.88 2.85 4.24 3.5 4.5Z";

    public static final String REPLY_ARROW =
        "M10 18L4 12L10 6V10.2C15.5 10.2 19.5 12.6 20.5 18.5C18.6 15.6 15.6 14.3 10 14.3V18Z";

    public static final String CHEVRON_RIGHT =
        "M10 6L8.59 7.41 13.17 12l-4.58 4.59L10 18l6-6z";

    public static final String CHEVRON_LEFT =
        "M15.41 7.41L14 6l-6 6 6 6 1.41-1.41L10.83 12z";

    public static final String ARROW_DOWN =
        "M7.41 8.59L12 13.17l4.59-4.58L18 10l-6 6-6-6 1.41-1.41z";

    public static final String PLUS =
        "M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z";

    public static final String BOOKMARK =
        "M17 3H7c-1.1 0-1.99.9-1.99 2L5 21l7-3 7 3V5c0-1.1-.9-2-2-2z";

    public static final String BELL =
        "M12 22c1.1 0 2-.9 2-2h-4c0 1.1.89 2 2 2zm6-6v-5c0-3.07-1.64-5.64-4.5-6.32V4c0-.83-.67-1.5-1.5-1.5s-1.5.67-1.5 1.5v.68C7.63 5.36 6 7.92 6 11v5l-2 2v1h16v-1l-2-2z";

    public static final String LOCK =
        "M18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zm-6 9c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2zm3.1-9H8.9V6c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2z";

    public static final String STORAGE =
        "M2 20h20v-4H2v4zm2-3h2v2H4v-2zM2 4v4h20V4H2zm4 3H4V5h2v2zm-4 7h20v-4H2v4zm2-3h2v2H4v-2z";

    public static final String BRUSH =
        "M7 14c-1.66 0-3 1.34-3 3 0 1.31-1.16 2-2 2 .92 1.22 2.49 2 4 2 2.21 0 4-1.79 4-4 0-1.66-1.34-3-3-3zm13.71-9.37l-1.34-1.34c-.39-.39-1.02-.39-1.41 0L9 12.25 11.75 15l8.96-8.96c.39-.39.39-1.02 0-1.41z";

    public static final String EMOJI =
        "M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm3.5-9c.83 0 1.5-.67 1.5-1.5S16.33 8 15.5 8 14 8.67 14 9.5s.67 1.5 1.5 1.5zm-7 0c.83 0 1.5-.67 1.5-1.5S9.33 8 8.5 8 7 8.67 7 9.5 7.67 11 8.5 11zm3.5 6.5c2.33 0 4.31-1.46 5.11-3.5H6.89c.8 2.04 2.78 3.5 5.11 3.5z";

    public static final String STICKER =
        "M18.5 3h-13C4.12 3 3 4.12 3 5.5v13C3 19.88 4.12 21 5.5 21H15l6-6V5.5C21 4.12 19.88 3 18.5 3zM15 19.5V15h4.5L15 19.5z";

    public static final String NEW_CHAT =
        "M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04c.39-.39.39-1.02 0-1.41l-2.34-2.34c-.39-.39-1.02-.39-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z";

    public static final String LOGOUT =
        "M17 7l-1.41 1.41L18.17 11H8v2h10.17l-2.58 2.58L17 17l5-5zM4 5h8V3H4c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h8v-2H4V5z";

    public static final String PIN =
        "M16 12V4h1V2H7v2h1v8l-2 2v2h5.2v6h1.6v-6H18v-2l-2-2z";

    public static final String FORWARD =
        "M12 8V4l8 8-8 8v-4H4V8z";

    public static final String GROUP_ADD =
        "M15 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm-9-2V7H4v3H1v2h3v3h2v-3h3v-2H6zm9 4c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z";

    public static final String MUSIC =
        "M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z";

    public static final String DOC =
        "M14 2H6c-1.1 0-1.99.9-1.99 2L4 20c0 1.1.89 2 1.99 2H18c1.1 0 2-.9 2-2V8l-6-6zm2 16H8v-2h8v2zm0-4H8v-2h8v2zm-3-5V3.5L18.5 9H13z";

    public static final String LINK =
        "M3.9 12c0-1.71 1.39-3.1 3.1-3.1h4V7H7c-2.76 0-5 2.24-5 5s2.24 5 5 5h4v-1.9H7c-1.71 0-3.1-1.39-3.1-3.1zM8 13h8v-2H8v2zm9-6h-4v1.9h4c1.71 0 3.1 1.39 3.1 3.1s-1.39 3.1-3.1 3.1h-4V17h4c2.76 0 5-2.24 5-5s-2.24-5-5-5z";

    public static final String BLOCK =
        "M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zM4 12c0-4.42 3.58-8 8-8 1.85 0 3.55.63 4.9 1.69L5.69 16.9C4.63 15.55 4 13.85 4 12zm8 8c-1.85 0-3.55-.63-4.9-1.69L18.31 7.1C19.37 8.45 20 10.15 20 12c0 4.42-3.58 8-8 8z";

    public static final String DEVICES =
        "M4 6h18V4H4c-1.1 0-2 .9-2 2v11H0v3h14v-3H4V6zm19 2h-6c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h6c.55 0 1-.45 1-1V9c0-.55-.45-1-1-1zm-1 9h-4v-7h4v7z";

    public static final String SWITCH_ACCOUNT =
        "M6.99 11L3 15l3.99 4v-3H14v-2H6.99v-3zM21 9l-3.99-4v3H10v2h7.01v3L21 9z";

    public static final String CLOSE =
        "M19 6.41L17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z";

    public static final String MIC_OFF =
        "M19 11h-1.7c0 .74-.16 1.43-.43 2.05l1.23 1.23c.56-.98.9-2.09.9-3.28zm-4.02.17c0-.06.02-.11.02-.17V5c0-1.66-1.34-3-3-3S9 3.34 9 5v.18l5.98 5.99zM4.27 3L3 4.27l6.01 6.01V11c0 1.66 1.33 3 2.99 3 .22 0 .44-.03.65-.08l1.66 1.66c-.71.33-1.5.52-2.31.52-2.76 0-5.3-2.1-5.3-5.1H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c.91-.13 1.77-.45 2.54-.9L19.73 21 21 19.73 4.27 3z";

    public static final String VIDEO_OFF =
        "M21 6.5l-4 4V7c0-.55-.45-1-1-1H9.82L21 17.18V6.5zM3.27 2L2 3.27 4.73 6H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.21 0 .39-.08.54-.18L19.73 21 21 19.73 3.27 2z";

    public static final String VOLUME_ON =
        "M3 9v6h4l5 5V4L7 9H3zm13.5 3c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89.86 5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z";

    public static final String VOLUME_OFF =
        "M16.5 12c0-1.77-1.02-3.29-2.5-4.03v2.21l2.45 2.45c.03-.2.05-.41.05-.63zm2.5 0c0 .94-.2 1.82-.54 2.64l1.51 1.51C20.63 14.91 21 13.5 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zM4.27 3L3 4.27 7.73 9H3v6h4l5 5v-6.73l4.25 4.25c-.67.52-1.42.93-2.25 1.18v2.06c1.38-.31 2.63-.95 3.69-1.81L19.73 21 21 19.73l-9-9L4.27 3zM12 4L9.91 6.09 12 8.18V4z";

    public static final String CALL_END =
        "M12 9c-1.6 0-3.15.25-4.6.72v3.1c0 .39-.23.74-.56.9-.98.49-1.87 1.12-2.66 1.85-.18.18-.43.28-.7.28-.28 0-.53-.11-.71-.29L.29 13.08c-.18-.17-.29-.42-.29-.7 0-.28.11-.53.29-.71C3.34 8.78 7.46 7 12 7s8.66 1.78 11.71 4.67c.18.18.29.43.29.71 0 .28-.11.53-.29.71l-2.48 2.48c-.18.18-.43.29-.71.29-.27 0-.52-.11-.7-.28-.79-.74-1.69-1.36-2.67-1.85-.33-.16-.56-.5-.56-.9v-3.1C15.15 9.25 13.6 9 12 9z";

    public static Node svg(String pathData, double size, Color color) {
        SVGPath path = new SVGPath();
        path.setContent(pathData);
        path.setFill(color);
        double scale = size / 24.0;
        path.setScaleX(scale);
        path.setScaleY(scale);

        StackPane box = new StackPane(path);
        box.setMinSize(size, size);
        box.setPrefSize(size, size);
        box.setMaxSize(size, size);
        return box;
    }

    public static Node settingsBadgeIcon(String pathData, Color bgColor) {
        Rectangle bg = new Rectangle(28, 28);
        bg.setArcWidth(8);
        bg.setArcHeight(8);
        bg.setFill(bgColor);

        Node icon = svg(pathData, 16, Color.WHITE);
        StackPane stack = new StackPane(bg, icon);
        stack.setMinSize(28, 28);
        stack.setPrefSize(28, 28);
        stack.setMaxSize(28, 28);
        return stack;
    }

    public static StackPane avatar(String initials, Color color, double size, boolean online) {
        return avatar(initials, color, null, size, online);
    }

    public static StackPane avatar(String initials, Color color, String avatarPath, double size, boolean online) {
        StackPane pane = new StackPane();
        pane.setMinSize(size, size);
        pane.setPrefSize(size, size);
        pane.setMaxSize(size, size);

        boolean loadedImg = false;
        if (avatarPath != null && !avatarPath.isBlank()) {
            File f = new File(avatarPath);
            if (f.exists()) {
                Image img = new Image(f.toURI().toString(), size, size, false, true);
                if (!img.isError()) {
                    ImageView iv = new ImageView(img);
                    iv.setFitWidth(size);
                    iv.setFitHeight(size);
                    Circle clip = new Circle(size / 2.0, size / 2.0, size / 2.0);
                    iv.setClip(clip);
                    pane.getChildren().add(iv);
                    loadedImg = true;
                }
            }
        }

        if (!loadedImg) {
            Circle circle = new Circle(size / 2.0);
            circle.setFill(color);
            Label lbl = new Label(initials);
            lbl.getStyleClass().add("avatar-initials");
            lbl.setTextFill(Color.WHITE);
            lbl.setFont(Font.font("System", FontWeight.BOLD, size * 0.38));
            pane.getChildren().addAll(circle, lbl);
        }

        if (online) {
            Circle dot = new Circle(size * 0.14);
            dot.setFill(Color.web("#27E85A"));
            dot.setStroke(Color.web("#121318"));
            dot.setStrokeWidth(2);
            StackPane.setAlignment(dot, Pos.BOTTOM_RIGHT);
            pane.getChildren().add(dot);
        }
        return pane;
    }

    private static List<Image> cachedIcoImages;

    public static List<Image> loadWaylinkIcoImages() {
        if (cachedIcoImages != null) return cachedIcoImages;
        List<Image> list = new ArrayList<>();
        try (java.io.InputStream is = Icons.class.getResourceAsStream("Waylink_Logo.ico")) {
            if (is != null) {
                byte[] bytes = is.readAllBytes();
                if (bytes.length >= 6) {
                    int count = ((bytes[5] & 0xFF) << 8) | (bytes[4] & 0xFF);
                    for (int i = 0; i < count; i++) {
                        int e = 6 + i * 16;
                        if (e + 16 > bytes.length) break;
                        int w = bytes[e] & 0xFF;
                        int h = bytes[e + 1] & 0xFF;
                        if (w == 0) w = 256;
                        if (h == 0) h = 256;
                        int sz = leInt(bytes, e + 8);
                        int off = leInt(bytes, e + 12);
                        if (off + 4 > bytes.length || off + sz > bytes.length) continue;
                        if ((bytes[off] & 0xFF) == 0x89 && (bytes[off + 1] & 0xFF) == 0x50) {
                            Image img = new Image(new java.io.ByteArrayInputStream(bytes, off, sz));
                            if (!img.isError()) list.add(img);
                        } else if (leInt(bytes, off) == 40) {
                            int bpp = ((bytes[off + 15] & 0xFF) << 8) | (bytes[off + 14] & 0xFF);
                            if (bpp == 32 && off + 40 + w * h * 4 <= bytes.length) {
                                int pxOff = off + 40;
                                int[] argb = new int[w * h];
                                for (int y = 0; y < h; y++) {
                                    int srcRow = (h - 1 - y) * w * 4;
                                    for (int x = 0; x < w; x++) {
                                        int p = pxOff + srcRow + x * 4;
                                        int b = bytes[p] & 0xFF;
                                        int g = bytes[p + 1] & 0xFF;
                                        int r = bytes[p + 2] & 0xFF;
                                        int a = bytes[p + 3] & 0xFF;
                                        argb[y * w + x] = (a << 24) | (r << 16) | (g << 8) | b;
                                    }
                                }
                                WritableImage wi = new WritableImage(w, h);
                                wi.getPixelWriter().setPixels(0, 0, w, h, javafx.scene.image.PixelFormat.getIntArgbInstance(), argb, 0, w);
                                list.add(wi);
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        cachedIcoImages = list;
        return list;
    }

    private static int leInt(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }

    public static Image renderWaylinkTaskbarIcon(double size) {
        List<Image> ico = loadWaylinkIcoImages();
        if (!ico.isEmpty()) {
            Image best = ico.get(0);
            for (Image im : ico) {
                if (Math.abs(im.getWidth() - size) < Math.abs(best.getWidth() - size)) {
                    best = im;
                }
            }
            return best;
        }
        Node logo = waylinkLogo(size, true);
        javafx.scene.Scene dummy = new javafx.scene.Scene(new StackPane(logo), size, size, Color.TRANSPARENT);
        SnapshotParameters params = new SnapshotParameters();
        params.setFill(Color.TRANSPARENT);
        WritableImage img = new WritableImage((int) size, (int) size);
        return dummy.getRoot().snapshot(params, img);
    }

    public static Image renderWaylinkTaskbarIcon() {
        return renderWaylinkTaskbarIcon(128);
    }

    public static void applyStageIcon(javafx.stage.Stage stage) {
        if (stage == null) return;
        List<Image> ico = loadWaylinkIcoImages();
        if (!ico.isEmpty()) {
            stage.getIcons().setAll(ico);
        } else {
            stage.getIcons().setAll(
                renderWaylinkTaskbarIcon(16),
                renderWaylinkTaskbarIcon(32),
                renderWaylinkTaskbarIcon(64),
                renderWaylinkTaskbarIcon(128)
            );
        }
    }

    /**
     * Waylink logo rendered directly from gemini-svg.svg (500x500 viewBox).
     */
    public static Node waylinkLogo(double size, boolean withRoundedBg) {
        RadialGradient bgGrad = new RadialGradient(0, 0, 0.5, 0.45, 0.65, true, CycleMethod.NO_CYCLE,
            new Stop(0, Color.web("#222327")),
            new Stop(1, Color.web("#141518"))
        );
        LinearGradient purpleGrad = new LinearGradient(0, 1, 1, 0, true, CycleMethod.NO_CYCLE,
            new Stop(0, Color.web("#5B19C9")),
            new Stop(1, Color.web("#762AEF"))
        );
        LinearGradient topRightGrad = new LinearGradient(0, 0, 1, 1, true, CycleMethod.NO_CYCLE,
            new Stop(0, Color.web("#29FF34")),
            new Stop(0.45, Color.web("#35E048")),
            new Stop(1, Color.web("#5C6399"))
        );
        LinearGradient midPeakGrad = new LinearGradient(0.15, 0.2, 0.85, 0.95, true, CycleMethod.NO_CYCLE,
            new Stop(0, Color.web("#7128E8")),
            new Stop(0.5, Color.web("#4A899E")),
            new Stop(1, Color.web("#27EA33"))
        );
        LinearGradient foldShadowGrad = new LinearGradient(0, 1, 1, 0, true, CycleMethod.NO_CYCLE,
            new Stop(0, Color.web("#38107A")),
            new Stop(1, Color.web("#5A1EC4"))
        );
        LinearGradient brightGreenGrad = new LinearGradient(0, 0, 1, 1, true, CycleMethod.NO_CYCLE,
            new Stop(0, Color.web("#39FF40")),
            new Stop(1, Color.web("#1BD42A"))
        );
        LinearGradient bottomRightShade = new LinearGradient(0, 0, 1, 1, true, CycleMethod.NO_CYCLE,
            new Stop(0, Color.web("#3D787C")),
            new Stop(1, Color.web("#1AD828"))
        );

        SVGPath p1 = svgFill("M 168 394 L 222 308 L 245 344 C 228 338, 212 356, 198 394 Z", foldShadowGrad);
        SVGPath p2 = svgFill("M 332 446 L 498 446 L 415 304 L 385 356 L 416 394 L 362 394 Z", bottomRightShade);
        SVGPath p3 = svgFill("M 6 446 L 207 98 L 243 158 L 106 394 L 210 394 L 198 446 Z", purpleGrad);
        SVGPath p4 = svgFill("M 252 22 L 372 228 L 336 286 L 218 82 Z", topRightGrad);
        SVGPath p5 = svgFill("M 176 394 L 252 242 L 348 408 L 302 446 L 234 334 C 222 316, 206 338, 176 394 Z", midPeakGrad);
        SVGPath p6 = svgFill("M 302 446 L 415 294 L 381 242 L 269 394 Z", brightGreenGrad);
        SVGPath p7 = svgFill("M 302 446 L 498 446 L 415 304 L 332 446 Z", brightGreenGrad);
        p7.setOpacity(0.2);
        SVGPath p8 = svgFill("M 302 446 L 498 446 L 415 304 L 385 356 L 434 394 L 334 394 Z", brightGreenGrad);

        Group raw = new Group(p1, p2, p3, p4, p5, p6, p7, p8);
        double scale = (withRoundedBg ? size * 0.78 : size) / 500.0;
        raw.setScaleX(scale);
        raw.setScaleY(scale);

        StackPane wrap = new StackPane(new Group(raw));
        wrap.setMinSize(size, size);
        wrap.setPrefSize(size, size);
        wrap.setMaxSize(size, size);

        if (withRoundedBg) {
            Rectangle bg = new Rectangle(size, size);
            bg.setArcWidth(size * 0.24);
            bg.setArcHeight(size * 0.24);
            bg.setFill(bgGrad);
            bg.setStroke(Color.web("#272935"));
            bg.setStrokeWidth(Math.max(1.0, size * 0.02));
            wrap.getChildren().add(0, bg);
        }
        return wrap;
    }

    private static SVGPath svgFill(String d, javafx.scene.paint.Paint fill) {
        SVGPath path = new SVGPath();
        path.setContent(d);
        path.setFill(fill);
        return path;
    }

    public static HBox waylinkWordmark(double fontSize, boolean darkBg) {
        Label way = new Label("way");
        way.getStyleClass().add("waylink-wordmark-way");
        way.setStyle("-fx-font-family: 'Segoe UI'; -fx-font-weight: bold; -fx-font-size: " + fontSize + "px;");

        Label link = new Label("link");
        link.setStyle("-fx-font-family: 'Segoe UI'; -fx-font-weight: bold; -fx-font-size: " + fontSize + "px; -fx-text-fill: #27E85A;");

        HBox box = new HBox(0, way, link);
        box.setAlignment(Pos.CENTER);
        return box;
    }

    private static Image passShownDarkImg;
    private static Image passHiddenDarkImg;

    private static Image loadPassDarkImage(boolean shown) {
        if (shown) {
            if (passShownDarkImg == null) {
                try (java.io.InputStream is = Icons.class.getResourceAsStream("Password_shown_Dark_Mode.png")) {
                    if (is != null) passShownDarkImg = new Image(is, 64, 64, true, true);
                } catch (Exception ignored) {}
            }
            return passShownDarkImg;
        } else {
            if (passHiddenDarkImg == null) {
                try (java.io.InputStream is = Icons.class.getResourceAsStream("Password_Hidden_Dark_Mode.png")) {
                    if (is != null) passHiddenDarkImg = new Image(is, 64, 64, true, true);
                } catch (Exception ignored) {}
            }
            return passHiddenDarkImg;
        }
    }

    public static Node passwordEyeIcon(boolean shown, boolean darkMode, double size) {
        if (darkMode) {
            Image img = loadPassDarkImage(shown);
            if (img != null) {
                ImageView iv = new ImageView(img);
                iv.setFitWidth(size);
                iv.setFitHeight(size);
                iv.setPreserveRatio(true);
                iv.setSmooth(true);
                return iv;
            }
        }
        // White mode SVGs (exact paths from Password_shown_White_Mode.svg & Password_Hidden_White_Mode.svg)
        Color strokeFill = darkMode ? Color.web("#D1D5DB") : Color.BLACK;
        Group g = new Group();
        if (shown) {
            SVGPath p1 = new SVGPath();
            p1.setContent("M1 12C1 12 5 4 12 4C19 4 23 12 23 12");
            p1.setFill(Color.TRANSPARENT);
            p1.setStroke(strokeFill);
            p1.setStrokeWidth(2);
            p1.setStrokeLineCap(javafx.scene.shape.StrokeLineCap.ROUND);
            p1.setStrokeLineJoin(javafx.scene.shape.StrokeLineJoin.ROUND);

            SVGPath p2 = new SVGPath();
            p2.setContent("M1 12C1 12 5 20 12 20C19 20 23 12 23 12");
            p2.setFill(Color.TRANSPARENT);
            p2.setStroke(strokeFill);
            p2.setStrokeWidth(2);
            p2.setStrokeLineCap(javafx.scene.shape.StrokeLineCap.ROUND);
            p2.setStrokeLineJoin(javafx.scene.shape.StrokeLineJoin.ROUND);

            Circle c = new Circle(12, 12, 3, Color.TRANSPARENT);
            c.setStroke(strokeFill);
            c.setStrokeWidth(2);
            c.setStrokeLineCap(javafx.scene.shape.StrokeLineCap.ROUND);
            c.setStrokeLineJoin(javafx.scene.shape.StrokeLineJoin.ROUND);

            g.getChildren().addAll(p1, p2, c);
            double s = size / 24.0;
            g.setScaleX(s);
            g.setScaleY(s);
        } else {
            SVGPath p1 = new SVGPath();
            p1.setContent("M22.6928 1.55018C22.3102 1.32626 21.8209 1.45915 21.6 1.84698L19.1533 6.14375C17.4864 5.36351 15.7609 4.96457 14.0142 4.96457C9.32104 4.96457 4.781 7.84644 1.11993 13.2641L1.10541 13.2854L1.09271 13.3038C0.970762 13.4784 0.967649 13.6837 1.0921 13.8563C3.79364 17.8691 6.97705 20.4972 10.3484 21.6018L8.39935 25.0222C8.1784 25.4101 8.30951 25.906 8.69214 26.1299L9.03857 26.3326C9.4212 26.5565 9.91046 26.4237 10.1314 26.0358L23.332 2.86058C23.553 2.47275 23.4219 1.97684 23.0392 1.75291L22.6928 1.55018ZM18.092 8.00705C16.7353 7.40974 15.3654 7.1186 14.0142 7.1186C10.6042 7.1186 7.07416 8.97311 3.93908 12.9239C3.63812 13.3032 3.63812 13.8561 3.93908 14.2354C6.28912 17.197 8.86102 18.9811 11.438 19.689L12.7855 17.3232C11.2462 16.8322 9.97333 15.4627 9.97333 13.5818C9.97333 11.2026 11.7969 9.27368 14.046 9.27368C15.0842 9.27368 16.0317 9.68468 16.7511 10.3612L18.092 8.00705ZM15.639 12.3137C15.2926 11.7767 14.7231 11.4277 14.046 11.4277C12.9205 11.4277 12 12.3906 12 13.5802C12 14.3664 12.8432 15.2851 13.9024 15.3624L15.639 12.3137Z");
            p1.setFillRule(javafx.scene.shape.FillRule.EVEN_ODD);
            p1.setFill(strokeFill);

            SVGPath p2 = new SVGPath();
            p2.setContent("M14.6873 22.1761C19.1311 21.9148 23.4056 19.0687 26.8864 13.931C26.9593 13.8234 27 13.7121 27 13.5797C27 13.4535 26.965 13.3481 26.8956 13.2455C25.5579 11.2677 24.1025 9.62885 22.5652 8.34557L21.506 10.2052C22.3887 10.9653 23.2531 11.87 24.0894 12.9239C24.3904 13.3032 24.3904 13.8561 24.0894 14.2354C21.5676 17.4135 18.7903 19.2357 16.0254 19.827L14.6873 22.1761Z");
            p2.setFill(strokeFill);

            g.getChildren().addAll(p1, p2);
            double s = size / 28.0;
            g.setScaleX(s);
            g.setScaleY(s);
        }
        return new StackPane(new Group(g));
    }

    public static Node recordingStopIcon(double size) {
        // Exact geometry from Recording_Stop.svg (viewBox 0 0 100 100)
        Circle outer = new Circle(50, 50, 46);
        Rectangle cutout = new Rectangle(31, 29, 38, 42);
        cutout.setArcWidth(8);
        cutout.setArcHeight(8);
        javafx.scene.shape.Shape glyph = javafx.scene.shape.Shape.subtract(outer, cutout);
        glyph.setFill(Color.web("#FF0000"));
        double s = size / 100.0;
        glyph.setScaleX(s);
        glyph.setScaleY(s);
        StackPane box = new StackPane(new Group(glyph));
        box.setMinSize(size, size);
        box.setPrefSize(size, size);
        box.setMaxSize(size, size);
        return box;
    }

    public static Node sendButtonIcon(double size) {
        SVGPath path = new SVGPath();
        path.setContent(SEND_OUTLINE);
        path.setFill(Color.TRANSPARENT);
        path.setStroke(Color.web("#22C55E"));
        path.setStrokeWidth(1.5);
        path.setStrokeLineCap(javafx.scene.shape.StrokeLineCap.ROUND);
        path.setStrokeLineJoin(javafx.scene.shape.StrokeLineJoin.ROUND);
        double scale = size / 24.0;
        path.setScaleX(scale);
        path.setScaleY(scale);
        StackPane box = new StackPane(path);
        box.setMinSize(size, size);
        box.setPrefSize(size, size);
        box.setMaxSize(size, size);
        return box;
    }

    public static javafx.scene.control.Button sendIconButton(String tooltipText, Runnable onAction) {
        javafx.scene.control.Button btn = new javafx.scene.control.Button();
        btn.setGraphic(sendButtonIcon(20));
        btn.getStyleClass().add("send-icon-btn");
        btn.setFocusTraversable(false);
        btn.setMnemonicParsing(false);
        if (tooltipText != null && !tooltipText.isBlank()) {
            btn.setTooltip(new javafx.scene.control.Tooltip(tooltipText));
        }
        if (onAction != null) {
            btn.setOnAction(e -> onAction.run());
        }
        return btn;
    }

    public static Node replyIcon(boolean darkMode, double size) {
        SVGPath path = new SVGPath();
        path.setContent(REPLY_ARROW);
        path.setFill(Color.TRANSPARENT);
        path.setStroke(darkMode ? Color.WHITE : Color.BLACK);
        path.setStrokeWidth(1.5);
        path.setStrokeLineCap(javafx.scene.shape.StrokeLineCap.ROUND);
        path.setStrokeLineJoin(javafx.scene.shape.StrokeLineJoin.ROUND);
        double scale = size / 24.0;
        path.setScaleX(scale);
        path.setScaleY(scale);
        StackPane box = new StackPane(path);
        box.setMinSize(size, size);
        box.setPrefSize(size, size);
        box.setMaxSize(size, size);
        return box;
    }

    public static HBox personRow(Models.Contact c, double avatarSize, String secondaryText) {
        boolean showOnline = c != null && !c.isGroup && c.online;
        StackPane av = avatar(
            c == null ? "W" : c.getInitials(),
            c == null ? Color.web("#6415D5") : c.avatarColor,
            c == null ? "" : c.avatarPath,
            avatarSize,
            showOnline
        );
        Label name = new Label(c == null ? "" : c.getDisplayName());
        name.getStyleClass().add("row-title");
        HBox row;
        if (secondaryText != null && !secondaryText.isBlank()) {
            Label sub = new Label(secondaryText);
            sub.getStyleClass().add("row-subtitle");
            javafx.scene.layout.VBox col = new javafx.scene.layout.VBox(2, name, sub);
            col.setAlignment(Pos.CENTER_LEFT);
            row = new HBox(10, av, col);
        } else {
            row = new HBox(10, av, name);
        }
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    public static StackPane passwordFieldWithToggle(javafx.scene.control.PasswordField pf, boolean darkMode) {
        javafx.scene.control.TextField plain = new javafx.scene.control.TextField();
        plain.setPromptText(pf.getPromptText());
        plain.getStyleClass().addAll(pf.getStyleClass());
        plain.textProperty().bindBidirectional(pf.textProperty());
        plain.setStyle("-fx-padding: 11 40 11 14;");
        pf.setStyle("-fx-padding: 11 40 11 14;");
        plain.setVisible(false);
        plain.setManaged(false);
        plain.setOnAction(e -> {
            if (pf.getOnAction() != null) pf.getOnAction().handle(e);
        });

        javafx.scene.control.Button eyeBtn = new javafx.scene.control.Button();
        eyeBtn.setFocusTraversable(false);
        eyeBtn.setStyle("-fx-background-color: transparent; -fx-padding: 4 10 4 4; -fx-cursor: hand;");
        eyeBtn.setGraphic(passwordEyeIcon(false, darkMode, 18));

        final boolean[] shown = {false};
        eyeBtn.setOnAction(e -> {
            shown[0] = !shown[0];
            if (shown[0]) {
                plain.setVisible(true);
                plain.setManaged(true);
                pf.setVisible(false);
                pf.setManaged(false);
                plain.requestFocus();
                plain.positionCaret(plain.getText() == null ? 0 : plain.getText().length());
            } else {
                pf.setVisible(true);
                pf.setManaged(true);
                plain.setVisible(false);
                plain.setManaged(false);
                pf.requestFocus();
                pf.positionCaret(pf.getText() == null ? 0 : pf.getText().length());
            }
            eyeBtn.setGraphic(passwordEyeIcon(shown[0], darkMode, 18));
        });

        StackPane wrap = new StackPane(pf, plain, eyeBtn);
        StackPane.setAlignment(eyeBtn, Pos.CENTER_RIGHT);
        return wrap;
    }
}
