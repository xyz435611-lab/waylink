package chatapp;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

/**
 * RFC 7519 HMAC-SHA256 (HS256) JWT builder and verifier with zero external JAR dependencies
 * so both the desktop app (jpackage) and cloud server (Docker) share identical token handling.
 */
public final class JwtUtil {

    public static final long ACCESS_TTL_SECONDS = 15L * 60L; // 15 minutes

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
     * Verifies HS256 signature in constant time and parses claims.
     * If allowExpired is false, returns null when exp <= nowEpochSeconds.
     */
    public static Claims verifyAndParse(byte[] secretKey, String jwt, boolean allowExpired, long nowEpochSeconds) {
        if (jwt == null || jwt.isBlank() || secretKey == null || secretKey.length < 16) return null;
        String[] parts = jwt.trim().split("\\.");
        if (parts.length != 3) return null;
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
        if (!allowExpired && claims.isExpired(nowEpochSeconds)) {
            return null;
        }
        return claims;
    }

    /** Decodes claims payload on the client for local encrypted vault metadata inspection. */
    public static Claims decodeUnverified(String jwt) {
        if (jwt == null || jwt.isBlank()) return null;
        String[] parts = jwt.trim().split("\\.");
        if (parts.length != 3) return null;
        return parsePayload(parts[1]);
    }

    private static Claims parsePayload(String payloadB64) {
        try {
            String json = new String(Base64.getUrlDecoder().decode(payloadB64), StandardCharsets.UTF_8);
            String sub = extractString(json, "sub");
            String sid = extractString(json, "sid");
            String deviceId = extractString(json, "device_id");
            long iat = extractLong(json, "iat");
            long exp = extractLong(json, "exp");
            if (sub == null || sid == null || deviceId == null || exp <= 0) return null;
            return new Claims(sub, sid, deviceId, iat, exp);
        } catch (Exception e) {
            return null;
        }
    }

    private static String extractString(String json, String key) {
        String needle = "\"" + key + "\":\"";
        int idx = json.indexOf(needle);
        if (idx < 0) return null;
        int start = idx + needle.length();
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                char next = json.charAt(++i);
                sb.append(next);
            } else if (c == '"') {
                return sb.toString();
            } else {
                sb.append(c);
            }
        }
        return null;
    }

    private static long extractLong(String json, String key) {
        String needle = "\"" + key + "\":";
        int idx = json.indexOf(needle);
        if (idx < 0) return -1L;
        int start = idx + needle.length();
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) start++;
        int end = start;
        while (end < json.length() && (Character.isDigit(json.charAt(end)) || json.charAt(end) == '-')) end++;
        if (end == start) return -1L;
        return Long.parseLong(json.substring(start, end));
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
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
