package chatapp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Persists the signed-in user (email + session token) so the app restores
 * the session when it is restarted, instead of forcing a new login.
 * Also tracks IP address and last login time for 2FA re-prompt logic.
 */
public class SessionStore {

    private static final Path FILE = Path.of("waylink_session.properties");

    private SessionStore() {}

    private static String getCurrentIP() {
        try {
            InetAddress localhost = InetAddress.getLocalHost();
            return localhost.getHostAddress();
        } catch (Exception e) {
            return "unknown";
        }
    }

    public static void save(String email, String token) {
        if (email == null || email.isBlank() || token == null || token.isBlank()) return;
        Properties p = new Properties();
        p.setProperty("email", email.trim().toLowerCase());
        p.setProperty("token", token);
        p.setProperty("ip", getCurrentIP());
        p.setProperty("lastLogin", String.valueOf(System.currentTimeMillis()));
        try (OutputStream out = Files.newOutputStream(FILE)) {
            p.store(out, "Waylink session");
        } catch (IOException ignored) {}
    }

    /** Returns {email, token} or null when no valid session is stored. */
    public static String[] load() {
        if (!Files.exists(FILE)) return null;
        try (InputStream in = Files.newInputStream(FILE)) {
            Properties p = new Properties();
            p.load(in);
            String email = p.getProperty("email", "");
            String token = p.getProperty("token", "");
            if (email.isBlank() || token.isBlank()) return null;
            return new String[]{email, token};
        } catch (IOException e) {
            return null;
        }
    }

    /** Returns {email, token, ip, lastLogin} or null */
    public static String[] loadFull() {
        if (!Files.exists(FILE)) return null;
        try (InputStream in = Files.newInputStream(FILE)) {
            Properties p = new Properties();
            p.load(in);
            String email = p.getProperty("email", "");
            String token = p.getProperty("token", "");
            String ip = p.getProperty("ip", "");
            String lastLogin = p.getProperty("lastLogin", "");
            if (email.isBlank() || token.isBlank()) return null;
            return new String[]{email, token, ip, lastLogin};
        } catch (IOException e) {
            return null;
        }
    }

    /** Check if current IP matches stored IP and last login was within 5-6 days */
    public static boolean shouldSkip2FA() {
        String[] data = loadFull();
        if (data == null || data.length < 4) return false;
        String storedIP = data[2];
        String currentIP = getCurrentIP();
        if (!storedIP.equals(currentIP)) return false;
        try {
            long lastLogin = Long.parseLong(data[3]);
            long now = System.currentTimeMillis();
            long fiveDaysMs = 5L * 24 * 60 * 60 * 1000;
            long sixDaysMs = 6L * 24 * 60 * 60 * 1000;
            long diff = now - lastLogin;
            return diff <= fiveDaysMs;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static void clear() {
        try {
            Files.deleteIfExists(FILE);
        } catch (IOException ignored) {}
    }
}
