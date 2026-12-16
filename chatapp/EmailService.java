package chatapp;

import jakarta.mail.*;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import java.util.Properties;

public class EmailService {

    public static boolean isConfigured() {
        String user = getSmtpUser();
        String pass = getSmtpPass();
        return user != null && !user.isBlank() && pass != null && !pass.isBlank();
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
        String smtpUser = getSmtpUser();
        String smtpPass = getSmtpPass();
        if (smtpUser == null || smtpUser.isBlank() || smtpPass == null || smtpPass.isBlank()) {
            throw new IllegalStateException(
                "Email server not configured. Set WAYLINK_SMTP_USER and WAYLINK_SMTP_PASS (Gmail App Password) to send verification emails."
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

        Session session = Session.getInstance(props, new Authenticator() {
            @Override
            protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication(smtpUser, smtpPass);
            }
        });

        Message message = new MimeMessage(session);
        message.setFrom(new InternetAddress(smtpUser, "Waylink Security"));
        message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(recipientEmail));
        message.setSubject("Waylink Verification Code: " + code);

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
            """.formatted(escapeHtml(username), code);

        message.setContent(html, "text/html; charset=utf-8");
        Transport.send(message);
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
