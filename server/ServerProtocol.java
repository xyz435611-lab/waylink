package server;

import org.java_websocket.WebSocket;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Wire-frame parsing, strict field validation, safe error handling, and sliding-window rate limiting.
 * Replaces raw positional array indexing with named, bounds-checked Frame accessors.
 */
final class ServerProtocol {

    static final int MAX_WS_FRAME_CHARS = 36 * 1024 * 1024;
    static final int MAX_TEXT_FRAME_CHARS = 128 * 1024;
    static final int MAX_AVATAR_B64_CHARS = 4 * 1024 * 1024 + 128;
    static final Set<String> ALLOWED_MEDIA_TYPES = Set.of("IMAGE", "AUDIO", "VIDEO", "FILE");
    static final Set<String> ALLOWED_RTC_SIGNALS = Set.of("INVITE", "RINGING", "ACCEPT", "REJECT", "OFFER", "ANSWER", "ICE", "END");

    private static final Set<String> BLOCKED_EXTENSIONS = Set.of(
        ".exe", ".bat", ".cmd", ".ps1", ".vbs", ".vbe", ".js", ".jse", ".wsf", ".wsh",
        ".msi", ".msp", ".scr", ".com", ".pif", ".lnk", ".hta", ".jar", ".reg", ".dll", ".cpl"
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
        if ("MEDIA".equals(frame.command())) return true;
        if ("REQ".equals(frame.command()) && frame.size() >= 3) {
            String action = frame.rpcAction();
            return "REGISTER".equals(action) || "UPDATE_PROFILE".equals(action);
        }
        return false;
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

    static String extractIp(WebSocket socket) {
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
        for (String ext : BLOCKED_EXTENSIONS) {
            if (lower.endsWith(ext)) return null;
        }
        return cleaned;
    }

    static String formatByteSize(int bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes / 1024) + " KB";
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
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
