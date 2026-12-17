package chatapp;

import jakarta.mail.*;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Properties;

public class EmailService {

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

    public static void sendVerificationEmail(String recipientEmail, String username, String code) throws Exception {
        String subject = "Waylink Verification Code: " + code;
        String html = """
            <div style="font-family:Segoe UI,Arial,sans-serif;background:#121318;color:#F5F5F7;padding:28px;border-radius:12px;max-width:480px;">
              <h2 style="margin:0 0 8px 0;">way<span style="color:#27E85A;">link</span></h2>
              <p style="color:#9CA3AF;margin:0 0 18px 0;">Connect. Chat. Share</p>
              <p>Hi <strong>%s</strong>,</p>
              <p>Use the verification code below to verify your Waylink account. This code expires in 10 minutes.</p>
              <div style="background:#181920;border:1px solid #6415D5;border-radius:10px;padding:16px;text-align:center;font-size:28px;font-weight:bold;letter-spacing:6px;color:#27E85A;margin:18px 0;">
                %s
              </div>
              <p style="font-size:12px;color:#8E92A4;">If you did not create a Waylink account, you can safely ignore this email.</p>
            </div>
            """.formatted(escapeHtml(username), escapeHtml(code));

        // 1. Prefer HTTPS Webhook (works on Render/Koyeb/Fly.io where SMTP ports are blocked)
        String webhook = getWebhookUrl();
        if (webhook != null && !webhook.isBlank()) {
            sendViaWebhook(webhook.trim(), recipientEmail, subject, html);
            return;
        }

        // 2. Fallback to Gmail SMTP (with 10s timeouts so it never hangs)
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
        props.put("mail.smtp.ssl.trust", "smtp.gmail.com");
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
        message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(recipientEmail));
        message.setSubject(subject);
        message.setContent(html, "text/html; charset=utf-8");
        Transport.send(message);
    }

    private static void sendViaWebhook(String webhookUrl, String to, String subject, String html) throws Exception {
        URI uri = URI.create(webhookUrl);
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new SecurityException("Email webhook URL must use HTTPS.");
        }
        String json = "{"
            + "\"to\":\"" + escapeJson(to) + "\","
            + "\"subject\":\"" + escapeJson(subject) + "\","
            + "\"html\":\"" + escapeJson(html) + "\""
            + "}";

        HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(15))
            .build();

        HttpRequest req = HttpRequest.newBuilder()
            .uri(uri)
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json))
            .build();

        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 400) {
            throw new IllegalStateException(
                "Email webhook failed (HTTP " + resp.statusCode() + ")"
            );
        }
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
