package chatapp;

import jakarta.mail.*;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Properties;
import java.util.Set;

public class EmailService {

    private static final int MAX_WEBHOOK_RESPONSE_BYTES = 8192;
    private static final Set<String> DEFAULT_WEBHOOK_HOSTS = Set.of(
        "script.google.com",
        "script.googleusercontent.com",
        "api.resend.com",
        "api.sendgrid.com"
    );

    public static boolean isConfigured() {
        String webhook = getWebhookUrl();
        if (webhook != null && !webhook.isBlank()) return true;
        String user = getSmtpUser();
        String pass = getSmtpPass();
        return user != null && !user.isBlank() && pass != null && !pass.isBlank();
    }

    private static String getWebhookUrl() {
        String v = System.getProperty("waylink.email.webhook");
        return (v != null && !v.isBlank()) ? v : System.getenv("WAYLINK_EMAIL_WEBHOOK");
    }

    private static String getSmtpUser() {
        String v = System.getProperty("waylink.smtp.user");
        return (v != null && !v.isBlank()) ? v : System.getenv("WAYLINK_SMTP_USER");
    }

    private static String getSmtpPass() {
        String v = System.getProperty("waylink.smtp.pass");
        return (v != null && !v.isBlank()) ? v : System.getenv("WAYLINK_SMTP_PASS");
    }

    public static String validateSingleRecipient(String recipientEmail) throws Exception {
        if (recipientEmail == null) {
            throw new IllegalArgumentException("Recipient email is required.");
        }
        if (recipientEmail.indexOf('\r') >= 0 || recipientEmail.indexOf('\n') >= 0) {
            throw new IllegalArgumentException("Invalid recipient email.");
        }
        String trimmed = recipientEmail.trim();
        if (trimmed.isEmpty() || trimmed.length() > 254) {
            throw new IllegalArgumentException("Invalid recipient email.");
        }
        InternetAddress addr = new InternetAddress(trimmed, true);
        addr.validate();
        return addr.getAddress();
    }

    public static void sendVerificationEmail(String recipientEmail, String username, String code) throws Exception {
        sendCodeEmail(
            recipientEmail,
            username,
            code,
            "Verify your Waylink account",
            "Use the verification code below to verify your Waylink account. This code expires in 10 minutes.",
            "If you did not create a Waylink account, you can safely ignore this email."
        );
    }

    public static void sendPasswordResetEmail(String recipientEmail, String username, String code) throws Exception {
        sendCodeEmail(
            recipientEmail,
            username,
            code,
            "Reset your Waylink password",
            "Use the verification code below to reset your Waylink password. This code expires in 10 minutes.",
            "If you did not request a password reset, you can safely ignore this email."
        );
    }

    private static void sendCodeEmail(String recipientEmail, String username, String code,
                                      String subject, String introText, String footerText) throws Exception {
        String validRecipient = validateSingleRecipient(recipientEmail);
        String html = """
            <div style="font-family:Segoe UI,Arial,sans-serif;background:#121318;color:#F5F5F7;padding:28px;border-radius:12px;max-width:480px;">
              <h2 style="margin:0 0 8px 0;">way<span style="color:#27E85A;">link</span></h2>
              <p style="color:#9CA3AF;margin:0 0 18px 0;">Connect. Chat. Share</p>
              <p>Hi <strong>%s</strong>,</p>
              <p>%s</p>
              <div style="background:#181920;border:1px solid #6415D5;border-radius:10px;padding:16px;text-align:center;font-size:28px;font-weight:bold;letter-spacing:6px;color:#27E85A;margin:18px 0;">
                %s
              </div>
              <p style="font-size:12px;color:#8E92A4;">%s</p>
            </div>
            """.formatted(escapeHtml(username), escapeHtml(introText), escapeHtml(code), escapeHtml(footerText));

        // 1. Prefer HTTPS Webhook (works on Render/Koyeb/Fly.io where SMTP ports are blocked)
        String webhook = getWebhookUrl();
        if (webhook != null && !webhook.isBlank()) {
            sendViaWebhook(webhook.trim(), validRecipient, subject, html);
            return;
        }

        // 2. Fallback to Gmail SMTP (with strict certificate/hostname verification & 10s timeouts)
        String smtpUser = getSmtpUser();
        String smtpPass = getSmtpPass();
        if (smtpUser == null || smtpUser.isBlank() || smtpPass == null || smtpPass.isBlank()) {
            throw new IllegalStateException(
                "Email service not configured. Set WAYLINK_EMAIL_WEBHOOK (recommended for cloud) or WAYLINK_SMTP_USER/PASS."
            );
        }

        Properties props = new Properties();
        props.put("mail.smtp.auth", "true");
        props.put("mail.smtp.starttls.enable", "true");
        props.put("mail.smtp.starttls.required", "true");
        props.put("mail.smtp.host", "smtp.gmail.com");
        props.put("mail.smtp.port", "587");
        props.put("mail.smtp.ssl.protocols", "TLSv1.2 TLSv1.3");
        props.put("mail.smtp.ssl.checkserveridentity", "true");
        props.put("mail.smtp.connectiontimeout", "10000");
        props.put("mail.smtp.timeout", "10000");
        props.put("mail.smtp.writetimeout", "10000");

        Session session = Session.getInstance(props, new Authenticator() {
            @Override
            protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication(smtpUser, smtpPass);
            }
        });

        Message message = new MimeMessage(session);
        message.setFrom(new InternetAddress(smtpUser, "Waylink Security"));
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(validRecipient, true));
        message.setSubject(subject);
        message.setContent(html, "text/html; charset=utf-8");
        Transport.send(message);
    }

    static URI validateWebhookUri(String webhookUrl) throws Exception {
        URI uri = URI.create(webhookUrl);
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new SecurityException("Email webhook URL must use HTTPS.");
        }
        if (uri.getUserInfo() != null || uri.getFragment() != null) {
            throw new SecurityException("Email webhook URL must not contain user-info or fragments.");
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            throw new SecurityException("Email webhook URL must use standard HTTPS port.");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new SecurityException("Email webhook URL missing host.");
        }
        String lowerHost = host.toLowerCase();
        if ("localhost".equals(lowerHost) || lowerHost.endsWith(".local") || lowerHost.endsWith(".internal")) {
            throw new SecurityException("Local/internal webhook hosts are rejected.");
        }
        if (lowerHost.matches("^\\d+\\.\\d+\\.\\d+\\.\\d+$") || lowerHost.contains(":")) {
            throw new SecurityException("IP literal webhook hosts are rejected.");
        }
        Set<String> allowedHosts = new HashSet<>(DEFAULT_WEBHOOK_HOSTS);
        String customAllow = System.getenv("WAYLINK_EMAIL_WEBHOOK_ALLOWLIST");
        if (customAllow != null && !customAllow.isBlank()) {
            Arrays.stream(customAllow.split(","))
                .map(String::trim)
                .map(String::toLowerCase)
                .filter(s -> !s.isEmpty())
                .forEach(allowedHosts::add);
        }
        if (!allowedHosts.contains(lowerHost)) {
            throw new SecurityException("Email webhook host is not in the approved allowlist: " + lowerHost);
        }
        InetAddress resolved = InetAddress.getByName(lowerHost);
        if (resolved.isAnyLocalAddress() || resolved.isLoopbackAddress()
            || resolved.isLinkLocalAddress() || resolved.isSiteLocalAddress()) {
            throw new SecurityException("Webhook host resolved to non-public address.");
        }
        return uri;
    }

    private static void sendViaWebhook(String webhookUrl, String to, String subject, String html) throws Exception {
        URI uri = validateWebhookUri(webhookUrl);
        String json = "{"
            + "\"to\":\"" + escapeJson(to) + "\","
            + "\"subject\":\"" + escapeJson(subject) + "\","
            + "\"html\":\"" + escapeJson(html) + "\""
            + "}";

        HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

        String bearer = System.getenv("WAYLINK_EMAIL_WEBHOOK_TOKEN");
        String hmacSecret = System.getenv("WAYLINK_EMAIL_WEBHOOK_SECRET");
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000L);

        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
            .uri(uri)
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json));

        if (bearer != null && !bearer.isBlank()) {
            reqBuilder.header("Authorization", "Bearer " + bearer.trim());
        }
        if (hmacSecret != null && !hmacSecret.isBlank()) {
            String sig = hmacHex(hmacSecret.trim(), timestamp + "." + json);
            reqBuilder.header("X-Waylink-Timestamp", timestamp);
            reqBuilder.header("X-Waylink-Signature", sig);
        }

        HttpRequest req = reqBuilder.build();
        Exception lastErr = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                HttpResponse<InputStream> resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
                drainBounded(resp.body());
                int code = resp.statusCode();
                if (code >= 200 && code < 300) {
                    return;
                }
                // Google Apps Script Web Apps execute doPost() and reply 302 to script.googleusercontent.com/macros/echo
                if (code == 302 && "script.google.com".equalsIgnoreCase(uri.getHost())) {
                    String location = resp.headers().firstValue("location").orElse("");
                    if (!location.isBlank()) {
                        URI echoUri = validateWebhookUri(location);
                        if ("script.googleusercontent.com".equalsIgnoreCase(echoUri.getHost())) {
                            HttpRequest echoReq = HttpRequest.newBuilder()
                                .uri(echoUri)
                                .timeout(Duration.ofSeconds(15))
                                .GET()
                                .build();
                            HttpResponse<InputStream> echoResp = http.send(echoReq, HttpResponse.BodyHandlers.ofInputStream());
                            drainBounded(echoResp.body());
                            int echoCode = echoResp.statusCode();
                            if (echoCode >= 200 && echoCode < 300) {
                                return;
                            }
                            throw new IllegalStateException("Email webhook echo failed (HTTP " + echoCode + ")");
                        }
                    }
                }
                lastErr = new IllegalStateException("Email webhook failed (HTTP " + code + ")");
                if (code < 500) {
                    throw lastErr;
                }
            } catch (Exception ex) {
                lastErr = ex;
                if (ex instanceof SecurityException || ex instanceof IllegalStateException) {
                    throw ex;
                }
            }
            if (attempt == 0) {
                Thread.sleep(500);
            }
        }
        throw lastErr != null ? lastErr : new IllegalStateException("Email webhook delivery failed");
    }

    private static void drainBounded(InputStream body) throws Exception {
        if (body == null) return;
        try (InputStream in = body) {
            byte[] buf = new byte[1024];
            int total = 0;
            while (total < MAX_WEBHOOK_RESPONSE_BYTES) {
                int r = in.read(buf, 0, Math.min(buf.length, MAX_WEBHOOK_RESPONSE_BYTES - total));
                if (r <= 0) break;
                total += r;
            }
        }
    }

    private static String hmacHex(String secret, String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
