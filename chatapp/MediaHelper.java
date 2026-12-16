package chatapp;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import javax.sound.sampled.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;

public class MediaHelper {

    public static byte[] compressImageIfNeeded(File file) throws Exception {
        byte[] raw = Files.readAllBytes(file.toPath());
        String lower = file.getName().toLowerCase();
        if (raw.length <= 400 * 1024 || lower.endsWith(".gif") || lower.endsWith(".webp")) {
            return raw;
        }
        BufferedImage src = ImageIO.read(file);
        if (src == null) return raw;

        int w = src.getWidth();
        int h = src.getHeight();
        int maxDim = 1280;
        if (w > maxDim || h > maxDim) {
            double scale = Math.min((double) maxDim / w, (double) maxDim / h);
            int nw = Math.max(1, (int) (w * scale));
            int nh = Math.max(1, (int) (h * scale));
            BufferedImage scaled = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = scaled.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src, 0, 0, nw, nh, null);
            g.dispose();
            src = scaled;
        } else if (src.getType() != BufferedImage.TYPE_INT_RGB) {
            BufferedImage rgb = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            g.drawImage(src, 0, 0, Color.WHITE, null);
            g.dispose();
            src = rgb;
        }

        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
        if (!writers.hasNext()) return raw;
        ImageWriter writer = writers.next();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(bos)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(0.78f);
            writer.write(null, new IIOImage(src, null, null), param);
        } finally {
            writer.dispose();
        }
        byte[] compressed = bos.toByteArray();
        return compressed.length < raw.length ? compressed : raw;
    }

    public static class VoiceRecorder {
        private TargetDataLine line;
        private File outFile;

        public void start() throws Exception {
            AudioFormat format = new AudioFormat(16000, 16, 1, true, false);
            DataLine.Info info = new DataLine.Info(TargetDataLine.class, format);
            if (!AudioSystem.isLineSupported(info)) {
                throw new IllegalStateException("No microphone input device detected.");
            }
            line = (TargetDataLine) AudioSystem.getLine(info);
            line.open(format);
            line.start();

            Path dir = Path.of("chatapp_media");
            Files.createDirectories(dir);
            outFile = dir.resolve("voice_" + System.currentTimeMillis() + ".wav").toFile();

            Thread t = new Thread(() -> {
                try (AudioInputStream ais = new AudioInputStream(line)) {
                    AudioSystem.write(ais, AudioFileFormat.Type.WAVE, outFile);
                } catch (Exception ignored) {}
            });
            t.setDaemon(true);
            t.start();
        }

        public File stop() {
            if (line != null) {
                line.stop();
                line.close();
                line = null;
            }
            return outFile;
        }
    }

    public static void playWav(String path) {
        if (path == null || path.isBlank()) return;
        new Thread(() -> {
            try {
                File f = new File(path);
                if (!f.exists()) return;
                AudioInputStream ais = AudioSystem.getAudioInputStream(f);
                Clip clip = AudioSystem.getClip();
                clip.open(ais);
                clip.start();
            } catch (Exception ignored) {}
        }).start();
    }
}
