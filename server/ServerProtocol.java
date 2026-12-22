package server;

import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Wire-frame parsing, strict field validation, safe error handling, and sliding-window rate limiting.
 * Replaces raw positional array indexing with named, bounds-checked Frame accessors.
 */
final class ServerProtocol {

    static final int MAX_WS_FRAME_CHARS = 36 * 1024 * 1024;
    static final int MAX_TEXT_FRAME_CHARS = 128 * 1024;
    static final int MAX_AVATAR_B64_CHARS = 4 * 1024 * 1024 + 128;
    static final long MAX_MEDIA_FILE_BYTES = 100L * 1024 * 1024; // Strict 100 MB single-file limit
    static final long MAX_E2EE_OVERHEAD_BYTES = 131_072L;        // Max E2EE envelope header/key overhead
    static final Set<String> ALLOWED_MEDIA_TYPES = Set.of("IMAGE", "AUDIO", "VIDEO", "DOC", "FILE");
    static final Set<String> ALLOWED_RTC_SIGNALS = Set.of("INVITE", "RINGING", "ACCEPT", "REJECT", "OFFER", "ANSWER", "ICE", "END");

    private static final Set<String> SAFE_ATTACHMENT_EXTENSIONS = Set.of(
        ".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp", ".heic", ".tiff",
        ".mp4", ".mov", ".mkv", ".webm", ".avi", ".wmv", ".flv", ".3gp", ".m4v",
        ".mp3", ".wav", ".aac", ".ogg", ".m4a", ".flac", ".wma", ".opus", ".amr",
        ".pdf", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".txt", ".csv", ".rtf", ".odt", ".ods", ".odp", ".md",
        ".zip", ".rar", ".7z", ".json"
    );

    private static final Set<String> BLOCKED_EXTENSIONS = Set.of(
        ".exe", ".bat", ".cmd", ".ps1", ".vbs", ".vbe", ".js", ".jse", ".wsf", ".wsh",
        ".msi", ".msp", ".scr", ".com", ".pif", ".lnk", ".hta", ".jar", ".reg", ".dll", ".cpl",
        ".url", ".scf", ".search-ms", ".library-ms", ".settingcontent-ms", ".chm", ".mht", ".mhtml",
        ".html", ".htm", ".svg", ".msix", ".appx", ".appxbundle", ".msixbundle", ".application",
        ".appref-ms", ".diagcab", ".jnlp", ".iso", ".img", ".vhd", ".vhdx", ".docm", ".xlsm",
        ".pptm", ".dotm", ".xltm", ".xlam", ".py", ".pyw", ".rb", ".pl", ".sh", ".msc", ".sct",
        ".inf", ".ws", ".ocx", ".sys", ".drv"
    );

    private ServerProtocol() {}

    /** Exception used for client-visible protocol/authorization rejections. */
    static final class RequestException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        RequestException(String clientMessage) { super(clientMessage); }
    }

    /** Parsed pipe-delimited WebSocket frame with readable, bounds-checked accessors. */
    static final class Frame {
        private final String[] fields;

        private Frame(String[] fields) {
            this.fields = fields;
        }

        static Frame parse(String rawMessage) {
            return new Frame(rawMessage.split("\\|", 12));
        }

        int size() { return fields.length; }
        String command() { return fields[0]; }
        String requestId() { return sanitizeId(raw(1), 32); }
        String rpcAction() { return raw(2); }

        void requireFields(int minimum) {
            if (fields.length < minimum) throw new RequestException("Invalid request");
        }

        void requireExactFields(int expected) {
            if (fields.length != expected) throw new RequestException("Invalid request");
        }

        String raw(int index) {
            return index < fields.length && fields[index] != null ? fields[index] : "";
        }

        String trimmed(int index) {
            return raw(index).trim();
        }

        String lower(int index) {
            return trimmed(index).toLowerCase();
        }

        String decodedText(int index, int maxBytes) {
            return decodeStrict(raw(index), maxBytes);
        }

        String decodedEmail(int index) {
            return decodeStrict(raw(index), 255).trim().toLowerCase();
        }

        String id(int index, int maxLen) {
            return sanitizeId(raw(index), maxLen);
        }

        String decodedId(int index, int maxLen) {
            return sanitizeId(decodeStrict(raw(index), maxLen), maxLen);
        }

        boolean boolVal(int index) {
            return Boolean.parseBoolean(trimmed(index));
        }

        long longVal(int index, long fallback) {
            return parseLong(trimmed(index), fallback);
        }
    }

    /** Sliding-window per-key rate limiter for auth, OTP, resend, and frame-flood control. */
    static final class RateLimiter {
        private final ConcurrentHashMap<String, Deque<Long>> buckets = new ConcurrentHashMap<>();

        boolean allow(String key, int maxHits, long windowMs) {
            long now = System.currentTimeMillis();
            if (buckets.size() > 10_000) {
                buckets.entrySet().removeIf(entry -> {
                    Deque<Long> q = entry.getValue();
                    synchronized (q) {
                        while (!q.isEmpty() && now - q.peekFirst() > windowMs) q.pollFirst();
                        return q.isEmpty();
                    }
                });
            }
            Deque<Long> queue = buckets.computeIfAbsent(key, k -> new ArrayDeque<>());
            synchronized (queue) {
                while (!queue.isEmpty() && now - queue.peekFirst() > windowMs) queue.pollFirst();
                if (queue.size() >= maxHits) return false;
                queue.addLast(now);
                return true;
            }
        }
    }

    static boolean allowsLargeFrame(Frame frame) {
        String cmd = frame.command();
        if ("MEDIA_CHUNK".equals(cmd)) return true;
        if ("REQ".equals(cmd) && frame.size() >= 3) {
            String action = frame.rpcAction();
            return "REGISTER".equals(action) || "UPDATE_PROFILE".equals(action);
        }
        return false;
    }

    static String safeTempToken(String raw) {
        if (raw == null || raw.isBlank()) return "xfer";
        String s = raw.replaceAll("[^a-zA-Z0-9_-]", "_");
        return s.length() > 48 ? s.substring(0, 48) : s;
    }

    /** Verifies E2EE envelope magic bytes ("WLE2" direct or "WLG2" group) so plaintext media is never accepted/stored. */
    static boolean isE2eeEnvelopeHeader(byte[] head) {
        if (head == null || head.length < 4) return false;
        boolean direct = head[0] == 'W' && head[1] == 'L' && head[2] == 'E' && head[3] == '2';
        boolean group = head[0] == 'W' && head[1] == 'L' && head[2] == 'G' && head[3] == '2';
        return direct || group;
    }

    static String formatByteSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes / 1024) + " KB";
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    static void sendOk(WebSocket socket, String requestId, String payload) {
        if (socket.isOpen()) socket.send("RES|" + requestId + "|OK|" + payload);
    }

    static void sendError(WebSocket socket, String requestId, String message) {
        if (socket.isOpen()) socket.send("RES|" + requestId + "|ERR|" + encode(message));
    }

    static void handleRpcError(WebSocket socket, String requestId, String action, Exception error) {
        if (error instanceof RequestException reqErr) {
            sendError(socket, requestId, reqErr.getMessage());
            return;
        }
        String errRef = UUID.randomUUID().toString().substring(0, 8);
        System.err.println("[waylink-cloud] RPC " + action + " failed [" + errRef + "]: " + error.getClass().getSimpleName());
        sendError(socket, requestId, "Server error (" + errRef + ")");
    }

    static void logSocketError(WebSocket socket, Exception error) {
        String ip = socket != null ? extractIp(socket) : "server";
        String type = error != null ? error.getClass().getSimpleName() : "UnknownError";
        System.err.println("[waylink-cloud] WebSocket error (" + ip + "): " + type);
    }

    private static final ConcurrentHashMap<WebSocket, String> CLIENT_IPS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, String> IP_LOCATIONS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> GEO_NEG_CACHE = new ConcurrentHashMap<>();
    private static final long GEO_NEG_TTL_MS = 10 * 60_000L;
    private static final HttpClient GEO_HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .build();
    private static final Pattern JSON_STR_FIELD = Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*\"([^\"]*)\"");
    private static final Set<String> EXTRA_TRUSTED_PROXIES = parseTrustedProxySet();
    private static final int TRUSTED_PROXY_HOPS = parseTrustedProxyHops();
    private static final boolean TRUST_CF_HEADER = "true".equalsIgnoreCase(System.getenv("WAYLINK_TRUST_CF_HEADER"));

    private static Set<String> parseTrustedProxySet() {
        String raw = System.getenv("WAYLINK_TRUSTED_PROXY_IPS");
        if (raw == null || raw.isBlank()) return Set.of();
        Set<String> set = new HashSet<>();
        for (String s : raw.split(",")) {
            String t = s.trim();
            if (!t.isEmpty()) set.add(t);
        }
        return Set.copyOf(set);
    }

    private static int parseTrustedProxyHops() {
        String raw = System.getenv("WAYLINK_TRUST_PROXY_HOPS");
        if (raw != null && !raw.isBlank()) {
            try { return Math.max(0, Math.min(5, Integer.parseInt(raw.trim()))); } catch (NumberFormatException ignored) {}
        }
        return 1;
    }

    private static boolean isTrustedProxyPeer(String peerIp) {
        if (peerIp == null || peerIp.isBlank() || TRUSTED_PROXY_HOPS <= 0) return false;
        return isPrivateOrLoopbackIp(peerIp) || EXTRA_TRUSTED_PROXIES.contains(peerIp);
    }

    static void recordClientIp(WebSocket socket, ClientHandshake handshake) {
        if (socket == null) return;
        String peerIp = "";
        try {
            if (socket.getRemoteSocketAddress() != null && socket.getRemoteSocketAddress().getAddress() != null) {
                peerIp = socket.getRemoteSocketAddress().getAddress().getHostAddress();
            }
        } catch (Exception ignored) {}

        String resolved = peerIp;
        if (isTrustedProxyPeer(peerIp)) {
            String forwarded = extractTrustedForwardedIp(handshake);
            if (forwarded != null && !forwarded.isBlank()) {
                resolved = forwarded;
            }
        }
        if (resolved != null && !resolved.isBlank()) {
            CLIENT_IPS.put(socket, resolved);
        }
    }

    static void clearClientIp(WebSocket socket) {
        if (socket != null) CLIENT_IPS.remove(socket);
    }

    /**
     * Extracts real client IP safely from proxy-appended headers:
     * - Ignores client-spoofable CF-Connecting-IP unless WAYLINK_TRUST_CF_HEADER=true.
     * - Parses X-Forwarded-For from the RIGHT (skipping trusted proxy hops) instead of leftmost spoofable entries.
     */
    private static String extractTrustedForwardedIp(ClientHandshake handshake) {
        if (handshake == null) return null;
        if (TRUST_CF_HEADER) {
            String cf = cleanIpToken(handshake.getFieldValue("CF-Connecting-IP"));
            if (isValidIpLiteral(cf)) return cf;
        }
        String xff = handshake.getFieldValue("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            String[] rawParts = xff.split(",");
            List<String> valid = new ArrayList<>();
            for (String p : rawParts) {
                String c = cleanIpToken(p);
                if (isValidIpLiteral(c)) valid.add(c);
            }
            if (!valid.isEmpty()) {
                // Walk from the right skipping trailing private proxy hops up to TRUSTED_PROXY_HOPS
                int idx = Math.max(0, valid.size() - TRUSTED_PROXY_HOPS);
                String chosen = valid.get(idx);
                if (isPrivateOrLoopbackIp(chosen)) {
                    for (int i = valid.size() - 1; i >= 0; i--) {
                        if (!isPrivateOrLoopbackIp(valid.get(i))) {
                            return valid.get(i);
                        }
                    }
                }
                return chosen;
            }
        }
        String realIp = cleanIpToken(handshake.getFieldValue("X-Real-IP"));
        return isValidIpLiteral(realIp) ? realIp : null;
    }

    private static String cleanIpToken(String raw) {
        if (raw == null) return "";
        String cleaned = raw.trim();
        if (cleaned.startsWith("[") && cleaned.contains("]")) {
            cleaned = cleaned.substring(1, cleaned.indexOf(']'));
        } else if (cleaned.chars().filter(c -> c == ':').count() == 1 && cleaned.contains(".")) {
            cleaned = cleaned.substring(0, cleaned.indexOf(':'));
        }
        return cleaned;
    }

    static boolean isValidIpLiteral(String ip) {
        return ip != null && !ip.isBlank() && ip.length() <= 45 && ip.matches("^[0-9a-fA-F:.]+$");
    }

    static boolean isPrivateOrLoopbackIp(String ip) {
        if (ip == null || ip.isBlank()) return true;
        String lower = ip.toLowerCase(Locale.ROOT);
        if (lower.equals("0.0.0.0") || lower.equals("::1") || lower.equals("0:0:0:0:0:0:0:1")) return true;
        if (lower.startsWith("127.") || lower.startsWith("10.") || lower.startsWith("192.168.") || lower.startsWith("169.254.")) return true;
        if (lower.startsWith("fc") || lower.startsWith("fd") || lower.startsWith("fe80:")) return true;
        if (lower.startsWith("172.")) {
            String[] oct = lower.split("\\.");
            if (oct.length >= 2) {
                try {
                    int second = Integer.parseInt(oct[1]);
                    if (second >= 16 && second <= 31) return true;
                } catch (NumberFormatException ignored) {}
            }
        }
        return false;
    }

    static String resolveLocation(String ip) {
        if (!isValidIpLiteral(ip)) return "";
        if (isPrivateOrLoopbackIp(ip)) return "Local Network";
        String cached = IP_LOCATIONS.get(ip);
        if (cached != null) return cached;
        Long negUntil = GEO_NEG_CACHE.get(ip);
        if (negUntil != null && negUntil > System.currentTimeMillis()) return "";
        if (IP_LOCATIONS.size() > 5_000) IP_LOCATIONS.clear();
        if (GEO_NEG_CACHE.size() > 5_000) GEO_NEG_CACHE.clear();
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create("https://ipwho.is/" + ip))
                .timeout(Duration.ofSeconds(3))
                .header("Accept", "application/json")
                .GET()
                .build();
            HttpResponse<String> resp = GEO_HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() == 200 && resp.body() != null) {
                String body = resp.body();
                if (body.matches("(?s).*\"success\"\\s*:\\s*true.*")) {
                    String city = "";
                    String region = "";
                    String country = "";
                    Matcher m = JSON_STR_FIELD.matcher(body);
                    while (m.find()) {
                        String key = m.group(1);
                        String val = m.group(2).trim();
                        if ("city".equals(key)) city = val;
                        else if ("region".equals(key)) region = val;
                        else if ("country".equals(key)) country = val;
                    }
                    String loc = formatLocation(city, region, country);
                    if (!loc.isEmpty()) {
                        IP_LOCATIONS.put(ip, loc);
                        return loc;
                    }
                }
            }
        } catch (Exception ignored) {}
        GEO_NEG_CACHE.put(ip, System.currentTimeMillis() + GEO_NEG_TTL_MS);
        return "";
    }

    private static String formatLocation(String city, String region, String country) {
        List<String> parts = new ArrayList<>();
        if (city != null && !city.isBlank()) parts.add(city);
        if (region != null && !region.isBlank() && !region.equalsIgnoreCase(city)) parts.add(region);
        if (country != null && !country.isBlank()) parts.add(country);
        return String.join(", ", parts);
    }

    static String extractIp(WebSocket socket) {
        if (socket != null) {
            String recorded = CLIENT_IPS.get(socket);
            if (recorded != null && !recorded.isBlank()) return recorded;
        }
        try {
            if (socket != null && socket.getRemoteSocketAddress() != null && socket.getRemoteSocketAddress().getAddress() != null) {
                return socket.getRemoteSocketAddress().getAddress().getHostAddress();
            }
        } catch (Exception ignored) {}
        return "0.0.0.0";
    }

    static String encode(String value) {
        return Base64.getEncoder().encodeToString((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
    }

    static String decodeStrict(String base64, int maxDecodedBytes) {
        if (base64 == null || base64.isEmpty()) return "";
        if (base64.length() > (maxDecodedBytes * 4L / 3L) + 16) {
            throw new RequestException("Field exceeds size limit");
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(base64);
            if (bytes.length > maxDecodedBytes) {
                throw new RequestException("Field exceeds size limit");
            }
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new RequestException("Malformed request");
        }
    }

    static String sanitizeId(String raw, int maxLen) {
        if (raw == null) throw new RequestException("Invalid identifier");
        String cleaned = raw.trim();
        if (cleaned.isEmpty() || cleaned.length() > maxLen || !cleaned.matches("^[a-zA-Z0-9._:-]+$")) {
            throw new RequestException("Invalid identifier");
        }
        return cleaned;
    }

    static String sanitizeMediaFilename(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String cleaned = raw.replace('\\', '/');
        int slash = cleaned.lastIndexOf('/');
        if (slash >= 0) cleaned = cleaned.substring(slash + 1);
        cleaned = cleaned.replaceAll("[\\p{Cntrl}]", "_").trim();
        while (cleaned.startsWith(".")) cleaned = cleaned.substring(1);
        if (cleaned.isEmpty() || cleaned.length() > 255) return null;
        String lower = cleaned.toLowerCase();
        while (lower.endsWith(".") || lower.endsWith(" ")) {
            lower = lower.substring(0, lower.length() - 1);
        }
        for (String ext : BLOCKED_EXTENSIONS) {
            if (lower.endsWith(ext)) return null;
        }
        int dot = lower.lastIndexOf('.');
        if (dot <= 0) return null;
        String ext = lower.substring(dot);
        if (!SAFE_ATTACHMENT_EXTENSIONS.contains(ext)) return null;
        return cleaned;
    }

    /** Validates that an uploaded Base64 avatar is an actual PNG, JPEG, GIF, or WebP image by magic bytes. */
    static boolean isValidAvatarBase64(String b64) {
        if (b64 == null || b64.isBlank()) return true; // Optional avatar
        if (b64.length() > MAX_AVATAR_B64_CHARS) return false;
        try {
            byte[] data = Base64.getDecoder().decode(b64);
            if (data.length < 12 || data.length > 3 * 1024 * 1024) return false;
            // PNG: 89 50 4E 47 0D 0A 1A 0A
            if (data[0] == (byte) 0x89 && data[1] == 0x50 && data[2] == 0x4E && data[3] == 0x47) return true;
            // JPEG: FF D8 FF
            if (data[0] == (byte) 0xFF && data[1] == (byte) 0xD8 && data[2] == (byte) 0xFF) return true;
            // GIF87a / GIF89a
            if (data[0] == 'G' && data[1] == 'I' && data[2] == 'F' && data[3] == '8') return true;
            // WebP: RIFF....WEBP
            if (data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') return true;
            return false;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    static long parseLong(String value, long fallback) {
        try { return Long.parseLong(value); } catch (Exception e) { return fallback; }
    }

    static String serializeUser(ResultSet rs, boolean includePrivateFields) throws SQLException {
        boolean hidePhone = rs.getBoolean("hide_phone");
        String phone = (!includePrivateFields && hidePhone) ? "Hidden" : rs.getString("phone");
        String avatar = rs.getString("avatar_b64");
        return String.join(",",
            encode(rs.getString("email")),
            encode(rs.getString("first_name")),
            encode(rs.getString("last_name")),
            encode(phone),
            encode(rs.getString("username")),
            encode(rs.getString("country")),
            encode(rs.getString("bio")),
            encode(rs.getString("avatar_color")),
            String.valueOf(rs.getBoolean("verified")),
            String.valueOf(rs.getBoolean("two_factor_enabled")),
            String.valueOf(hidePhone),
            avatar == null ? "" : avatar
        );
    }
}
