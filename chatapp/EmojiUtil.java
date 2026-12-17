package chatapp;

import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import javafx.scene.paint.Color;

import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.TextLayout;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Real color-emoji support. JavaFX text nodes render emoji as monochrome
 * glyphs, so emoji sequences are rasterized through Java2D (which supports
 * the Windows color emoji font) and shown as images.
 */
public class EmojiUtil {

    public static final String EMOJI_FONT = "Segoe UI Emoji";

    private static final Map<String, Image> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, byte[]> NOTO_PNG_BYTES = new ConcurrentHashMap<>();

    /** Category name -> emoji tokens. */
    public static final Map<String, String[]> CATEGORIES = new LinkedHashMap<>();

    static {
        loadNotoZip();
        CATEGORIES.put("Smileys", new String[]{
            "\uD83D\uDE00", "\uD83D\uDE03", "\uD83D\uDE04", "\uD83D\uDE01", "\uD83D\uDE06", "\uD83D\uDE05", "\uD83E\uDD23", "\uD83D\uDE02",
            "\uD83D\uDE0A", "\uD83D\uDE43", "\uD83D\uDE09", "\uD83D\uDE0A", "\uD83D\uDE07", "\uD83E\uDD70", "\uD83D\uDE0D", "\uD83E\uDD29",
            "\uD83D\uDE18", "\uD83D\uDE17", "\uD83D\uDE1A", "\uD83D\uDE19", "\uD83E\uDD72", "\uD83D\uDE0B", "\uD83D\uDE1B", "\uD83D\uDE1C",
            "\uD83E\uDD2A", "\uD83D\uDE1D", "\uD83E\uDD11", "\uD83E\uDD17", "\uD83E\uDD2D", "\uD83E\uDD2B", "\uD83E\uDD14", "\uD83D\uDE10",
            "\uD83D\uDE11", "\uD83D\uDE36", "\uD83D\uDE0F", "\uD83D\uDE12", "\uD83D\uDE44", "\uD83D\uDE2C", "\uD83E\uDD25", "\uD83D\uDE0C",
            "\uD83D\uDE14", "\uD83D\uDE2A", "\uD83E\uDD24", "\uD83D\uDE34", "\uD83D\uDE37", "\uD83E\uDD12", "\uD83E\uDD15", "\uD83E\uDD22",
            "\uD83E\uDD2E", "\uD83E\uDD27", "\uD83E\uDD75", "\uD83E\uDD76", "\uD83D\uDE35", "\uD83E\uDD2F", "\uD83E\uDD20", "\uD83E\uDD73",
            "\uD83D\uDE0E", "\uD83E\uDD13", "\uD83E\uDDD0", "\uD83D\uDE15", "\uD83D\uDE1F", "\uD83D\uDE41", "\uD83D\uDE2E", "\uD83D\uDE2F",
            "\uD83D\uDE32", "\uD83D\uDE33", "\uD83E\uDD7A", "\uD83D\uDE26", "\uD83D\uDE27", "\uD83D\uDE28", "\uD83D\uDE30", "\uD83D\uDE25",
            "\uD83D\uDE22", "\uD83D\uDE2D", "\uD83D\uDE31", "\uD83D\uDE16", "\uD83D\uDE23", "\uD83D\uDE1E", "\uD83D\uDE2D", "\uD83D\uDE29",
            "\uD83D\uDE2B", "\uD83E\uDD71", "\uD83D\uDE24", "\uD83D\uDE21", "\uD83D\uDE20", "\uD83E\uDD2C", "\uD83D\uDE08", "\uD83D\uDC7F",
            "\uD83D\uDC80", "\uD83D\uDCA9", "\uD83E\uDD21", "\uD83D\uDC7B", "\uD83D\uDC7D", "\uD83E\uDD16"
        });
        CATEGORIES.put("Gestures", new String[]{
            "\uD83D\uDC4B", "\uD83E\uDD1A", "\uD83D\uDD90", "\u270B", "\uD83D\uDD96", "\uD83D\uDC4C", "\uD83E\uDD0C", "\uD83E\uDD0F",
            "\u270C", "\uD83E\uDD1E", "\uD83E\uDD1F", "\uD83E\uDD18", "\uD83E\uDD19", "\uD83D\uDC48", "\uD83D\uDC49", "\uD83D\uDC46",
            "\uD83D\uDC47", "\u261D", "\uD83D\uDC4D", "\uD83D\uDC4E", "\u270A", "\uD83D\uDC4A", "\uD83E\uDD1B", "\uD83E\uDD1C",
            "\uD83D\uDC4F", "\uD83D\uDE4C", "\uD83D\uDE50", "\uD83E\uDD32", "\uD83E\uDD1D", "\uD83D\uDE4F", "\uD83D\uDCAA", "\u270D",
            "\uD83D\uDC85", "\uD83E\uDD33", "\uD83E\uDD3F", "\uD83D\uDEB6", "\uD83C\uDFC3", "\uD83D\uDC83", "\uD83D\uDD7A", "\uD83E\uDD38",
            "\uD83D\uDC6A", "\uD83D\uDC6B", "\uD83D\uDC8F", "\uD83D\uDC6C", "\uD83D\uDC6D", "\uD83D\uDC68", "\uD83D\uDC69", "\uD83D\uDC74",
            "\uD83D\uDC75", "\uD83D\uDC66", "\uD83D\uDC67", "\uD83D\uDE4B", "\uD83D\uDE47", "\uD83E\uDD26", "\uD83E\uDD37", "\uD83D\uDC71",
            "\uD83D\uDE4D", "\uD83D\uDE45", "\uD83D\uDE46", "\uD83D\uDC81", "\uD83D\uDC82", "\uD83E\uDD77", "\uD83E\uDDD9", "\uD83E\uDDDA",
            "\uD83E\uDDDB", "\uD83E\uDDDC", "\uD83E\uDDDD", "\uD83E\uDDDE", "\uD83E\uDDDF", "\uD83D\uDC86", "\uD83D\uDC87", "\uD83D\uDEB4"
        });
        CATEGORIES.put("Hearts", new String[]{
            "\u2764", "\uD83E\uDDE1", "\uD83D\uDC9B", "\uD83D\uDC9A", "\uD83D\uDC99", "\uD83D\uDC9C", "\uD83D\uDDA4", "\uD83E\uDD0D",
            "\uD83E\uDD0E", "\uD83D\uDC94", "\u2763", "\uD83D\uDC95", "\uD83D\uDC9E", "\uD83D\uDC93", "\uD83D\uDC97", "\uD83D\uDC96",
            "\uD83D\uDC98", "\uD83D\uDC9D", "\uD83D\uDC9F", "\u2728", "\u2B50", "\uD83C\uDF1F", "\uD83C\uDF20", "\uD83D\uDCAB",
            "\u26A1", "\uD83D\uDD25", "\uD83D\uDCA5", "\u2744", "\uD83C\uDF08", "\u2600", "\uD83C\uDF1E", "\uD83C\uDF1B",
            "\uD83C\uDF89", "\uD83C\uDF8A", "\uD83C\uDF88", "\uD83C\uDF81", "\uD83C\uDFC6", "\uD83E\uDD47", "\uD83E\uDD48", "\uD83E\uDD49",
            "\u2705", "\u274C", "\u274E", "\u2757", "\u2753", "\u2755", "\uD83D\uDCAF", "\uD83D\uDD14"
        });
        CATEGORIES.put("Animals", new String[]{
            "\uD83D\uDC36", "\uD83D\uDC31", "\uD83D\uDC2D", "\uD83D\uDC39", "\uD83D\uDC30", "\uD83E\uDD8A", "\uD83D\uDC3B", "\uD83D\uDC3C",
            "\uD83D\uDC28", "\uD83D\uDC2F", "\uD83E\uDD81", "\uD83D\uDC2E", "\uD83D\uDC37", "\uD83D\uDC38", "\uD83D\uDC35", "\uD83D\uDC14",
            "\uD83D\uDC27", "\uD83D\uDC26", "\uD83D\uDC25", "\uD83E\uDD84", "\uD83D\uDC1D", "\uD83E\uDD8B", "\uD83D\uDC0C", "\uD83D\uDC1E",
            "\uD83D\uDC22", "\uD83D\uDC0D", "\uD83D\uDC19", "\uD83E\uDD80", "\uD83D\uDC0B", "\uD83D\uDC2C", "\uD83D\uDC20", "\uD83D\uDC21",
            "\uD83D\uDC2B", "\uD83E\uDD92", "\uD83E\uDD9B", "\uD83D\uDC24", "\uD83E\uDD89", "\uD83E\uDD87", "\uD83D\uDD4A", "\uD83D\uDC90"
        });
        CATEGORIES.put("Food", new String[]{
            "\uD83C\uDF6F", "\uD83C\uDF4F", "\uD83C\uDF4E", "\uD83C\uDF50", "\uD83C\uDF4A", "\uD83C\uDF4B", "\uD83C\uDF4C", "\uD83C\uDF47",
            "\uD83C\uDF49", "\uD83C\uDF53", "\uD83E\uDED1", "\uD83C\uDF48", "\uD83C\uDF52", "\uD83C\uDF51", "\uD83E\uDD5D", "\uD83C\uDF4D",
            "\uD83E\uDD65", "\uD83E\uDD5D", "\uD83C\uDF45", "\uD83E\uDD51", "\uD83E\uDD66", "\uD83C\uDF3D", "\uD83E\uDD55", "\uD83C\uDF5E",
            "\uD83E\uDDC0", "\uD83C\uDF57", "\uD83C\uDF54", "\uD83C\uDF5F", "\uD83C\uDF55", "\uD83C\uDF2D", "\uD83C\uDF2E", "\uD83C\uDF2F",
            "\uD83C\uDF5C", "\uD83C\uDF5C", "\uD83C\uDF63", "\uD83C\uDF71", "\uD83C\uDF64", "\uD83C\uDF66", "\uD83C\uDF70", "\uD83C\uDF82",
            "\uD83C\uDF6B", "\uD83C\uDF6D", "\uD83C\uDF6A", "\uD83C\uDF6E", "\u2615", "\uD83C\uDF75", "\uD83E\uDDC3", "\uD83E\uDD64",
            "\uD83C\uDF7A", "\uD83C\uDF7B", "\uD83E\uDD42", "\uD83C\uDF7D"
        });
        CATEGORIES.put("Activity", new String[]{
            "\u26BD", "\uD83C\uDFC0", "\uD83C\uDFC8", "\u26BE", "\uD83C\uDFBE", "\uD83C\uDFD0", "\uD83C\uDFC9", "\uD83C\uDFB1",
            "\uD83C\uDFD3", "\uD83C\uDFD2", "\uD83C\uDFF8", "\uD83E\uDD4A", "\uD83C\uDFAF", "\uD83C\uDFB3", "\uD83C\uDFAE", "\uD83D\uDD79",
            "\uD83C\uDFB2", "\u265F", "\uD83C\uDFA8", "\uD83C\uDFAC", "\uD83C\uDFA4", "\uD83C\uDFA7", "\uD83C\uDFB8", "\uD83C\uDFB9",
            "\uD83E\uDD41", "\uD83C\uDFBA", "\uD83C\uDFBB", "\uD83C\uDFBC", "\uD83C\uDFAA", "\uD83C\uDFAD", "\uD83C\uDFC6", "\uD83C\uDFC5",
            "\uD83C\uDFCB", "\uD83C\uDFC4", "\uD83C\uDFA3", "\uD83D\uDE3B", "\uD83C\uDFB5", "\uD83C\uDFB6", "\uD83C\uDFA4", "\uD83C\uDFA5"
        });
        CATEGORIES.put("Travel", new String[]{
            "\uD83D\uDE97", "\uD83D\uDE95", "\uD83D\uDE99", "\uD83D\uDE8C", "\uD83C\uDFCE", "\uD83D\uDE93", "\uD83D\uDE91", "\uD83D\uDE92",
            "\uD83D\uDE9A", "\uD83D\uDE9C", "\uD83D\uDEF4", "\uD83D\uDEB2", "\uD83D\uDEF5", "\u2708", "\uD83D\uDE80", "\uD83D\uDEF8",
            "\uD83D\uDE81", "\u26F5", "\uD83D\uDEA2", "\uD83D\uDD4C", "\uD83D\uDDFC", "\uD83C\uDFF0", "\uD83C\uDDEF", "\uD83C\uDFA1",
            "\uD83C\uDFA2", "\uD83C\uDFD6", "\uD83C\uDDF5", "\uD83C\uDF0B", "\u26F0", "\uD83C\uDFD4", "\uD83C\uDF3F", "\uD83C\uDFF4",
            "\uD83C\uDFF5", "\uD83C\uDFD9", "\uD83C\uDF06", "\uD83C\uDF07", "\uD83C\uDF09", "\uD83C\uDF03", "\uD83C\uDF0A", "\uD83C\uDFDD"
        });
        CATEGORIES.put("Objects", new String[]{
            "\u231A", "\uD83D\uDCF1", "\uD83D\uDCBB", "\u2328", "\uD83D\uDDA5", "\uD83D\uDDA8", "\uD83D\uDDB1", "\uD83D\uDCBE",
            "\uD83D\uDCBD", "\uD83D\uDCF7", "\uD83D\uDCF8", "\uD83D\uDCF9", "\uD83C\uDFA5", "\uD83D\uDCDE", "\u260E", "\uD83D\uDCDF",
            "\uD83D\uDCFA", "\uD83D\uDD0A", "\uD83D\uDD0B", "\uD83D\uDD0C", "\uD83D\uDCA1", "\uD83D\uDD26", "\uD83D\uDD6F", "\uD83D\uDCB8",
            "\uD83D\uDCB5", "\uD83D\uDCB0", "\uD83D\uDCB3", "\uD83D\uDC8E", "\u2696", "\uD83D\uDD27", "\uD83D\uDD28", "\u2699",
            "\u2702", "\uD83D\uDCCC", "\uD83D\uDCCE", "\uD83D\uDD12", "\uD83D\uDD13", "\uD83D\uDD11", "\uD83D\uDD14", "\uD83D\uDCE2",
            "\uD83D\uDCE3", "\uD83D\uDCAC", "\uD83D\uDCAD", "\uD83D\uDCE9", "\uD83D\uDCE7", "\uD83D\uDCDD", "\u270F", "\uD83D\uDCDA",
            "\uD83D\uDCD6", "\uD83D\uDD16", "\uD83D\uDDC2", "\uD83D\uDCC5", "\uD83D\uDCC6", "\uD83D\uDD52", "\u23F3", "\u231B"
        });
    }

    private EmojiUtil() {}

    private static boolean isEmojiBase(int cp) {
        return (cp >= 0x1F000 && cp <= 0x1FAFF)
            || (cp >= 0x2600 && cp <= 0x27BF)
            || (cp >= 0x2B00 && cp <= 0x2BFF)
            || (cp >= 0x2190 && cp <= 0x21FF)
            || (cp >= 0x2300 && cp <= 0x23FF)
            || (cp >= 0x1F1E6 && cp <= 0x1F1FF);
    }

    private static boolean isJoiner(int cp) {
        return cp == 0xFE0F || cp == 0x200D || cp == 0x20E3
            || (cp >= 0x1F3FB && cp <= 0x1F3FF);
    }

    private static int charCount(int cp) {
        return cp >= 0x10000 ? 2 : 1;
    }

    public static boolean containsEmoji(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (isEmojiBase(cp)) return true;
            i += charCount(cp);
        }
        return false;
    }

    private static void loadNotoZip() {
        try (InputStream is = EmojiUtil.class.getResourceAsStream("noto_emojis.zip")) {
            if (is == null) return;
            try (ZipInputStream zis = new ZipInputStream(is)) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (!entry.isDirectory() && entry.getName().endsWith(".png")) {
                        String key = entry.getName().substring(0, entry.getName().length() - 4);
                        NOTO_PNG_BYTES.put(key, zis.readAllBytes());
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static String toNotoKey(String token) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < token.length(); ) {
            int cp = token.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == 0xFE0F) continue;
            if (sb.length() > 0) sb.append("_");
            sb.append(String.format("%04x", cp));
        }
        return sb.toString();
    }

    public static boolean hasColorSprite(String token) {
        return NOTO_PNG_BYTES.containsKey(toNotoKey(token));
    }

    /** Returns a full-color Noto Emoji image (cached). */
    public static Image image(String token, double displaySize) {
        String key = toNotoKey(token);
        Image cached = CACHE.get(key);
        if (cached != null) return cached;
        byte[] png = NOTO_PNG_BYTES.get(key);
        Image img = png != null ? new Image(new ByteArrayInputStream(png)) : rasterize(token, displaySize);
        if (img != null) CACHE.put(key, img);
        return img;
    }

    public static ImageView icon(String token, double size) {
        ImageView iv = new ImageView(image(token, size));
        iv.setFitWidth(size);
        iv.setFitHeight(size);
        iv.setPreserveRatio(true);
        return iv;
    }

    private static Image rasterize(String token, double displaySize) {
        int px = 64;
        try {
            BufferedImage img = new BufferedImage(px, px, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            Font font = new java.awt.Font(EMOJI_FONT, java.awt.Font.PLAIN, 52);
            g.setFont(font);
            FontRenderContext frc = g.getFontRenderContext();
            TextLayout layout = new TextLayout(token, font, frc);
            Rectangle2D bounds = layout.getBounds();
            double bw = Math.max(1.0, bounds.getWidth());
            double bh = Math.max(1.0, bounds.getHeight());
            double scale = 56.0 / Math.max(bw, bh);
            double drawW = bw * scale;
            double drawH = bh * scale;
            g.translate((px - drawW) / 2.0 - bounds.getX() * scale,
                        (px - drawH) / 2.0 - bounds.getY() * scale);
            g.scale(scale, scale);
            layout.draw(g, 0f, 0f);
            g.dispose();

            WritableImage fx = new WritableImage(px, px);
            PixelWriter pw = fx.getPixelWriter();
            int[] buffer = img.getRGB(0, 0, px, px, null, 0, px);
            pw.setPixels(0, 0, px, px, PixelFormat.getIntArgbInstance(), buffer, 0, px);
            return fx;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Builds a TextFlow mixing normal text runs with color emoji images.
     */
    public static TextFlow buildMessageFlow(String text, double fontSize, Color color, double maxWidth) {
        TextFlow flow = new TextFlow();
        flow.setLineSpacing(2);
        flow.setMaxWidth(maxWidth);
        for (Object[] seg : segment(text)) {
            if ((int) seg[0] == 0) {
                Text t = new Text((String) seg[1]);
                t.setFont(javafx.scene.text.Font.font("Segoe UI", fontSize));
                t.setFill(color);
                flow.getChildren().add(t);
            } else {
                String token = (String) seg[1];
                double size = fontSize * 1.15;
                ImageView iv = new ImageView(image(token, size));
                iv.setFitWidth(size);
                iv.setFitHeight(size);
                iv.setPreserveRatio(true);
                iv.setSmooth(true);
                iv.setTranslateY(fontSize * 0.16);
                flow.getChildren().add(iv);
            }
        }
        return flow;
    }

    /**
     * Splits text into [type, string] segments. type 0 = plain text, 1 = emoji token.
     */
    static List<Object[]> segment(String s) {
        List<Object[]> out = new ArrayList<>();
        if (s == null || s.isEmpty()) return out;
        StringBuilder textRun = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            if (isEmojiBase(cp)) {
                int start = i;
                i += charCount(cp);
                // Regional indicator flag pairs (e.g. US, BD)
                if (cp >= 0x1F1E6 && cp <= 0x1F1FF && i < s.length()) {
                    int nx = s.codePointAt(i);
                    if (nx >= 0x1F1E6 && nx <= 0x1F1FF) {
                        i += charCount(nx);
                    }
                }
                while (i < s.length()) {
                    int nx = s.codePointAt(i);
                    if (isJoiner(nx)) {
                        i += charCount(nx);
                        if (nx == 0x200D && i < s.length()) {
                            int after = s.codePointAt(i);
                            if (isEmojiBase(after) || isJoiner(after)) {
                                i += charCount(after);
                            }
                        }
                    } else {
                        break;
                    }
                }
                if (textRun.length() > 0) {
                    out.add(new Object[]{0, textRun.toString()});
                    textRun.setLength(0);
                }
                out.add(new Object[]{1, s.substring(start, i)});
            } else {
                textRun.appendCodePoint(cp);
                i += charCount(cp);
            }
        }
        if (textRun.length() > 0) {
            out.add(new Object[]{0, textRun.toString()});
        }
        return out;
    }
}
