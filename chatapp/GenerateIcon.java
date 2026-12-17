package chatapp;

import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.Node;
import javafx.scene.image.WritableImage;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;

public class GenerateIcon {
    public static void main(String[] args) throws IOException, InterruptedException {
        // Initialize JavaFX toolkit
        new JFXPanel();
        
        CountDownLatch latch = new CountDownLatch(1);
        IOException[] exceptionHolder = new IOException[1];
        
        Platform.runLater(() -> {
            try {
                // Generate multiple sizes with BMP format (required for Windows ICO)
                int[] sizes = {16, 24, 32, 48, 64, 128, 256};
                BufferedImage[] images = new BufferedImage[sizes.length];
                
                for (int i = 0; i < sizes.length; i++) {
                    int size = sizes[i];
                    Node logo = Icons.waylinkLogo(size, true);
                    WritableImage fxImage = new WritableImage(size, size);
                    logo.snapshot(null, fxImage);
                    images[i] = SwingFXUtils.fromFXImage(fxImage, null);
                }
                
                // Save largest as PNG
                File pngFile = new File("dist/waylink/app/waylink.png");
                ImageIO.write(images[images.length - 1], "PNG", pngFile);
                System.out.println("PNG saved to: " + pngFile.getAbsolutePath());
                
                // Create proper ICO with BMP format
                createICO_BMP(images, sizes, new File("dist/waylink/app/waylink.ico"));
            } catch (IOException e) {
                exceptionHolder[0] = e;
                e.printStackTrace();
            } finally {
                latch.countDown();
            }
        });
        
        latch.await();
        if (exceptionHolder[0] != null) {
            throw exceptionHolder[0];
        }
        Platform.exit();
    }
    
    private static void createICO_BMP(BufferedImage[] images, int[] sizes, File icoFile) throws IOException {
        try (var out = new java.io.DataOutputStream(new java.io.FileOutputStream(icoFile))) {
            // ICONDIR (6 bytes)
            out.writeShort(0);           // Reserved (0)
            out.writeShort(1);           // Type (1 = ICO)
            out.writeShort(images.length); // Count
            
            // Calculate offsets
            int offset = 6 + images.length * 16;
            
            // Store BMP data for each image
            byte[][] bmpDataArray = new byte[images.length][];
            
            for (int i = 0; i < images.length; i++) {
                int size = sizes[i];
                byte width = (byte) (size == 256 ? 0 : size);
                byte height = (byte) (size == 256 ? 0 : size);
                
                // Convert to BMP format (32-bit with alpha)
                BufferedImage bmpImage = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
                var g = bmpImage.createGraphics();
                g.drawImage(images[i], 0, 0, null);
                g.dispose();
                
                // Write BMP to byte array (without file header, just DIB)
                var bmpBytes = new java.io.ByteArrayOutputStream();
                writeBMP(bmpImage, bmpBytes);
                bmpDataArray[i] = bmpBytes.toByteArray();
                
                out.writeByte(width);
                out.writeByte(height);
                out.writeByte(0);            // Color count
                out.writeByte(0);            // Reserved
                out.writeShort(1);           // Color planes
                out.writeShort(32);          // Bits per pixel
                out.writeInt(bmpDataArray[i].length); // Size of image data
                out.writeInt(offset);         // Offset
                
                offset += bmpDataArray[i].length;
            }
            
            // Write all BMP data
            for (int i = 0; i < images.length; i++) {
                out.write(bmpDataArray[i]);
            }
        }
        System.out.println("ICO (BMP format) saved to: " + icoFile.getAbsolutePath() + " with " + images.length + " sizes");
    }
    
    private static void writeBMP(BufferedImage image, java.io.OutputStream out) throws IOException {
        int width = image.getWidth();
        int height = image.getHeight();
        
        // BITMAPINFOHEADER (40 bytes)
        var header = new java.io.ByteArrayOutputStream();
        var dos = new java.io.DataOutputStream(header);
        dos.writeInt(40);                    // Header size
        dos.writeInt(width);                 // Width
        dos.writeInt(height * 2);            // Height (x2 for icon - includes AND mask)
        dos.writeShort(1);                   // Planes
        dos.writeShort(32);                  // Bits per pixel
        dos.writeInt(0);                     // Compression (BI_RGB)
        dos.writeInt(0);                     // Image size (0 for BI_RGB)
        dos.writeInt(0);                     // X pixels per meter
        dos.writeInt(0);                     // Y pixels per meter
        dos.writeInt(0);                     // Colors used
        dos.writeInt(0);                     // Important colors
        
        byte[] headerBytes = header.toByteArray();
        out.write(headerBytes);
        
        // Image data (top-down, BGRA)
        for (int y = height - 1; y >= 0; y--) {
            for (int x = 0; x < width; x++) {
                int rgb = image.getRGB(x, y);
                int b = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int r = rgb & 0xFF;
                int a = (rgb >> 24) & 0xFF;
                out.write(b);
                out.write(g);
                out.write(r);
                out.write(a);
            }
            // Pad to 4-byte boundary
            int rowSize = width * 4;
            int padding = (4 - (rowSize % 4)) % 4;
            for (int p = 0; p < padding; p++) {
                out.write(0);
            }
        }
        
        // AND mask (1 bit per pixel, all 0 = fully opaque)
        int maskRowSize = (width + 31) / 32 * 4;
        for (int y = 0; y < height; y++) {
            for (int b = 0; b < maskRowSize; b++) {
                out.write(0);
            }
        }
    }
}
