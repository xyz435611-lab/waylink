package chatapp;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Set;

public class SecurityUtil {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int LEGACY_ITERATIONS = 65536;
    private static final int CURRENT_ITERATIONS = 600000;
    private static final int MIN_ITERATIONS = 10000;
    private static final int MAX_ITERATIONS = 2000000;
    private static final int SALT_BYTES = 16;
    private static final int KEY_BYTES = 32;
    private static final int KEY_LENGTH = KEY_BYTES * 8;
    public static final int MAX_PASSWORD_LENGTH = 256;
    private static final String FORMAT_PREFIX = "pbkdf2_sha256";

    private static final Set<String> COMMON_SUBSTRINGS = Set.of(
        "password", "123456", "qwerty", "admin123", "letmein", "welcome", "iloveyou", "abc123", "111111", "000000"
    );

    public static String validatePasswordStrength(String password) {
        if (password == null) {
            return "Password must be at least 8 characters long.";
        }
        String norm = Normalizer.normalize(password, Normalizer.Form.NFKC);
        if (norm.length() < 8) {
            return "Password must be at least 8 characters long.";
        }
        if (norm.length() > MAX_PASSWORD_LENGTH) {
            return "Password must not exceed " + MAX_PASSWORD_LENGTH + " characters.";
        }
        boolean hasUpper = false, hasLower = false, hasDigit = false, hasSpecial = false;
        for (int i = 0; i < norm.length(); i++) {
            char ch = norm.charAt(i);
            if (Character.isUpperCase(ch)) hasUpper = true;
            else if (Character.isLowerCase(ch)) hasLower = true;
            else if (Character.isDigit(ch)) hasDigit = true;
            else hasSpecial = true;
        }
        if (!hasUpper || !hasLower || !hasDigit || !hasSpecial) {
            return "Password must include uppercase, lowercase, a number, and a special character.";
        }
        String lower = norm.toLowerCase();
        for (String common : COMMON_SUBSTRINGS) {
            if (lower.contains(common)) {
                return "Password is too common. Choose a stronger password.";
            }
        }
        return null;
    }

    public static String hashPassword(String password) {
        if (password == null || password.length() > MAX_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("Invalid password length.");
        }
        String norm = Normalizer.normalize(password, Normalizer.Form.NFKC);
        char[] chars = norm.toCharArray();
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        try {
            byte[] hash = pbkdf2(chars, salt, CURRENT_ITERATIONS);
            HexFormat hex = HexFormat.of();
            return FORMAT_PREFIX + "$" + CURRENT_ITERATIONS + "$" + hex.formatHex(salt) + "$" + hex.formatHex(hash);
        } finally {
            Arrays.fill(chars, '\0');
        }
    }

    public static boolean verifyPassword(String password, String stored) {
        if (password == null || stored == null || password.length() > MAX_PASSWORD_LENGTH) {
            return false;
        }
        String norm = Normalizer.normalize(password, Normalizer.Form.NFKC);
        char[] chars = norm.toCharArray();
        try {
            int iterations;
            String saltHex;
            String hashHex;
            if (stored.startsWith(FORMAT_PREFIX + "$")) {
                String[] parts = stored.split("\\$", -1);
                if (parts.length != 4) return false;
                try {
                    iterations = Integer.parseInt(parts[1]);
                } catch (NumberFormatException e) {
                    return false;
                }
                if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) return false;
                saltHex = parts[2];
                hashHex = parts[3];
            } else {
                int colon = stored.indexOf(':');
                if (colon <= 0 || stored.indexOf(':', colon + 1) >= 0) return false;
                iterations = LEGACY_ITERATIONS;
                saltHex = stored.substring(0, colon);
                hashHex = stored.substring(colon + 1);
            }

            if (saltHex.length() != SALT_BYTES * 2 || hashHex.length() != KEY_BYTES * 2) {
                return false;
            }
            byte[] salt;
            byte[] expected;
            try {
                HexFormat hex = HexFormat.of();
                salt = hex.parseHex(saltHex);
                expected = hex.parseHex(hashHex);
            } catch (IllegalArgumentException e) {
                return false;
            }
            if (salt.length != SALT_BYTES || expected.length != KEY_BYTES) {
                return false;
            }
            byte[] actual = pbkdf2(chars, salt, iterations);
            return MessageDigest.isEqual(expected, actual);
        } finally {
            Arrays.fill(chars, '\0');
        }
    }

    /** Returns true if the stored hash uses a legacy format or fewer than CURRENT_ITERATIONS rounds. */
    public static boolean needsRehash(String stored) {
        if (stored == null || !stored.startsWith(FORMAT_PREFIX + "$")) return true;
        String[] parts = stored.split("\\$", -1);
        if (parts.length != 4) return true;
        try {
            return Integer.parseInt(parts[1]) < CURRENT_ITERATIONS;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    public static String generateVerificationCode() {
        int code = 100000 + RANDOM.nextInt(900000);
        return String.valueOf(code);
    }

    public static String generateToken() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String hashToken(String token) {
        if (token == null) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static byte[] pbkdf2(char[] password, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, KEY_LENGTH);
        try {
            SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return skf.generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("PBKDF2 unavailable", e);
        } finally {
            spec.clearPassword();
        }
    }
}
