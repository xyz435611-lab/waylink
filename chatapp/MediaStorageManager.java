package chatapp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Manages per-user Waylink media storage directories, bidirectional C:/D: drive fallback,
 * automatic creation of the 5 categorized subfolders (Audio, Video, Photos, Documents, Others),
 * extension-based routing, Windows Mark-of-the-Web tagging, and cache quota management.
 */
public final class MediaStorageManager {

    public static final String FAILURE_NOTICE = "Chat app media saving failed";

    public static final String SUB_AUDIO = "Audio";
    public static final String SUB_VIDEO = "Video";
    public static final String SUB_PHOTOS = "Photos";
    public static final String SUB_DOCUMENTS = "Documents";
    public static final String SUB_OTHERS = "Others";
    public static final String SUB_AVATARS = ".avatars";

    public static final List<String> MEDIA_SUBFOLDERS = List.of(
        SUB_AUDIO, SUB_VIDEO, SUB_PHOTOS, SUB_DOCUMENTS, SUB_OTHERS
    );

    private static final Set<String> AUDIO_EXTS = Set.of(
        ".mp3", ".wav", ".aac", ".ogg", ".m4a", ".flac", ".wma", ".opus", ".amr"
    );
    private static final Set<String> VIDEO_EXTS = Set.of(
        ".mp4", ".mkv", ".avi", ".mov", ".wmv", ".flv", ".webm", ".3gp", ".m4v"
    );
    private static final Set<String> PHOTO_EXTS = Set.of(
        ".jpg", ".jpeg", ".png", ".gif", ".bmp", ".webp", ".svg", ".heic", ".tiff"
    );
    private static final Set<String> DOCUMENT_EXTS = Set.of(
        ".pdf", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".txt", ".csv", ".rtf", ".odt", ".md"
    );

    private static final long MAX_MEDIA_CACHE_BYTES = 1024L * 1024 * 1024; // 1 GB local cache cap (supports 100 MB files)
    private static final Path CONFIG_DIR = Path.of(System.getProperty("user.home", "."), ".waylink");
    private static final Path CONFIG_FILE = CONFIG_DIR.resolve("storage_config.properties");

    public record FolderStat(String category, int fileCount, long totalBytes) {}

    public record InitResult(boolean healthy, Path activeRoot, boolean usedFallback, String errorMessage) {}

    private static volatile String activeUsername = "user";
    private static volatile Path activeMediaRoot = null;
    private static volatile boolean storageHealthy = false;
    private static volatile boolean usedFallbackDrive = false;
    private static volatile String lastErrorMessage = "";

    private MediaStorageManager() {}

    /** Sanitizes an app username for safe directory naming. */
    public static String sanitizeUsername(String rawUsername) {
        String s = rawUsername == null ? "" : rawUsername.trim();
        if (s.startsWith("@")) s = s.substring(1);
        int at = s.indexOf('@');
        if (at > 0) s = s.substring(0, at);
        s = s.replaceAll("[^a-zA-Z0-9._-]", "_");
        while (s.startsWith(".")) s = s.substring(1);
        while (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s.isEmpty() ? "user" : s;
    }

    /** Default primary path: C:\Users\<Windows_User>\.waylink\chatapp_media\<app_username> */
    public static Path getDefaultMediaRoot(String username) {
        String safeUser = sanitizeUsername(username);
        return Path.of(System.getProperty("user.home", "."), ".waylink", "chatapp_media", safeUser)
            .toAbsolutePath().normalize();
    }

    /** Alternate drive fallback path: <Drive>:\Waylink\chatapp_media\<app_username> */
    public static Path buildAlternateDriveRoot(Path primaryPath, String username) {
        String safeUser = sanitizeUsername(username);
        String drive = extractWindowsDriveLetter(primaryPath);
        if ("C".equalsIgnoreCase(drive)) {
            return Path.of("D:\\Waylink\\chatapp_media", safeUser).toAbsolutePath().normalize();
        } else if (!drive.isEmpty()) {
            return Path.of("C:\\Waylink\\chatapp_media", safeUser).toAbsolutePath().normalize();
        }
        // Non-Windows fallback inside user home
        return Path.of(System.getProperty("user.home", "."), "Waylink", "chatapp_media", safeUser)
            .toAbsolutePath().normalize();
    }

    static String extractWindowsDriveLetter(Path p) {
        if (p == null) return "";
        String s = p.toAbsolutePath().normalize().toString();
        if (s.length() >= 2 && Character.isLetter(s.charAt(0)) && s.charAt(1) == ':') {
            return String.valueOf(Character.toUpperCase(s.charAt(0)));
        }
        return "";
    }

    /** Resolves a user-picked folder into the structured ...\chatapp_media\<app_username> path. */
    public static Path resolveCustomBase(Path selectedBaseDir, String username) {
        String safeUser = sanitizeUsername(username);
        Path norm = selectedBaseDir.toAbsolutePath().normalize();
        String leaf = norm.getFileName() == null ? "" : norm.getFileName().toString();
        Path parent = norm.getParent();
        String parentLeaf = (parent != null && parent.getFileName() != null) ? parent.getFileName().toString() : "";

        if (leaf.equalsIgnoreCase(safeUser) && parentLeaf.equalsIgnoreCase("chatapp_media")) {
            return norm;
        }
        if (leaf.equalsIgnoreCase("chatapp_media")) {
            return norm.resolve(safeUser).normalize();
        }
        return norm.resolve("chatapp_media").resolve(safeUser).normalize();
    }

    /**
     * Called on app startup / user login to verify and create the configured (or default)
     * media root and all 5 subfolders, with bidirectional C: <-> D: drive fallback.
     */
    public static synchronized InitResult initializeForUser(String username) {
        activeUsername = sanitizeUsername(username);
        Path configuredCustom = loadConfiguredCustomRoot(activeUsername);
        Path primary = configuredCustom != null ? configuredCustom : getDefaultMediaRoot(activeUsername);
        Path fallback = buildAlternateDriveRoot(primary, activeUsername);

        InitResult res = prepareWithFallback(primary, fallback);
        activeMediaRoot = res.activeRoot();
        storageHealthy = res.healthy();
        usedFallbackDrive = res.usedFallback();
        lastErrorMessage = res.errorMessage();
        return res;
    }

    /**
     * Core resilient preparation routine with primary -> fallback drive logic and write probe.
     * Exposed package-public so tests can verify primary, fallback, and dual-failure states cleanly.
     */
    public static InitResult prepareWithFallback(Path primaryRoot, Path fallbackRoot) {
        if (tryCreateAndVerifyRoot(primaryRoot)) {
            return new InitResult(true, primaryRoot, false, "");
        }
        if (fallbackRoot != null && !fallbackRoot.equals(primaryRoot) && tryCreateAndVerifyRoot(fallbackRoot)) {
            return new InitResult(true, fallbackRoot, true, "");
        }
        return new InitResult(false, null, false, FAILURE_NOTICE);
    }

    private static boolean tryCreateAndVerifyRoot(Path root) {
        if (root == null) return false;
        try {
            // On Windows, verify the root drive exists (e.g. D:\) before attempting to create directories on it
            Path driveRoot = root.getRoot();
            if (driveRoot != null && !Files.exists(driveRoot)) {
                return false;
            }
            Files.createDirectories(root);
            for (String sub : MEDIA_SUBFOLDERS) {
                Files.createDirectories(root.resolve(sub));
            }
            Files.createDirectories(root.resolve(SUB_AVATARS));

            // Verify actual write permission (catches read-only drives and denied NTFS ACLs)
            Path probe = root.resolve(".waylink_write_probe_" + System.nanoTime());
            Files.writeString(probe, "ok", StandardCharsets.UTF_8);
            Files.deleteIfExists(probe);
            return Files.isDirectory(root);
        } catch (Exception e) {
            return false;
        }
    }

    /** Saves a new custom folder selected in Settings -> Data and Storage and re-initializes immediately. */
    public static synchronized InitResult setCustomFolder(String username, Path selectedDir) {
        String safeUser = sanitizeUsername(username);
        Path targetRoot = resolveCustomBase(selectedDir, safeUser);
        saveConfiguredCustomRoot(safeUser, targetRoot);
        return initializeForUser(safeUser);
    }

    /** Resets the user's storage path back to default C:\Users\<winUser>\.waylink\chatapp_media\<app_username>. */
    public static synchronized InitResult resetToDefaultFolder(String username) {
        String safeUser = sanitizeUsername(username);
        clearConfiguredCustomRoot(safeUser);
        return initializeForUser(safeUser);
    }

    public static boolean isStorageHealthy() {
        return storageHealthy && activeMediaRoot != null;
    }

    public static boolean isUsingFallbackDrive() {
        return usedFallbackDrive;
    }

    public static String getLastErrorMessage() {
        return lastErrorMessage == null ? "" : lastErrorMessage;
    }

    public static Path getActiveMediaRoot() {
        if (!storageHealthy || activeMediaRoot == null) {
            initializeForUser(activeUsername);
        }
        return activeMediaRoot;
    }

    public static String getActiveUsername() {
        return activeUsername;
    }

    public static boolean hasCustomFolder(String username) {
        return loadConfiguredCustomRoot(sanitizeUsername(username)) != null;
    }

    /**
     * Routes any file into one of the 5 subfolders (Audio, Video, Photos, Documents, Others)
     * based on case-insensitive file extension (with voice/audio hint support).
     */
    public static String resolveSubfolder(String fileName, String mediaTypeHint) {
        String ext = extractExtensionLower(fileName);
        if (AUDIO_EXTS.contains(ext)) return SUB_AUDIO;
        if (VIDEO_EXTS.contains(ext)) return SUB_VIDEO;
        if (PHOTO_EXTS.contains(ext)) return SUB_PHOTOS;
        if (DOCUMENT_EXTS.contains(ext)) return SUB_DOCUMENTS;
        if (ext.isEmpty() && "AUDIO".equalsIgnoreCase(mediaTypeHint)) return SUB_AUDIO;
        return SUB_OTHERS;
    }

    static String extractExtensionLower(String fileName) {
        if (fileName == null) return "";
        String cleaned = fileName.trim();
        int slash = Math.max(cleaned.lastIndexOf('/'), cleaned.lastIndexOf('\\'));
        if (slash >= 0) cleaned = cleaned.substring(slash + 1);
        int dot = cleaned.lastIndexOf('.');
        if (dot <= 0 || dot == cleaned.length() - 1) return "";
        return cleaned.substring(dot).toLowerCase(Locale.ROOT);
    }

    /** Returns a unique destination Path inside the Audio subfolder for a newly recorded voice message. */
    public static synchronized Path resolveVoiceRecordingPath() throws IOException {
        Path root = ensureHealthyRoot();
        if (root == null) {
            throw new IOException(FAILURE_NOTICE);
        }
        Path audioDir = root.resolve(SUB_AUDIO);
        Files.createDirectories(audioDir);
        return audioDir.resolve("voice_" + System.currentTimeMillis() + ".wav");
    }

    /**
     * Saves sent or received media bytes into the proper category subfolder inside activeMediaRoot.
     * Applies Mark-of-the-Web on received files (applyMotw=true) and enforces cache quota.
     */
    public static synchronized String saveMediaBytes(String originalFileName, byte[] bytes, String mediaTypeHint, boolean applyMotw) {
        if (bytes == null) return null;
        Path root = ensureHealthyRoot();
        if (root == null) return null;
        try {
            String cleaned = sanitizeFileName(originalFileName);
            if (cleaned.isEmpty()) return null;
            String sub = resolveSubfolder(cleaned, mediaTypeHint);
            Path targetDir = root.resolve(sub).normalize();
            if (!targetDir.startsWith(root)) {
                throw new SecurityException("Blocked path traversal in media category.");
            }
            Files.createDirectories(targetDir);

            String safeName = System.currentTimeMillis() + "_" + cleaned;
            Path out = targetDir.resolve(safeName).normalize();
            if (!out.startsWith(targetDir)) {
                throw new SecurityException("Blocked path traversal in media filename.");
            }
            enforceMediaCacheQuota(root, bytes.length);
            Files.write(out, bytes);
            if (applyMotw) {
                applyMarkOfTheWeb(out);
            }
            return out.toString();
        } catch (Exception e) {
            storageHealthy = false;
            lastErrorMessage = FAILURE_NOTICE;
            return null;
        }
    }

    /** Saves a contact/user avatar inside the hidden .avatars subfolder so user media folders stay clean. */
    public static synchronized String saveAvatarBytes(String safeId, byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        Path root = ensureHealthyRoot();
        if (root == null) return "";
        try {
            String cleaned = (safeId == null ? "user" : safeId).replaceAll("[^a-zA-Z0-9._-]", "_");
            while (cleaned.startsWith(".")) cleaned = cleaned.substring(1);
            if (cleaned.isEmpty()) cleaned = "user";
            Path avatarDir = root.resolve(SUB_AVATARS).normalize();
            Files.createDirectories(avatarDir);
            Path out = avatarDir.resolve("avatar_" + cleaned + ".png").normalize();
            if (!out.startsWith(avatarDir)) {
                throw new SecurityException("Blocked path traversal in avatar filename.");
            }
            Files.write(out, bytes);
            return out.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Attempts to locate an existing locally saved media file matching originalFileName
     * inside the expected category subfolder (used when reloading chat history across restarts).
     */
    public static String findSavedMedia(String originalFileName, String mediaTypeHint) {
        if (originalFileName == null || originalFileName.isBlank() || !isStorageHealthy()) return "";
        try {
            String cleaned = sanitizeFileName(originalFileName);
            if (cleaned.isEmpty()) return "";
            String sub = resolveSubfolder(cleaned, mediaTypeHint);
            Path dir = activeMediaRoot.resolve(sub);
            if (!Files.isDirectory(dir)) return "";
            String suffix = "_" + cleaned;
            try (var stream = Files.list(dir)) {
                return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString();
                        return n.equalsIgnoreCase(cleaned) || n.endsWith(suffix);
                    })
                    .max(Comparator.comparingLong(p -> {
                        try { return Files.getLastModifiedTime(p).toMillis(); } catch (Exception e) { return 0L; }
                    }))
                    .map(Path::toString)
                    .orElse("");
            }
        } catch (Exception e) {
            return "";
        }
    }

    /** Computes file counts and byte totals for each of the 5 media subfolders. */
    public static List<FolderStat> getFolderStats() {
        List<FolderStat> stats = new ArrayList<>();
        Path root = activeMediaRoot;
        for (String sub : MEDIA_SUBFOLDERS) {
            int count = 0;
            long bytes = 0L;
            if (root != null) {
                Path dir = root.resolve(sub);
                if (Files.isDirectory(dir)) {
                    try (var stream = Files.list(dir)) {
                        for (Path p : stream.filter(Files::isRegularFile).toList()) {
                            count++;
                            try { bytes += Files.size(p); } catch (Exception ignored) {}
                        }
                    } catch (Exception ignored) {}
                }
            }
            stats.add(new FolderStat(sub, count, bytes));
        }
        return stats;
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private static Path ensureHealthyRoot() {
        if (activeMediaRoot != null && Files.isDirectory(activeMediaRoot)) {
            return activeMediaRoot;
        }
        InitResult res = initializeForUser(activeUsername);
        return res.healthy() ? res.activeRoot() : null;
    }

    private static String sanitizeFileName(String raw) {
        if (raw == null || raw.isBlank()) return "file";
        String base = raw.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        base = base.replaceAll("[^a-zA-Z0-9._-]", "_");
        while (base.startsWith(".")) base = base.substring(1);
        return base.isEmpty() ? "file" : base;
    }

    private static void applyMarkOfTheWeb(Path filePath) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (!os.contains("win")) return;
        try {
            Path ads = Path.of(filePath.toString() + ":Zone.Identifier");
            Files.writeString(ads, "[ZoneTransfer]\r\nZoneId=3\r\n", StandardCharsets.UTF_8);
        } catch (Exception ignored) {}
    }

    private static void enforceMediaCacheQuota(Path root, long incomingBytes) {
        try {
            List<Path> allFiles = new ArrayList<>();
            long total = 0L;
            for (String sub : MEDIA_SUBFOLDERS) {
                Path dir = root.resolve(sub);
                if (!Files.isDirectory(dir)) continue;
                try (var stream = Files.list(dir)) {
                    for (Path p : stream.filter(Files::isRegularFile).toList()) {
                        allFiles.add(p);
                        try { total += Files.size(p); } catch (Exception ignored) {}
                    }
                }
            }
            if (total + incomingBytes <= MAX_MEDIA_CACHE_BYTES) return;
            allFiles.sort(Comparator.comparingLong(p -> {
                try { return Files.getLastModifiedTime(p).toMillis(); } catch (Exception e) { return 0L; }
            }));
            for (Path p : allFiles) {
                if (total + incomingBytes <= MAX_MEDIA_CACHE_BYTES) break;
                try {
                    long sz = Files.size(p);
                    if (Files.deleteIfExists(p)) total -= sz;
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    // ==================== PERSISTED STORAGE CONFIG ====================

    private static Path loadConfiguredCustomRoot(String safeUser) {
        if (!Files.exists(CONFIG_FILE)) return null;
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(CONFIG_FILE)) {
            props.load(in);
            String val = props.getProperty("media_root." + safeUser);
            if (val != null && !val.isBlank()) {
                return Path.of(val.trim()).toAbsolutePath().normalize();
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static void saveConfiguredCustomRoot(String safeUser, Path customRoot) {
        Properties props = new Properties();
        try {
            Files.createDirectories(CONFIG_DIR);
            if (Files.exists(CONFIG_FILE)) {
                try (InputStream in = Files.newInputStream(CONFIG_FILE)) {
                    props.load(in);
                }
            }
            props.setProperty("media_root." + safeUser, customRoot.toAbsolutePath().normalize().toString());
            try (OutputStream out = Files.newOutputStream(CONFIG_FILE)) {
                props.store(out, "Waylink Media Storage Preferences");
            }
        } catch (Exception ignored) {}
    }

    private static void clearConfiguredCustomRoot(String safeUser) {
        if (!Files.exists(CONFIG_FILE)) return;
        Properties props = new Properties();
        try {
            try (InputStream in = Files.newInputStream(CONFIG_FILE)) {
                props.load(in);
            }
            props.remove("media_root." + safeUser);
            try (OutputStream out = Files.newOutputStream(CONFIG_FILE)) {
                props.store(out, "Waylink Media Storage Preferences");
            }
        } catch (Exception ignored) {}
    }
}
