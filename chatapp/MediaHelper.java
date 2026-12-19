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
import java.io.IOException;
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
        private volatile boolean recording = false;
        private volatile double currentLevel = 0.08;
        private Thread recordThread;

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
            recording = true;

            ByteArrayOutputStream pcmBuffer = new ByteArrayOutputStream();
            recordThread = new Thread(() -> {
                byte[] buf = new byte[1024];
                while (recording && line != null && line.isOpen()) {
                    int n = line.read(buf, 0, buf.length);
                    if (n > 0) {
                        pcmBuffer.write(buf, 0, n);
                        double sumSq = 0;
                        int samples = n / 2;
                        for (int i = 0; i + 1 < n; i += 2) {
                            short s = (short) ((buf[i + 1] << 8) | (buf[i] & 0xFF));
                            double norm = s / 32768.0;
                            sumSq += norm * norm;
                        }
                        double rms = samples > 0 ? Math.sqrt(sumSq / samples) : 0;
                        currentLevel = Math.min(1.0, Math.max(0.10, rms * 3.8));
                    }
                }
                byte[] pcm = pcmBuffer.toByteArray();
                try (java.io.ByteArrayInputStream bais = new java.io.ByteArrayInputStream(pcm);
                     AudioInputStream ais = new AudioInputStream(bais, format, pcm.length / format.getFrameSize())) {
                    AudioSystem.write(ais, AudioFileFormat.Type.WAVE, outFile);
                } catch (IOException ignored) {}
            });
            recordThread.setDaemon(true);
            recordThread.start();
        }

        public double getCurrentLevel() {
            return currentLevel;
        }

        public File stop() {
            recording = false;
            if (line != null) {
                line.stop();
                line.close();
                line = null;
            }
            if (recordThread != null) {
                try { recordThread.join(1200); } catch (InterruptedException ignored) {}
            }
            return outFile;
        }
    }

    public static double[] extractWavPeaks(String path, int barCount) {
        double[] peaks = new double[barCount];
        try {
            if (path != null && !path.isBlank()) {
                File f = new File(path);
                if (f.exists() && f.length() > 44) {
                    byte[] all = Files.readAllBytes(f.toPath());
                    int dataStart = 44;
                    int totalSamples = Math.max(1, (all.length - dataStart) / 2);
                    int chunk = Math.max(1, totalSamples / barCount);
                    double maxVal = 0.01;
                    for (int b = 0; b < barCount; b++) {
                        int start = b * chunk;
                        int end = Math.min(totalSamples, start + chunk);
                        double peak = 0.0;
                        for (int s = start; s < end; s++) {
                            int idx = dataStart + s * 2;
                            if (idx + 1 >= all.length) break;
                            short sample = (short) ((all[idx + 1] << 8) | (all[idx] & 0xFF));
                            peak = Math.max(peak, Math.abs(sample) / 32768.0);
                        }
                        peaks[b] = peak;
                        if (peak > maxVal) maxVal = peak;
                    }
                    for (int b = 0; b < barCount; b++) {
                        peaks[b] = Math.min(1.0, Math.max(0.16, peaks[b] / maxVal));
                    }
                    return peaks;
                }
            }
        } catch (Exception ignored) {}
        for (int i = 0; i < barCount; i++) {
            peaks[i] = 0.25 + 0.65 * Math.abs(Math.sin(i * 0.55 + 0.4));
        }
        return peaks;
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
