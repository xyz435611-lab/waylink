package chatapp;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Strict RFC 7519 HMAC-SHA256 (HS256) JWT builder and verifier with zero external JAR dependencies
 * so both the desktop app (jpackage) and cloud server (Docker) share identical token handling.
 */
public final class JwtUtil {

    public static final long ACCESS_TTL_SECONDS = 15L * 60L; // 15 minutes
    public static final long CLOCK_SKEW_SECONDS = 60L;
    public static final int MAX_JWT_LENGTH = 4096;
    public static final int MAX_CLAIM_LENGTH = 256;
    public static final int MIN_KEY_BYTES = 32;

    public record Claims(String sub, String sid, String deviceId, long iat, long exp) {
        public boolean isExpired(long nowEpochSeconds) {
            return exp <= nowEpochSeconds;
        }

        public String toJson() {
            return "{"
                + "\"sub\":\"" + escapeJson(sub) + "\","
                + "\"sid\":\"" + escapeJson(sid) + "\","
                + "\"device_id\":\"" + escapeJson(deviceId) + "\","
                + "\"iat\":" + iat + ","
                + "\"exp\":" + exp
                + "}";
        }
    }

    private JwtUtil() {}

    public static String createAccessToken(byte[] secretKey, String sub, String sid, String deviceId, long nowEpochSeconds) {
        if (secretKey == null || secretKey.length < MIN_KEY_BYTES) {
            throw new IllegalArgumentException("JWT signing key must be at least " + MIN_KEY_BYTES + " bytes.");
        }
        if (!isValidClaimString(sub) || !isValidClaimString(sid) || !isValidClaimString(deviceId) || nowEpochSeconds <= 0) {
            throw new IllegalArgumentException("Invalid JWT claim values.");
        }
        long exp = nowEpochSeconds + ACCESS_TTL_SECONDS;
        String headerJson = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";
        Claims claims = new Claims(sub, sid, deviceId, nowEpochSeconds, exp);
        String headerB64 = b64UrlEncode(headerJson.getBytes(StandardCharsets.UTF_8));
        String payloadB64 = b64UrlEncode(claims.toJson().getBytes(StandardCharsets.UTF_8));
        String signingInput = headerB64 + "." + payloadB64;
        String sigB64 = b64UrlEncode(hmacSha256(secretKey, signingInput));
        return signingInput + "." + sigB64;
    }

    /**
     * Verifies HS256 header, constant-time HMAC signature, strict JSON claims, and time invariants.
     * If allowExpired is false, returns null when exp <= nowEpochSeconds.
     */
    public static Claims verifyAndParse(byte[] secretKey, String jwt, boolean allowExpired, long nowEpochSeconds) {
        if (jwt == null || jwt.isBlank() || jwt.length() > MAX_JWT_LENGTH) return null;
        if (secretKey == null || secretKey.length < MIN_KEY_BYTES) return null;
        String trimmed = jwt.trim();
        String[] parts = trimmed.split("\\.", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) return null;

        if (!verifyHeader(parts[0])) {
            return null;
        }

        String signingInput = parts[0] + "." + parts[1];
        byte[] expectedSig = hmacSha256(secretKey, signingInput);
        byte[] actualSig;
        try {
            actualSig = Base64.getUrlDecoder().decode(parts[2]);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (!MessageDigest.isEqual(expectedSig, actualSig)) {
            return null;
        }

        Claims claims = parsePayload(parts[1]);
        if (claims == null) return null;

        // Enforce strict time & lifetime invariants
        if (claims.iat() <= 0 || claims.exp() <= claims.iat()) return null;
        if ((claims.exp() - claims.iat()) > ACCESS_TTL_SECONDS + CLOCK_SKEW_SECONDS) return null;
        if (claims.iat() > nowEpochSeconds + CLOCK_SKEW_SECONDS) return null;
        if (!allowExpired && claims.isExpired(nowEpochSeconds)) {
            return null;
        }
        return claims;
    }

    /** Decodes claims payload on the client for local encrypted vault metadata inspection. */
    public static Claims decodeUnverified(String jwt) {
        if (jwt == null || jwt.isBlank() || jwt.length() > MAX_JWT_LENGTH) return null;
        String[] parts = jwt.trim().split("\\.", -1);
        if (parts.length != 3 || parts[1].isEmpty()) return null;
        return parsePayload(parts[1]);
    }

    private static boolean verifyHeader(String headerB64) {
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(headerB64);
            if (decoded.length > 512) return false;
            String json = new String(decoded, StandardCharsets.UTF_8);
            Map<String, Object> header = new StrictJsonParser(json).parseObject();
            if (header.size() != 2) return false;
            Object alg = header.get("alg");
            Object typ = header.get("typ");
            return "HS256".equals(alg) && "JWT".equals(typ);
        } catch (Exception e) {
            return false;
        }
    }

    private static Claims parsePayload(String payloadB64) {
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(payloadB64);
            if (decoded.length > MAX_JWT_LENGTH) return null;
            String json = new String(decoded, StandardCharsets.UTF_8);
            Map<String, Object> obj = new StrictJsonParser(json).parseObject();
            if (obj.size() != 5) return null;
            if (!(obj.get("sub") instanceof String sub)
                || !(obj.get("sid") instanceof String sid)
                || !(obj.get("device_id") instanceof String deviceId)
                || !(obj.get("iat") instanceof Long iat)
                || !(obj.get("exp") instanceof Long exp)) {
                return null;
            }
            if (!isValidClaimString(sub) || !isValidClaimString(sid) || !isValidClaimString(deviceId)) {
                return null;
            }
            if (iat <= 0 || exp <= iat) return null;
            return new Claims(sub, sid, deviceId, iat, exp);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isValidClaimString(String s) {
        if (s == null || s.isBlank() || s.length() > MAX_CLAIM_LENGTH) return false;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) < 0x20) return false;
        }
        return true;
    }

    private static byte[] hmacSha256(byte[] key, String input) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    private static String b64UrlEncode(byte[] data) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.toString();
    }

    /**
     * Strict RFC 8259 flat-object JSON parser that rejects duplicate keys, wrong types,
     * trailing tokens, and malformed escapes.
     */
    private static final class StrictJsonParser {
        private final String s;
        private int pos;

        StrictJsonParser(String s) {
            this.s = s;
        }

        Map<String, Object> parseObject() {
            skipWs();
            expect('{');
            skipWs();
            Map<String, Object> map = new LinkedHashMap<>();
            if (peek() == '}') {
                pos++;
                skipWs();
                if (pos != s.length()) throw new IllegalArgumentException("Trailing JSON content");
                return map;
            }
            while (true) {
                skipWs();
                String key = readString();
                if (map.containsKey(key)) {
                    throw new IllegalArgumentException("Duplicate JSON key: " + key);
                }
                skipWs();
                expect(':');
                skipWs();
                Object val;
                char c = peek();
                if (c == '"') {
                    val = readString();
                } else if (c == '-' || (c >= '0' && c <= '9')) {
                    val = readLong();
                } else {
                    throw new IllegalArgumentException("Unsupported JSON value type");
                }
                map.put(key, val);
                skipWs();
                char next = peek();
                if (next == ',') {
                    pos++;
                } else if (next == '}') {
                    pos++;
                    break;
                } else {
                    throw new IllegalArgumentException("Malformed JSON object");
                }
            }
            skipWs();
            if (pos != s.length()) {
                throw new IllegalArgumentException("Trailing JSON content");
            }
            return map;
        }

        private String readString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c < 0x20) throw new IllegalArgumentException("Unescaped control char");
                if (c == '\\') {
                    if (pos >= s.length()) throw new IllegalArgumentException("Truncated escape");
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > s.length()) throw new IllegalArgumentException("Truncated unicode escape");
                            String hex = s.substring(pos, pos + 4);
                            pos += 4;
                            sb.append((char) Integer.parseInt(hex, 16));
                        }
                        default -> throw new IllegalArgumentException("Invalid JSON escape");
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        private Long readLong() {
            int start = pos;
            if (peek() == '-') pos++;
            if (pos >= s.length() || !Character.isDigit(s.charAt(pos))) {
                throw new IllegalArgumentException("Invalid JSON integer");
            }
            while (pos < s.length() && Character.isDigit(s.charAt(pos))) {
                pos++;
            }
            if (pos < s.length() && (s.charAt(pos) == '.' || s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                throw new IllegalArgumentException("Floating point not allowed in integer claim");
            }
            return Long.parseLong(s.substring(start, pos));
        }

        private void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') pos++;
                else break;
            }
        }

        private char peek() {
            if (pos >= s.length()) throw new IllegalArgumentException("Unexpected end of JSON");
            return s.charAt(pos);
        }

        private void expect(char expected) {
            if (peek() != expected) throw new IllegalArgumentException("Expected '" + expected + "'");
            pos++;
        }
    }
}
