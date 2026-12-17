package chatapp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Properties;

/**
 * Persists the signed-in user (email + session token) in an owner-restricted
 * per-user directory (~/.waylink/session.properties) and validates 2FA skip windows.
 */
public class SessionStore {

    private static final Path DIR = Path.of(System.getProperty("user.home", "."), ".waylink");
    private static final Path FILE = DIR.resolve("session.properties");
    private static final Path LEGACY_FILE = Path.of("waylink_session.properties");

    private SessionStore() {}

    private static String getCurrentIP() {
        try {
            InetAddress localhost = InetAddress.getLocalHost();
            return localhost.getHostAddress();
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static void restrictPermissions(Path path) {
        try {
            if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
                Files.setPosixFilePermissions(path, EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE
                ));
            } else if (FileSystems.getDefault().supportedFileAttributeViews().contains("acl")) {
                AclFileAttributeView view = Files.getFileAttributeView(path, AclFileAttributeView.class);
                UserPrincipal owner = Files.getOwner(path);
                if (view != null && owner != null) {
                    AclEntry entry = AclEntry.newBuilder()
                        .setType(AclEntryType.ALLOW)
                        .setPrincipal(owner)
                        .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                        .build();
                    view.setAcl(List.of(entry));
                }
            }
        } catch (Exception ignored) {}
    }

    private static void cleanupLegacyFile() {
        try {
            Files.deleteIfExists(LEGACY_FILE);
        } catch (IOException ignored) {}
    }

    public static void save(String email, String token) {
        if (email == null || email.isBlank() || token == null || token.isBlank()) return;
        cleanupLegacyFile();
        Properties p = new Properties();
        p.setProperty("email", email.trim().toLowerCase());
        p.setProperty("token", token);
        p.setProperty("ip", getCurrentIP());
        p.setProperty("lastLogin", String.valueOf(System.currentTimeMillis()));
        try {
            Files.createDirectories(DIR);
            try (OutputStream out = Files.newOutputStream(FILE)) {
                p.store(out, "Waylink session");
            }
            restrictPermissions(FILE);
        } catch (IOException ignored) {}
    }

    private static Path resolveActiveFile() {
        if (Files.exists(FILE)) return FILE;
        if (Files.exists(LEGACY_FILE)) return LEGACY_FILE;
        return FILE;
    }

    /** Returns {email, token} or null when no valid session is stored. */
    public static String[] load() {
        Path target = resolveActiveFile();
        if (!Files.exists(target)) return null;
        try (InputStream in = Files.newInputStream(target)) {
            Properties p = new Properties();
            p.load(in);
            String email = p.getProperty("email", "");
            String token = p.getProperty("token", "");
            if (email.isBlank() || token.isBlank()) return null;
            if (target.equals(LEGACY_FILE)) {
                save(email, token);
            }
            return new String[]{email, token};
        } catch (IOException e) {
            return null;
        }
    }

    /** Returns {email, token, ip, lastLogin} or null */
    public static String[] loadFull() {
        Path target = resolveActiveFile();
        if (!Files.exists(target)) return null;
        try (InputStream in = Files.newInputStream(target)) {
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

    /** Check if stored session matches the exact email, current IP, and positive 5-day window. */
    public static boolean shouldSkip2FA(String email) {
        if (email == null || email.isBlank()) return false;
        String[] data = loadFull();
        if (data == null || data.length < 4) return false;
        if (!data[0].equalsIgnoreCase(email.trim())) return false;
        String storedIP = data[2];
        String currentIP = getCurrentIP();
        if (storedIP.isBlank() || "unknown".equals(currentIP) || !storedIP.equals(currentIP)) return false;
        try {
            long lastLogin = Long.parseLong(data[3]);
            long now = System.currentTimeMillis();
            long fiveDaysMs = 5L * 24 * 60 * 60 * 1000;
            long diff = now - lastLogin;
            return diff >= 0 && diff <= fiveDaysMs;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static void clear() {
        try {
            Files.deleteIfExists(FILE);
        } catch (IOException ignored) {}
        cleanupLegacyFile();
    }
}
