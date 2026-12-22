package chatapp;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.*;
import java.security.SecureRandom;
import java.util.*;

/**
 * Encrypted local multi-account session vault (~/.waylink/sessions.vault).
 * Encrypts all JWTs, rotating refresh tokens, and session claims with AES-256-GCM
 * using an owner-ACL protected vault key bound to the local OS user/device context.
 */
public final class SessionStore {

    public record SavedSession(
        String email,
        String sub,
        String sid,
        String deviceId,
        long iat,
        long exp,
        String accessJwt,
        String refreshToken,
        long sessionExpiresAtMs,
        int ttlDays,
        String displayName,
        String username,
        String avatarPath,
        String avatarColorHex,
        String lastIp,
        long lastLoginMs
    ) {
        public boolean isSessionExpired() {
            return sessionExpiresAtMs > 0 && sessionExpiresAtMs <= System.currentTimeMillis();
        }
    }

    private static final Path DIR = Path.of(System.getProperty("user.home", "."), ".waylink");
    private static final Path VAULT_FILE = DIR.resolve("sessions.vault");
    private static final Path KEY_FILE = DIR.resolve(".vault.key");
    private static final Path DEVICE_FILE = DIR.resolve(".device.id");
    private static final Path LEGACY_1 = DIR.resolve("session.properties");
    private static final Path LEGACY_2 = Path.of("waylink_session.properties");
    private static final SecureRandom RNG = new SecureRandom();

    private SessionStore() {}

    public static synchronized String getDeviceId() {
        try {
            Files.createDirectories(DIR);
            if (Files.exists(DEVICE_FILE)) {
                String id = Files.readString(DEVICE_FILE, StandardCharsets.UTF_8).trim();
                if (!id.isBlank()) return id;
            }
            String generated = "DEVICE-" + UUID.randomUUID().toString().toUpperCase();
            Files.writeString(DEVICE_FILE, generated, StandardCharsets.UTF_8);
            restrictPermissions(DEVICE_FILE);
            return generated;
        } catch (IOException e) {
            return "DEVICE-LOCAL";
        }
    }

    public static String getDeviceName() {
        String os = System.getProperty("os.name", "Desktop");
        String host = "PC";
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception ignored) {}
        return os + " (" + host + ")";
    }

    private static String getCurrentIP() {
        try {
            return InetAddress.getLocalHost().getHostAddress();
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static void cleanupLegacyFiles() {
        try { Files.deleteIfExists(LEGACY_1); } catch (IOException ignored) {}
        try { Files.deleteIfExists(LEGACY_2); } catch (IOException ignored) {}
    }

    private static void restrictPermissions(Path path) {
        try {
            boolean isDir = Files.isDirectory(path);
            if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
                Set<PosixFilePermission> perms = isDir
                    ? EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)
                    : EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
                Files.setPosixFilePermissions(path, perms);
            } else if (FileSystems.getDefault().supportedFileAttributeViews().contains("acl")) {
                AclFileAttributeView view = Files.getFileAttributeView(path, AclFileAttributeView.class);
                UserPrincipal owner = Files.getOwner(path);
                if (view != null && owner != null) {
                    AclEntry.Builder eb = AclEntry.newBuilder()
                        .setType(AclEntryType.ALLOW)
                        .setPrincipal(owner)
                        .setPermissions(EnumSet.allOf(AclEntryPermission.class));
                    if (isDir) {
                        eb.setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT);
                    }
                    view.setAcl(List.of(eb.build()));
                }
            }
        } catch (Exception e) {
            System.err.println("[waylink-vault] Warning: could not restrict permissions on " + path.getFileName() + ": " + e.getMessage());
        }
    }

    private static final byte[] DPAPI_MAGIC = "DPAPI1:".getBytes(StandardCharsets.US_ASCII);
    private static final int CRYPTPROTECT_UI_FORBIDDEN = 0x01;
    private static final MemoryLayout DATA_BLOB_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("cbData"),
        MemoryLayout.paddingLayout(4),
        ValueLayout.ADDRESS.withName("pbData")
    );

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /** SA-07: Wraps vault key with native Windows DPAPI (CurrentUser scope) via Java FFM so offline disk theft cannot decrypt it. */
    @SuppressWarnings("restricted")
    private static byte[] dpapiProtect(byte[] plaintext) {
        if (!isWindows() || plaintext == null || plaintext.length == 0) return null;
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup crypt32 = SymbolLookup.libraryLookup("Crypt32.dll", arena);
            SymbolLookup kernel32 = SymbolLookup.libraryLookup("Kernel32.dll", arena);
            MethodHandle protect = linker.downcallHandle(
                crypt32.find("CryptProtectData").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                    ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
            );
            MethodHandle localFree = linker.downcallHandle(
                kernel32.find("LocalFree").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );

            MemorySegment inBytes = arena.allocate(plaintext.length);
            inBytes.copyFrom(MemorySegment.ofArray(plaintext));
            MemorySegment inBlob = arena.allocate(DATA_BLOB_LAYOUT);
            inBlob.set(ValueLayout.JAVA_INT, 0, plaintext.length);
            inBlob.set(ValueLayout.ADDRESS, 8, inBytes);

            MemorySegment outBlob = arena.allocate(DATA_BLOB_LAYOUT);
            int ok = (int) protect.invoke(
                inBlob, MemorySegment.NULL, MemorySegment.NULL,
                MemorySegment.NULL, MemorySegment.NULL, CRYPTPROTECT_UI_FORBIDDEN, outBlob
            );
            if (ok == 0) return null;
            int outLen = outBlob.get(ValueLayout.JAVA_INT, 0);
            MemorySegment outPtr = outBlob.get(ValueLayout.ADDRESS, 8);
            try {
                if (outLen <= 0 || outPtr.equals(MemorySegment.NULL)) return null;
                byte[] protectedBytes = outPtr.reinterpret(outLen).toArray(ValueLayout.JAVA_BYTE);
                byte[] tagged = new byte[DPAPI_MAGIC.length + protectedBytes.length];
                System.arraycopy(DPAPI_MAGIC, 0, tagged, 0, DPAPI_MAGIC.length);
                System.arraycopy(protectedBytes, 0, tagged, DPAPI_MAGIC.length, protectedBytes.length);
                return tagged;
            } finally {
                if (!outPtr.equals(MemorySegment.NULL)) {
                    localFree.invoke(outPtr);
                }
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** SA-07: Unwraps a DPAPI-protected vault key blob bound to the current Windows user account. */
    @SuppressWarnings("restricted")
    private static byte[] dpapiUnprotect(byte[] taggedBlob) {
        if (!isWindows() || taggedBlob == null || taggedBlob.length <= DPAPI_MAGIC.length) return null;
        for (int i = 0; i < DPAPI_MAGIC.length; i++) {
            if (taggedBlob[i] != DPAPI_MAGIC[i]) return null;
        }
        int cipherLen = taggedBlob.length - DPAPI_MAGIC.length;
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup crypt32 = SymbolLookup.libraryLookup("Crypt32.dll", arena);
            SymbolLookup kernel32 = SymbolLookup.libraryLookup("Kernel32.dll", arena);
            MethodHandle unprotect = linker.downcallHandle(
                crypt32.find("CryptUnprotectData").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                    ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
            );
            MethodHandle localFree = linker.downcallHandle(
                kernel32.find("LocalFree").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );

            MemorySegment inBytes = arena.allocate(cipherLen);
            inBytes.copyFrom(MemorySegment.ofArray(Arrays.copyOfRange(taggedBlob, DPAPI_MAGIC.length, taggedBlob.length)));
            MemorySegment inBlob = arena.allocate(DATA_BLOB_LAYOUT);
            inBlob.set(ValueLayout.JAVA_INT, 0, cipherLen);
            inBlob.set(ValueLayout.ADDRESS, 8, inBytes);

            MemorySegment outBlob = arena.allocate(DATA_BLOB_LAYOUT);
            int ok = (int) unprotect.invoke(
                inBlob, MemorySegment.NULL, MemorySegment.NULL,
                MemorySegment.NULL, MemorySegment.NULL, CRYPTPROTECT_UI_FORBIDDEN, outBlob
            );
            if (ok == 0) return null;
            int outLen = outBlob.get(ValueLayout.JAVA_INT, 0);
            MemorySegment outPtr = outBlob.get(ValueLayout.ADDRESS, 8);
            try {
                if (outLen <= 0 || outPtr.equals(MemorySegment.NULL)) return null;
                return outPtr.reinterpret(outLen).toArray(ValueLayout.JAVA_BYTE);
            } finally {
                if (!outPtr.equals(MemorySegment.NULL)) {
                    localFree.invoke(outPtr);
                }
            }
        } catch (Throwable t) {
            return null;
        }
    }

    static void restrictPathOwnerOnly(Path path) {
        restrictPermissions(path);
    }

    static byte[] protectKeyMaterial(byte[] plaintext) {
        byte[] wrapped = dpapiProtect(plaintext);
        return wrapped != null ? wrapped : plaintext;
    }

    static byte[] unprotectKeyMaterial(byte[] stored) {
        byte[] unwrapped = dpapiUnprotect(stored);
        return unwrapped != null ? unwrapped : stored;
    }

    private static void saveKeyFile(byte[] rawSeed) throws IOException {
        byte[] wrapped = dpapiProtect(rawSeed);
        Files.write(KEY_FILE, wrapped != null ? wrapped : rawSeed);
        restrictPermissions(KEY_FILE);
    }

    private static byte[] loadOrCreateVaultKey() throws Exception {
        Files.createDirectories(DIR);
        restrictPermissions(DIR);
        byte[] rawSeed = null;
        if (Files.exists(KEY_FILE)) {
            byte[] onDisk = Files.readAllBytes(KEY_FILE);
            byte[] unwrapped = dpapiUnprotect(onDisk);
            if (unwrapped != null && unwrapped.length >= 32) {
                rawSeed = unwrapped;
            } else if (onDisk.length == 32) {
                // Transparently upgrade legacy plaintext .vault.key to DPAPI-protected storage
                rawSeed = onDisk;
                saveKeyFile(rawSeed);
            }
        }
        if (rawSeed == null || rawSeed.length < 32) {
            rawSeed = new byte[32];
            RNG.nextBytes(rawSeed);
            saveKeyFile(rawSeed);
        }
        String context = System.getProperty("user.name", "u") + "|"
            + System.getProperty("user.home", "h") + "|"
            + System.getenv().getOrDefault("COMPUTERNAME", "waylink-host") + "|"
            + Base64.getEncoder().encodeToString(rawSeed);
        byte[] fixedSalt = Arrays.copyOf(rawSeed, 16);
        PBEKeySpec spec = new PBEKeySpec(context.toCharArray(), fixedSalt, 65536, 256);
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
    }

    private static byte[] encryptAesGcm(String plaintextJson) throws Exception {
        byte[] key = loadOrCreateVaultKey();
        byte[] iv = new byte[12];
        RNG.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        byte[] ct = cipher.doFinal(plaintextJson.getBytes(StandardCharsets.UTF_8));
        byte[] combined = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, combined, 0, iv.length);
        System.arraycopy(ct, 0, combined, iv.length, ct.length);
        return combined;
    }

    private static String decryptAesGcm(byte[] combined) throws Exception {
        if (combined == null || combined.length < 28) return null;
        byte[] key = loadOrCreateVaultKey();
        byte[] iv = Arrays.copyOfRange(combined, 0, 12);
        byte[] ct = Arrays.copyOfRange(combined, 12, combined.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        byte[] pt = cipher.doFinal(ct);
        return new String(pt, StandardCharsets.UTF_8);
    }

    private static final class VaultData {
        String activeEmail = "";
        final Map<String, SavedSession> accounts = new LinkedHashMap<>();
    }

    private static synchronized VaultData readVault() {
        cleanupLegacyFiles();
        VaultData data = new VaultData();
        if (!Files.exists(VAULT_FILE)) return data;
        try {
            String json = decryptAesGcm(Files.readAllBytes(VAULT_FILE));
            if (json == null || json.isBlank()) return data;
            String[] lines = json.split("\n");
            for (String line : lines) {
                String t = line.trim();
                if (t.startsWith("\"active_email\":")) {
                    data.activeEmail = unquoteField(t, "active_email");
                } else if (t.startsWith("{\"sub\":")) {
                    SavedSession s = parseSessionJsonLine(t);
                    if (s != null && !s.isSessionExpired()) {
                        data.accounts.put(s.email().toLowerCase(), s);
                    }
                }
            }
            if (!data.activeEmail.isEmpty() && !data.accounts.containsKey(data.activeEmail.toLowerCase())) {
                data.activeEmail = "";
            }
        } catch (Exception ignored) {}
        return data;
    }

    private static synchronized void writeVault(VaultData data) {
        cleanupLegacyFiles();
        try {
            Files.createDirectories(DIR);
            StringBuilder sb = new StringBuilder();
            sb.append("{\n");
            sb.append("  \"device_id\":\"").append(esc(getDeviceId())).append("\",\n");
            sb.append("  \"active_email\":\"").append(esc(data.activeEmail == null ? "" : data.activeEmail.toLowerCase())).append("\",\n");
            sb.append("  \"sessions\":[\n");
            int idx = 0;
            for (SavedSession s : data.accounts.values()) {
                if (s.isSessionExpired()) continue;
                if (idx++ > 0) sb.append(",\n");
                sb.append("    ").append(serializeSessionJsonLine(s));
            }
            sb.append("\n  ]\n}");
            byte[] encrypted = encryptAesGcm(sb.toString());
            Files.write(VAULT_FILE, encrypted);
            restrictPermissions(VAULT_FILE);
        } catch (Exception ignored) {}
    }

    private static String serializeSessionJsonLine(SavedSession s) {
        return "{\"sub\":\"" + esc(s.sub())
            + "\",\"sid\":\"" + esc(s.sid())
            + "\",\"device_id\":\"" + esc(s.deviceId())
            + "\",\"iat\":" + s.iat()
            + ",\"exp\":" + s.exp()
            + ",\"email\":\"" + esc(s.email())
            + "\",\"access_jwt\":\"" + esc(s.accessJwt())
            + "\",\"refresh_token\":\"" + esc(s.refreshToken())
            + "\",\"session_expires_ms\":" + s.sessionExpiresAtMs()
            + ",\"ttl_days\":" + s.ttlDays()
            + ",\"display_name_b64\":\"" + b64(s.displayName())
            + "\",\"username_b64\":\"" + b64(s.username())
            + "\",\"avatar_path_b64\":\"" + b64(s.avatarPath())
            + "\",\"avatar_color\":\"" + esc(s.avatarColorHex())
            + "\",\"ip\":\"" + esc(s.lastIp())
            + "\",\"last_login_ms\":" + s.lastLoginMs()
            + "}";
    }

    private static SavedSession parseSessionJsonLine(String line) {
        try {
            String sub = unquoteField(line, "sub");
            String sid = unquoteField(line, "sid");
            String dev = unquoteField(line, "device_id");
            long iat = longField(line, "iat");
            long exp = longField(line, "exp");
            String email = unquoteField(line, "email");
            String jwt = unquoteField(line, "access_jwt");
            String refresh = unquoteField(line, "refresh_token");
            long sessExp = longField(line, "session_expires_ms");
            int ttl = (int) longField(line, "ttl_days");
            String dName = unb64(unquoteField(line, "display_name_b64"));
            String uname = unb64(unquoteField(line, "username_b64"));
            String avPath = unb64(unquoteField(line, "avatar_path_b64"));
            String avColor = unquoteField(line, "avatar_color");
            String ip = unquoteField(line, "ip");
            long lastLogin = longField(line, "last_login_ms");
            if (email.isBlank() || jwt.isBlank() || refresh.isBlank()) return null;
            return new SavedSession(email, sub, sid, dev, iat, exp, jwt, refresh, sessExp, ttl <= 0 ? 30 : ttl,
                dName, uname, avPath, avColor.isBlank() ? "#6415D5" : avColor, ip, lastLogin);
        } catch (Exception e) {
            return null;
        }
    }

    public static synchronized void saveSession(Models.UserProfile user, String accessJwt, String refreshToken,
                                                long sessionExpiresAtMs, int ttlDays) {
        if (user == null || user.email == null || accessJwt == null || refreshToken == null) return;
        JwtUtil.Claims claims = JwtUtil.decodeUnverified(accessJwt);
        String sub = claims != null ? claims.sub() : user.email.toLowerCase();
        String sid = claims != null ? claims.sid() : "0";
        String devId = claims != null ? claims.deviceId() : getDeviceId();
        long iat = claims != null ? claims.iat() : System.currentTimeMillis() / 1000L;
        long exp = claims != null ? claims.exp() : (System.currentTimeMillis() / 1000L + 900L);
        String colorHex = "#6415D5";
        if (user.avatarColor != null) {
            colorHex = String.format("#%02X%02X%02X",
                (int) Math.round(user.avatarColor.getRed() * 255),
                (int) Math.round(user.avatarColor.getGreen() * 255),
                (int) Math.round(user.avatarColor.getBlue() * 255));
        }

        VaultData vault = readVault();
        SavedSession prev = vault.accounts.get(user.email.trim().toLowerCase());
        long loginTs = prev != null && prev.lastLoginMs() > 0 ? prev.lastLoginMs() : System.currentTimeMillis();
        SavedSession entry = new SavedSession(
            user.email.trim().toLowerCase(),
            sub, sid, devId, iat, exp,
            accessJwt, refreshToken,
            sessionExpiresAtMs,
            ttlDays <= 0 ? 30 : ttlDays,
            user.getFullName(),
            user.username == null ? "" : user.username,
            user.avatarPath == null ? "" : user.avatarPath,
            colorHex,
            getCurrentIP(),
            loginTs
        );
        vault.accounts.put(entry.email(), entry);
        vault.activeEmail = entry.email();
        writeVault(vault);
    }

    public static synchronized void updateTokens(String email, String newAccessJwt, String newRefreshToken, long newExpiresAtMs) {
        if (email == null || newAccessJwt == null || newRefreshToken == null) return;
        VaultData vault = readVault();
        SavedSession old = vault.accounts.get(email.trim().toLowerCase());
        if (old == null) return;
        JwtUtil.Claims claims = JwtUtil.decodeUnverified(newAccessJwt);
        SavedSession updated = new SavedSession(
            old.email(),
            claims != null ? claims.sub() : old.sub(),
            claims != null ? claims.sid() : old.sid(),
            claims != null ? claims.deviceId() : old.deviceId(),
            claims != null ? claims.iat() : old.iat(),
            claims != null ? claims.exp() : old.exp(),
            newAccessJwt,
            newRefreshToken,
            newExpiresAtMs > 0 ? newExpiresAtMs : old.sessionExpiresAtMs(),
            old.ttlDays(),
            old.displayName(),
            old.username(),
            old.avatarPath(),
            old.avatarColorHex(),
            getCurrentIP(),
            old.lastLoginMs()
        );
        vault.accounts.put(updated.email(), updated);
        writeVault(vault);
    }

    public static synchronized void updateSessionExpiry(String email, long newExpiresAtMs, int ttlDays) {
        if (email == null) return;
        VaultData vault = readVault();
        SavedSession old = vault.accounts.get(email.trim().toLowerCase());
        if (old == null) return;
        SavedSession updated = new SavedSession(
            old.email(), old.sub(), old.sid(), old.deviceId(), old.iat(), old.exp(),
            old.accessJwt(), old.refreshToken(), newExpiresAtMs, ttlDays,
            old.displayName(), old.username(), old.avatarPath(), old.avatarColorHex(),
            old.lastIp(), old.lastLoginMs()
        );
        vault.accounts.put(updated.email(), updated);
        writeVault(vault);
    }

    public static synchronized SavedSession loadActiveSession() {
        VaultData vault = readVault();
        if (vault.activeEmail == null || vault.activeEmail.isBlank()) return null;
        SavedSession s = vault.accounts.get(vault.activeEmail.toLowerCase());
        if (s != null && s.isSessionExpired()) {
            vault.accounts.remove(vault.activeEmail.toLowerCase());
            vault.activeEmail = "";
            writeVault(vault);
            return null;
        }
        return s;
    }

    public static synchronized SavedSession getSavedAccount(String email) {
        if (email == null) return null;
        VaultData vault = readVault();
        SavedSession s = vault.accounts.get(email.trim().toLowerCase());
        if (s != null && s.isSessionExpired()) {
            vault.accounts.remove(email.trim().toLowerCase());
            if (email.trim().equalsIgnoreCase(vault.activeEmail)) vault.activeEmail = "";
            writeVault(vault);
            return null;
        }
        return s;
    }

    public static synchronized List<SavedSession> listSavedAccounts() {
        VaultData vault = readVault();
        return new ArrayList<>(vault.accounts.values());
    }

    /** Detaches active auto-login without revoking saved tokens, enabling multi-account switching on WelcomeView. */
    public static synchronized void clearActiveOnly() {
        VaultData vault = readVault();
        vault.activeEmail = "";
        writeVault(vault);
    }

    /** Removes a specific account's session from the local vault (on Logout, Revoke, or Expiry). */
    public static synchronized void removeAccount(String email) {
        if (email == null) return;
        VaultData vault = readVault();
        String key = email.trim().toLowerCase();
        vault.accounts.remove(key);
        if (key.equalsIgnoreCase(vault.activeEmail)) {
            vault.activeEmail = "";
        }
        writeVault(vault);
    }

    public static synchronized boolean shouldSkip2FA(String email) {
        SavedSession s = getSavedAccount(email);
        if (s == null || s.isSessionExpired()) return false;
        String currentIP = getCurrentIP();
        if (s.lastIp() == null || s.lastIp().isBlank() || "unknown".equals(currentIP) || !s.lastIp().equals(currentIP)) {
            return false;
        }
        long diff = System.currentTimeMillis() - s.lastLoginMs();
        long fiveDaysMs = 5L * 24 * 60 * 60 * 1000;
        return diff >= 0 && diff <= fiveDaysMs;
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "").replace("\r", "");
    }

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString((s == null ? "" : s).getBytes(StandardCharsets.UTF_8));
    }

    private static String unb64(String s) {
        if (s == null || s.isEmpty()) return "";
        try {
            return new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static String unquoteField(String json, String key) {
        String needle = "\"" + key + "\":\"";
        int idx = json.indexOf(needle);
        if (idx < 0) return "";
        int start = idx + needle.length();
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                sb.append(json.charAt(++i));
            } else if (c == '"') {
                return sb.toString();
            } else {
                sb.append(c);
            }
        }
        return "";
    }

    private static long longField(String json, String key) {
        String needle = "\"" + key + "\":";
        int idx = json.indexOf(needle);
        if (idx < 0) return 0L;
        int start = idx + needle.length();
        int end = start;
        while (end < json.length() && (Character.isDigit(json.charAt(end)) || json.charAt(end) == '-')) end++;
        if (end == start) return 0L;
        return Long.parseLong(json.substring(start, end));
    }
}
