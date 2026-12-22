package server;

import chatapp.EmailService;
import chatapp.JwtUtil;
import chatapp.SecurityUtil;
import org.java_websocket.WebSocket;
import server.RealtimeChatHandler.Principal;
import server.ServerProtocol.Frame;
import server.ServerProtocol.RateLimiter;
import server.ServerProtocol.RequestException;

import java.security.KeyFactory;
import java.security.spec.X509EncodedKeySpec;
import java.sql.*;
import java.time.Instant;
import java.util.*;

import static server.ServerProtocol.*;

/**
 * Handles all REQ|<requestId>|<action>|... RPC endpoints in small, readable methods.
 * Enforces server-derived principal ownership, rate limits, and atomic token/OTP updates.
 */
final class RpcHandler {

    private static final int MAX_OTP_ATTEMPTS = 5;

    private final ServerDatabase db;
    private final RealtimeChatHandler chat;
    private final RateLimiter authLimiter = new RateLimiter();
    private final RateLimiter otpLimiter = new RateLimiter();
    private final RateLimiter resendLimiter = new RateLimiter();
    private final RateLimiter findLimiter = new RateLimiter();
    private final RateLimiter groupLimiter = new RateLimiter();
    private final RateLimiter callLogLimiter = new RateLimiter();

    RpcHandler(ServerDatabase db, RealtimeChatHandler chat) {
        this.db = db;
        this.chat = chat;
    }

    void dispatch(WebSocket socket, Frame frame) {
        String requestId = frame.requestId();
        String action = frame.rpcAction();
        try {
            switch (action) {
                case "LOGIN"                 -> handleLogin(socket, requestId, frame);
                case "REGISTER"              -> handleRegister(socket, requestId, frame);
                case "VERIFY"                -> handleVerify(socket, requestId, frame);
                case "RESUME"                -> handleResume(socket, requestId, frame);
                case "REFRESH_JWT"           -> handleRefreshJwt(socket, requestId, frame);
                case "RESEND"                -> handleResend(socket, requestId, frame);
                case "FORGOT_PASSWORD"       -> handleForgotPassword(socket, requestId, frame);
                case "VERIFY_RESET_CODE"     -> handleVerifyResetCode(socket, requestId, frame);
                case "RESET_PASSWORD"        -> handleResetPassword(socket, requestId, frame);
                case "LOGOUT"                -> handleLogout(socket, requestId, frame);
                case "LIST_SESSIONS"         -> handleListSessions(socket, requestId);
                case "REVOKE_SESSION"        -> handleRevokeSession(socket, requestId, frame);
                case "REVOKE_OTHER_SESSIONS" -> handleRevokeOtherSessions(socket, requestId);
                case "SET_SESSION_TTL"       -> handleSetSessionTtl(socket, requestId, frame);
                case "FIND_USER"             -> handleFindUser(socket, requestId, frame);
                case "ADD_CONTACT"           -> handleContactChange(socket, requestId, frame, true);
                case "REMOVE_CONTACT"        -> handleContactChange(socket, requestId, frame, false);
                case "LOAD_CONTACTS"         -> handleLoadContacts(socket, requestId);
                case "LOAD_MESSAGES"         -> handleLoadMessages(socket, requestId, frame);
                case "UPDATE_PROFILE"        -> handleUpdateProfile(socket, requestId, frame);
                case "UPDATE_PRIVACY"        -> handleUpdatePrivacy(socket, requestId, frame);
                case "BLOCK_USER"            -> handleBlockChange(socket, requestId, frame, true);
                case "UNBLOCK_USER"          -> handleBlockChange(socket, requestId, frame, false);
                case "LOAD_BLOCKED"          -> handleLoadBlocked(socket, requestId);
                case "CREATE_GROUP"          -> handleCreateGroup(socket, requestId, frame);
                case "ADD_GROUP_MEMBER"      -> handleAddGroupMember(socket, requestId, frame);
                case "LEAVE_GROUP"           -> handleLeaveGroup(socket, requestId, frame);
                case "LOAD_GROUPS"           -> handleLoadGroups(socket, requestId);
                case "LOG_CALL"              -> handleLogCall(socket, requestId, frame);
                case "LOAD_CALLS"            -> handleLoadCalls(socket, requestId, frame);
                case "CLEAR_CALLS"           -> handleClearCalls(socket, requestId);
                case "GET_SECRET_TIMER"      -> handleGetSecretTimer(socket, requestId);
                case "SET_SECRET_TIMER"      -> handleSetSecretTimer(socket, requestId, frame);
                case "LOAD_SECRET_MESSAGES"  -> handleLoadSecretMessages(socket, requestId, frame);
                case "DELETE_CHAT_HISTORY"   -> handleDeleteChatHistory(socket, requestId, frame);
                case "DELETE_MESSAGE"        -> handleDeleteMessage(socket, requestId, frame);
                case "EDIT_MESSAGE"          -> handleEditMessage(socket, requestId, frame);
                case "REGISTER_E2EE_KEY"     -> handleRegisterE2eeKey(socket, requestId, frame);
                case "GET_E2EE_KEY"          -> handleGetE2eeKey(socket, requestId, frame);
                case "GET_SECRET_CHAT_STATE" -> handleGetSecretChatState(socket, requestId, frame);
                default                      -> sendError(socket, requestId, "Unsupported action");
            }
        } catch (Exception error) {
            handleRpcError(socket, requestId, action, error);
        }
    }

    // ==================== AUTHENTICATION & SESSIONS ====================

    private void handleLogin(WebSocket socket, String requestId, Frame frame) throws Exception {
        frame.requireFields(5);
        String email = frame.decodedEmail(3);
        String password = frame.decodedText(4, SecurityUtil.MAX_PASSWORD_LENGTH);
        String deviceId = frame.size() > 5 ? frame.decodedText(5, 255).trim() : "";
        String deviceName = frame.size() > 6 ? frame.decodedText(6, 255).trim() : "Desktop";
        if (deviceId.isEmpty()) deviceId = "DEVICE-" + UUID.randomUUID();

        String clientIp = extractIp(socket);
        if (!authLimiter.allow("login-ip:" + clientIp, 60, 300_000L)
            || !authLimiter.allow("login-acct:" + email, 10, 300_000L)) {
            throw new RequestException("Too many login attempts. Please wait a few minutes.");
        }

        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement("SELECT * FROM users WHERE email = ?")) {
            ps.setString(1, email);
            ResultSet rs = ps.executeQuery();
            if (!rs.next() || !SecurityUtil.verifyPassword(password, rs.getString("password_hash"))) {
                throw new RequestException("Username or Password invalid");
            }

            long userId = rs.getLong("id");
            if (SecurityUtil.needsRehash(rs.getString("password_hash"))) {
                try (PreparedStatement rehash = conn.prepareStatement("UPDATE users SET password_hash = ? WHERE id = ?")) {
                    rehash.setString(1, SecurityUtil.hashPassword(password));
                    rehash.setLong(2, userId);
                    rehash.executeUpdate();
                }
            }

            int ttlDays = Math.max(1, rs.getInt("session_ttl_days") > 0 ? rs.getInt("session_ttl_days") : 30);
            boolean verified = rs.getBoolean("verified");
            boolean twoFactor = rs.getBoolean("two_factor_enabled");
            String userPayload = serializeUser(rs, true);

            boolean needsCode = !verified || twoFactor;
            if (needsCode && verified && twoFactor && frame.size() > 7 && !frame.raw(7).isBlank()) {
                JwtUtil.Claims trusted = chat.verifyActiveSessionJwt(frame.decodedText(7, JwtUtil.MAX_JWT_LENGTH).trim(), false);
                if (trusted != null && parseLong(trusted.sub(), -1L) == userId && deviceId.equals(trusted.deviceId())) {
                    needsCode = false;
                }
            }

            if (needsCode) {
                // SA-02: Bind login 2FA/verification OTP strictly to this password-verified challenge
                String loginChallenge = SecurityUtil.generateToken();
                try (PreparedStatement ch = conn.prepareStatement("""
                    UPDATE users
                    SET login_challenge_hash = ?,
                        login_challenge_expires_at = ?,
                        verification_purpose = ?
                    WHERE id = ?
                """)) {
                    ch.setString(1, SecurityUtil.hashToken(loginChallenge));
                    ch.setTimestamp(2, Timestamp.from(Instant.now().plusSeconds(900)));
                    ch.setString(3, verified ? "LOGIN_2FA" : "SIGNUP");
                    ch.setLong(4, userId);
                    ch.executeUpdate();
                }
                // VerifyEmailView triggers RESEND when the user clicks "Verify" so no duplicate email is sent here.
                sendOk(socket, requestId, "true|" + userPayload + "|" + encode(loginChallenge));
            } else {
                String issuedTokens = chat.issueOrUpdateSession(socket, conn, userId, email, ttlDays, deviceId, deviceName);
                sendOk(socket, requestId, "false|" + userPayload + "|" + issuedTokens);
            }
        }
    }

    private void handleRegister(WebSocket socket, String requestId, Frame frame) throws Exception {
        frame.requireFields(9);
        if (!authLimiter.allow("reg-ip:" + extractIp(socket), 30, 600_000L)) {
            throw new RequestException("Too many registration attempts. Please try again later.");
        }

        String email = frame.decodedEmail(3);
        String password = frame.decodedText(4, SecurityUtil.MAX_PASSWORD_LENGTH);
        String username = frame.decodedText(5, 100).trim().toLowerCase();
        if (!username.startsWith("@")) username = "@" + username;
        String phone = frame.decodedText(6, 50).trim();
        String country = frame.decodedText(7, 100).trim();
        String bio = frame.decodedText(8, 500).trim();
        String avatarB64 = frame.size() > 9 ? frame.raw(9) : "";

        if (!isValidAvatarBase64(avatarB64)) throw new RequestException("Invalid avatar image format or size.");
        if (!email.contains("@") || email.length() < 5) {
            throw new RequestException("Please enter a valid email address.");
        }
        String strengthErr = SecurityUtil.validatePasswordStrength(password);
        if (strengthErr != null) {
            throw new RequestException(strengthErr);
        }

        String firstName = username.replace("@", "");
        if (!firstName.isEmpty()) firstName = Character.toUpperCase(firstName.charAt(0)) + firstName.substring(1);

        String signupChallenge = SecurityUtil.generateToken();
        try (Connection conn = db.borrow()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement check = conn.prepareStatement("""
                    SELECT 1 FROM users
                    WHERE (email = ? OR username = ?)
                      AND (verified = TRUE OR (created_at > CURRENT_TIMESTAMP - INTERVAL '10 minutes'
                           AND (verification_expires_at IS NULL OR verification_expires_at > CURRENT_TIMESTAMP)))
                """)) {
                    check.setString(1, email);
                    check.setString(2, username);
                    if (check.executeQuery().next()) {
                        conn.rollback();
                        throw new RequestException("An account with this email or username already exists.");
                    }
                }
                try (PreparedStatement clean = conn.prepareStatement(
                    "DELETE FROM users WHERE (email = ? OR username = ?) AND verified = FALSE")) {
                    clean.setString(1, email);
                    clean.setString(2, username);
                    clean.executeUpdate();
                }
                try (PreparedStatement ins = conn.prepareStatement("""
                    INSERT INTO users (email, password_hash, first_name, last_name, phone, username, country, bio, avatar_b64, avatar_color, verified, two_factor_enabled, hide_phone, verification_attempts, verification_purpose, login_challenge_hash, login_challenge_expires_at)
                    VALUES (?, ?, ?, '', ?, ?, ?, ?, ?, '#6415D5', FALSE, TRUE, FALSE, 0, 'SIGNUP', ?, ?)
                """)) {
                    ins.setString(1, email);
                    ins.setString(2, SecurityUtil.hashPassword(password));
                    ins.setString(3, firstName);
                    ins.setString(4, phone);
                    ins.setString(5, username);
                    ins.setString(6, country);
                    ins.setString(7, bio);
                    ins.setString(8, avatarB64);
                    ins.setString(9, SecurityUtil.hashToken(signupChallenge));
                    ins.setTimestamp(10, Timestamp.from(Instant.now().plusSeconds(900)));
                    ins.executeUpdate();
                }
                conn.commit();
            } catch (Exception ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(true);
            }
        }

        // VerifyEmailView triggers RESEND when the user clicks "Verify" so no duplicate email is sent here.
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement("SELECT * FROM users WHERE email = ?")) {
            ps.setString(1, email);
            ResultSet rs = ps.executeQuery();
            if (rs.next()) sendOk(socket, requestId, serializeUser(rs, true) + "|" + encode(signupChallenge));
        }
    }

    private void handleVerify(WebSocket socket, String requestId, Frame frame) throws Exception {
        frame.requireFields(5);
        String email = frame.decodedEmail(3);
        String code = frame.decodedText(4, 16).trim();
        String deviceId = frame.size() > 5 ? frame.decodedText(5, 255).trim() : "";
        String deviceName = frame.size() > 6 ? frame.decodedText(6, 255).trim() : "Desktop";
        String challengeToken = frame.size() > 7 ? frame.decodedText(7, 256).trim() : "";
        if (deviceId.isEmpty()) deviceId = "DEVICE-" + UUID.randomUUID();
        if (challengeToken.isEmpty()) {
            throw new RequestException("Verification session expired. Please sign in again.");
        }

        if (!otpLimiter.allow("otp-ip:" + extractIp(socket), 60, 600_000L)
            || !otpLimiter.allow("otp-acct:" + email, 8, 600_000L)) {
            throw new RequestException("Too many verification attempts. Please request a new code.");
        }

        try (Connection conn = db.borrow()) {
            long userId = -1L;
            int ttlDays = 30;
            // SA-02: Require password-verified login/signup challenge token & reject PASSWORD_RESET OTPs
            try (PreparedStatement consume = conn.prepareStatement("""
                UPDATE users
                SET verified = TRUE,
                    verification_code_hash = NULL,
                    verification_expires_at = NULL,
                    verification_attempts = 0,
                    verification_purpose = NULL,
                    login_challenge_hash = NULL,
                    login_challenge_expires_at = NULL
                WHERE email = ?
                  AND verification_code_hash = ?
                  AND verification_expires_at > CURRENT_TIMESTAMP
                  AND verification_attempts < ?
                  AND verification_purpose IN ('SIGNUP', 'LOGIN_2FA')
                  AND login_challenge_hash = ?
                  AND login_challenge_expires_at > CURRENT_TIMESTAMP
                RETURNING id, session_ttl_days
            """)) {
                consume.setString(1, email);
                consume.setString(2, SecurityUtil.hashToken(code));
                consume.setInt(3, MAX_OTP_ATTEMPTS);
                consume.setString(4, SecurityUtil.hashToken(challengeToken));
                ResultSet rs = consume.executeQuery();
                if (rs.next()) {
                    userId = rs.getLong("id");
                    ttlDays = rs.getInt("session_ttl_days") > 0 ? rs.getInt("session_ttl_days") : 30;
                }
            }

            if (userId <= 0) {
                try (PreparedStatement fail = conn.prepareStatement("""
                    UPDATE users
                    SET verification_attempts = verification_attempts + 1,
                        verification_code_hash = CASE WHEN verification_attempts + 1 >= ? THEN NULL ELSE verification_code_hash END
                    WHERE email = ? AND login_challenge_hash = ?
                """)) {
                    fail.setInt(1, MAX_OTP_ATTEMPTS);
                    fail.setString(2, email);
                    fail.setString(3, SecurityUtil.hashToken(challengeToken));
                    fail.executeUpdate();
                }
                throw new RequestException("Invalid or expired verification code.");
            }

            String issued = chat.issueOrUpdateSession(socket, conn, userId, email, ttlDays, deviceId, deviceName);
            try (PreparedStatement sel = conn.prepareStatement("SELECT * FROM users WHERE id = ?")) {
                sel.setLong(1, userId);
                ResultSet rs = sel.executeQuery();
                sendOk(socket, requestId, "VERIFIED|" + issued + "|" + (rs.next() ? serializeUser(rs, true) : ""));
            }
        }
    }

    private void handleResume(WebSocket socket, String requestId, Frame frame) throws Exception {
        rotateRefreshToken(socket, requestId, frame, true);
    }

    private void handleRefreshJwt(WebSocket socket, String requestId, Frame frame) throws Exception {
        rotateRefreshToken(socket, requestId, frame, false);
    }

    /** Shared atomic compare-and-swap refresh rotation for both RESUME and REFRESH_JWT. */
    private void rotateRefreshToken(WebSocket socket, String requestId, Frame frame, boolean includeUserProfile) throws Exception {
        frame.requireFields(6);
        String accessJwt = frame.decodedText(3, JwtUtil.MAX_JWT_LENGTH).trim();
        String refreshToken = frame.decodedText(4, 256).trim();
        String deviceId = frame.decodedText(5, 255).trim();
        String deviceName = includeUserProfile && frame.size() > 6 ? frame.decodedText(6, 255).trim() : "";

        long nowSec = Instant.now().getEpochSecond();
        JwtUtil.Claims claims = JwtUtil.verifyAndParse(db.jwtSecretKey(), accessJwt, true, nowSec);
        if (claims == null || refreshToken.isEmpty() || deviceId.isEmpty() || !deviceId.equals(claims.deviceId())) {
            throw new RequestException("SESSION_EXPIRED");
        }

        long sessionId = parseLong(claims.sid(), -1L);
        long userId = parseLong(claims.sub(), -1L);
        if (sessionId <= 0 || userId <= 0) throw new RequestException("SESSION_EXPIRED");

        String newRefresh = SecurityUtil.generateToken();
        try (Connection conn = db.borrow()) {
            Timestamp expiresAt = null;
            try (PreparedStatement rotate = conn.prepareStatement("""
                UPDATE user_sessions
                SET refresh_token_hash = ?, ip_address = ?,
                    device_name = CASE WHEN ? <> '' THEN ? ELSE device_name END,
                    last_active_at = CURRENT_TIMESTAMP
                WHERE id = ? AND user_id = ? AND device_id = ? AND revoked = FALSE
                  AND expires_at > CURRENT_TIMESTAMP AND refresh_token_hash = ?
                RETURNING expires_at
            """)) {
                rotate.setString(1, SecurityUtil.hashToken(newRefresh));
                rotate.setString(2, extractIp(socket));
                rotate.setString(3, deviceName);
                rotate.setString(4, deviceName);
                rotate.setLong(5, sessionId);
                rotate.setLong(6, userId);
                rotate.setString(7, deviceId);
                rotate.setString(8, SecurityUtil.hashToken(refreshToken));
                ResultSet rs = rotate.executeQuery();
                if (rs.next()) expiresAt = rs.getTimestamp(1);
            }

            if (expiresAt == null) {
                try (PreparedStatement revoke = conn.prepareStatement("UPDATE user_sessions SET revoked = TRUE WHERE id = ? AND user_id = ?")) {
                    revoke.setLong(1, sessionId);
                    revoke.setLong(2, userId);
                    revoke.executeUpdate();
                }
                throw new RequestException("SESSION_EXPIRED");
            }

            long newExpSec = nowSec + JwtUtil.ACCESS_TTL_SECONDS;
            String newJwt = JwtUtil.createAccessToken(db.jwtSecretKey(), String.valueOf(userId), String.valueOf(sessionId), deviceId, nowSec);
            if (includeUserProfile) {
                try (PreparedStatement sel = conn.prepareStatement("SELECT * FROM users WHERE id = ? AND verified = TRUE")) {
                    sel.setLong(1, userId);
                    ResultSet rs = sel.executeQuery();
                    if (!rs.next()) throw new RequestException("SESSION_EXPIRED");
                    String email = rs.getString("email").trim().toLowerCase();
                    int ttlDays = rs.getInt("session_ttl_days") > 0 ? rs.getInt("session_ttl_days") : 30;
                    chat.bindPrincipal(socket, new Principal(userId, email, sessionId, deviceId, newExpSec));
                    sendOk(socket, requestId, encode(newJwt) + "|" + encode(newRefresh) + "|" + sessionId + "|"
                        + expiresAt.getTime() + "|" + ttlDays + "|" + serializeUser(rs, true));
                }
            } else {
                String email = chat.lookupVerifiedEmail(userId);
                if (email == null) throw new RequestException("SESSION_EXPIRED");
                chat.bindPrincipal(socket, new Principal(userId, email, sessionId, deviceId, newExpSec));
                sendOk(socket, requestId, encode(newJwt) + "|" + encode(newRefresh) + "|" + expiresAt.getTime());
            }
        }
    }

    private void handleResend(WebSocket socket, String requestId, Frame frame) throws Exception {
        frame.requireFields(5);
        String email = frame.decodedEmail(3);
        String challengeToken = frame.decodedText(4, 256).trim();
        if (challengeToken.isEmpty()) {
            throw new RequestException("Verification session expired. Please sign in again.");
        }
        if (!resendLimiter.allow("resend-acct:" + email, 1, 45_000L)
            || !resendLimiter.allow("resend-ip:" + extractIp(socket), 40, 3_600_000L)) {
            throw new RequestException("Please wait before requesting another code.");
        }

        String otpCode = SecurityUtil.generateVerificationCode();
        String username = null;
        // SA-02: Only allow RESEND when caller proves possession of an active password-verified/signup challenge
        try (Connection conn = db.borrow(); PreparedStatement upd = conn.prepareStatement("""
            UPDATE users
            SET verification_code_hash = ?,
                verification_expires_at = ?,
                verification_attempts = 0,
                verification_purpose = CASE WHEN verified = TRUE THEN 'LOGIN_2FA' ELSE 'SIGNUP' END
            WHERE email = ?
              AND login_challenge_hash = ?
              AND login_challenge_expires_at > CURRENT_TIMESTAMP
            RETURNING username
        """)) {
            upd.setString(1, SecurityUtil.hashToken(otpCode));
            upd.setTimestamp(2, Timestamp.from(Instant.now().plusSeconds(600)));
            upd.setString(3, email);
            upd.setString(4, SecurityUtil.hashToken(challengeToken));
            ResultSet rs = upd.executeQuery();
            if (rs.next()) username = rs.getString("username");
        }
        if (username == null) {
            throw new RequestException("Verification session expired. Please sign in again.");
        }
        EmailService.sendVerificationEmail(email, username, otpCode);
        sendOk(socket, requestId, "SENT");
    }

    private void handleForgotPassword(WebSocket socket, String requestId, Frame frame) throws Exception {
        frame.requireFields(4);
        String email = frame.decodedEmail(3);
        if (!email.contains("@") || email.length() < 5) {
            throw new RequestException("Please enter a valid email address.");
        }
        if (!resendLimiter.allow("reset-acct:" + email, 1, 45_000L)
            || !resendLimiter.allow("reset-ip:" + extractIp(socket), 40, 3_600_000L)) {
            throw new RequestException("Please wait before requesting another code.");
        }

        String otpCode = SecurityUtil.generateVerificationCode();
        String username = null;
        try (Connection conn = db.borrow(); PreparedStatement upd = conn.prepareStatement("""
            UPDATE users
            SET verification_code_hash = ?,
                verification_expires_at = ?,
                verification_attempts = 0,
                verification_purpose = 'PASSWORD_RESET',
                reset_token_hash = NULL,
                reset_token_expires_at = NULL
            WHERE email = ? AND verified = TRUE
            RETURNING username
        """)) {
            upd.setString(1, SecurityUtil.hashToken(otpCode));
            upd.setTimestamp(2, Timestamp.from(Instant.now().plusSeconds(600)));
            upd.setString(3, email);
            ResultSet rs = upd.executeQuery();
            if (rs.next()) username = rs.getString("username");
        }
        if (username != null) {
            EmailService.sendPasswordResetEmail(email, username, otpCode);
        }
        sendOk(socket, requestId, "SENT");
    }

    private void handleVerifyResetCode(WebSocket socket, String requestId, Frame frame) throws Exception {
        frame.requireFields(5);
        String email = frame.decodedEmail(3);
        String code = frame.decodedText(4, 16).trim();
        if (!otpLimiter.allow("reset-otp-ip:" + extractIp(socket), 60, 600_000L)
            || !otpLimiter.allow("reset-otp-acct:" + email, 8, 600_000L)) {
            throw new RequestException("Too many verification attempts. Please request a new code.");
        }

        String resetToken = SecurityUtil.generateToken();
        try (Connection conn = db.borrow()) {
            boolean matched = false;
            try (PreparedStatement consume = conn.prepareStatement("""
                UPDATE users
                SET verification_code_hash = NULL,
                    verification_expires_at = NULL,
                    verification_attempts = 0,
                    verification_purpose = NULL,
                    reset_token_hash = ?,
                    reset_token_expires_at = ?
                WHERE email = ?
                  AND verified = TRUE
                  AND verification_purpose = 'PASSWORD_RESET'
                  AND verification_code_hash = ?
                  AND verification_expires_at > CURRENT_TIMESTAMP
                  AND verification_attempts < ?
                RETURNING id
            """)) {
                consume.setString(1, SecurityUtil.hashToken(resetToken));
                consume.setTimestamp(2, Timestamp.from(Instant.now().plusSeconds(600)));
                consume.setString(3, email);
                consume.setString(4, SecurityUtil.hashToken(code));
                consume.setInt(5, MAX_OTP_ATTEMPTS);
                matched = consume.executeQuery().next();
            }

            if (!matched) {
                try (PreparedStatement fail = conn.prepareStatement("""
                    UPDATE users
                    SET verification_attempts = verification_attempts + 1,
                        verification_code_hash = CASE WHEN verification_attempts + 1 >= ? THEN NULL ELSE verification_code_hash END
                    WHERE email = ?
                """)) {
                    fail.setInt(1, MAX_OTP_ATTEMPTS);
                    fail.setString(2, email);
                    fail.executeUpdate();
                }
                throw new RequestException("Invalid code");
            }
        }
        sendOk(socket, requestId, encode(resetToken));
    }

    private void handleResetPassword(WebSocket socket, String requestId, Frame frame) throws Exception {
        frame.requireFields(6);
        String email = frame.decodedEmail(3);
        String resetToken = frame.decodedText(4, 256).trim();
        String newPassword = frame.decodedText(5, SecurityUtil.MAX_PASSWORD_LENGTH);

        String strengthErr = SecurityUtil.validatePasswordStrength(newPassword);
        if (strengthErr != null) throw new RequestException(strengthErr);

        String newHash = SecurityUtil.hashPassword(newPassword);
        List<Long> revokedSessionIds = new ArrayList<>();
        try (Connection conn = db.borrow()) {
            conn.setAutoCommit(false);
            try {
                long userId = -1L;
                try (PreparedStatement upd = conn.prepareStatement("""
                    UPDATE users
                    SET password_hash = ?,
                        reset_token_hash = NULL,
                        reset_token_expires_at = NULL
                    WHERE email = ?
                      AND reset_token_hash = ?
                      AND reset_token_expires_at > CURRENT_TIMESTAMP
                    RETURNING id
                """)) {
                    upd.setString(1, newHash);
                    upd.setString(2, email);
                    upd.setString(3, SecurityUtil.hashToken(resetToken));
                    ResultSet rs = upd.executeQuery();
                    if (rs.next()) userId = rs.getLong(1);
                }

                if (userId <= 0) {
                    conn.rollback();
                    throw new RequestException("Reset session expired. Please request a new code.");
                }

                // Invalidate all active sessions after password reset
                try (PreparedStatement rev = conn.prepareStatement(
                    "UPDATE user_sessions SET revoked = TRUE WHERE user_id = ? AND revoked = FALSE RETURNING id")) {
                    rev.setLong(1, userId);
                    ResultSet rs = rev.executeQuery();
                    while (rs.next()) revokedSessionIds.add(rs.getLong(1));
                }
                conn.commit();
            } catch (Exception ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(true);
            }
        }
        revokedSessionIds.forEach(chat::notifySessionRevoked);
        sendOk(socket, requestId, "OK");
    }

    private void handleLogout(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.getPrincipal(socket);
        if (actor != null) {
            revokeSessionRow(actor.sessionId(), actor.userId());
            chat.unbindSocket(socket, true);
        } else if (frame.size() > 3 && !frame.raw(3).isBlank()) {
            JwtUtil.Claims claims = chat.verifyActiveSessionJwt(frame.decodedText(3, JwtUtil.MAX_JWT_LENGTH).trim(), true);
            if (claims != null) {
                long sessionId = parseLong(claims.sid(), -1L);
                revokeSessionRow(sessionId, parseLong(claims.sub(), -1L));
                chat.notifySessionRevoked(sessionId);
            }
        }
        sendOk(socket, requestId, "OK");
    }

    private void handleListSessions(WebSocket socket, String requestId) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        int ttlDays = 30;
        StringBuilder rows = new StringBuilder();
        try (Connection conn = db.borrow()) {
            try (PreparedStatement ps = conn.prepareStatement("SELECT session_ttl_days FROM users WHERE id = ?")) {
                ps.setLong(1, actor.userId());
                ResultSet rs = ps.executeQuery();
                if (rs.next() && rs.getInt(1) > 0) ttlDays = rs.getInt(1);
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                SELECT id, device_id, device_name, ip_address, location, created_at, last_active_at, expires_at
                FROM user_sessions
                WHERE user_id = ? AND revoked = FALSE AND expires_at > CURRENT_TIMESTAMP
                ORDER BY last_active_at DESC NULLS LAST, id DESC
            """)) {
                ps.setLong(1, actor.userId());
                ResultSet rs = ps.executeQuery();
                while (rs.next()) {
                    long sid = rs.getLong("id");
                    String ip = rs.getString("ip_address");
                    String loc = rs.getString("location");
                    if ((loc == null || loc.isBlank()) && ip != null && !ip.isBlank()) {
                        if (isPrivateOrLoopbackIp(ip)) {
                            loc = "Local Network";
                        } else {
                            chat.resolveLocationAsync(sid, ip);
                        }
                    }
                    if (rows.length() > 0) rows.append(";");
                    Timestamp created = rs.getTimestamp("created_at");
                    Timestamp active = rs.getTimestamp("last_active_at");
                    Timestamp expires = rs.getTimestamp("expires_at");
                    rows.append(sid).append(",")
                        .append(encode(rs.getString("device_id"))).append(",")
                        .append(encode(rs.getString("device_name"))).append(",")
                        .append(encode(ip)).append(",")
                        .append(created != null ? created.getTime() : 0L).append(",")
                        .append(active != null ? active.getTime() : 0L).append(",")
                        .append(expires != null ? expires.getTime() : 0L).append(",")
                        .append(sid == actor.sessionId()).append(",")
                        .append(encode(loc == null ? "" : loc));
                }
            }
        }
        sendOk(socket, requestId, ttlDays + "|" + rows);
    }

    private void handleRevokeSession(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(5);
        long targetSessionId = parseLong(frame.decodedText(4, 32).trim(), -1L);
        if (targetSessionId <= 0) throw new RequestException("Invalid session");
        revokeSessionRow(targetSessionId, actor.userId());
        chat.notifySessionRevoked(targetSessionId);
        sendOk(socket, requestId, "OK");
    }

    private void handleRevokeOtherSessions(WebSocket socket, String requestId) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        List<Long> revokedIds = new ArrayList<>();
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement(
            "UPDATE user_sessions SET revoked = TRUE WHERE user_id = ? AND id <> ? AND revoked = FALSE RETURNING id")) {
            ps.setLong(1, actor.userId());
            ps.setLong(2, actor.sessionId());
            ResultSet rs = ps.executeQuery();
            while (rs.next()) revokedIds.add(rs.getLong(1));
        }
        revokedIds.forEach(chat::notifySessionRevoked);
        sendOk(socket, requestId, String.valueOf(revokedIds.size()));
    }

    private void handleSetSessionTtl(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(5);
        int days = (int) Math.max(1, Math.min(365, parseLong(frame.decodedText(4, 16).trim(), 30)));
        Timestamp newExpiry = Timestamp.from(Instant.now().plusSeconds(days * 86400L));
        try (Connection conn = db.borrow()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement u1 = conn.prepareStatement("UPDATE users SET session_ttl_days = ? WHERE id = ?")) {
                    u1.setInt(1, days);
                    u1.setLong(2, actor.userId());
                    u1.executeUpdate();
                }
                try (PreparedStatement u2 = conn.prepareStatement(
                    "UPDATE user_sessions SET expires_at = ?, last_active_at = CURRENT_TIMESTAMP WHERE id = ? AND user_id = ? AND revoked = FALSE")) {
                    u2.setTimestamp(1, newExpiry);
                    u2.setLong(2, actor.sessionId());
                    u2.setLong(3, actor.userId());
                    u2.executeUpdate();
                }
                conn.commit();
            } catch (Exception ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(true);
            }
        }
        sendOk(socket, requestId, newExpiry.getTime() + "|" + days);
    }

    private void revokeSessionRow(long sessionId, long userId) throws SQLException {
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement(
            "UPDATE user_sessions SET revoked = TRUE WHERE id = ? AND user_id = ?")) {
            ps.setLong(1, sessionId);
            ps.setLong(2, userId);
            ps.executeUpdate();
        }
    }

    // ==================== CONTACTS, PROFILE, BLOCKS & HISTORY ====================

    private void handleFindUser(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(4);
        if (!findLimiter.allow("find:" + actor.userId(), 20, 60_000L)) {
            throw new RequestException("Too many searches. Please wait a moment.");
        }
        String query = frame.decodedEmail(3);
        if (query.isEmpty()) throw new RequestException("NOT_FOUND");
        String usernameQuery = query.startsWith("@") ? query : "@" + query;

        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement(
            "SELECT * FROM users WHERE (email = ? OR username = ?) AND email <> ? AND verified = TRUE")) {
            ps.setString(1, query);
            ps.setString(2, usernameQuery);
            ps.setString(3, actor.email());
            ResultSet rs = ps.executeQuery();
            if (rs.next()) sendOk(socket, requestId, serializeUser(rs, false));
            else throw new RequestException("NOT_FOUND");
        }
    }

    private void handleContactChange(WebSocket socket, String requestId, Frame frame, boolean add) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(5);
        String target = frame.decodedEmail(4);
        if (add && (target.isEmpty() || target.equals(actor.email()))) throw new RequestException("Invalid contact");

        String sql = add
            ? "INSERT INTO user_contacts (owner_email, contact_email) VALUES (?, ?) ON CONFLICT DO NOTHING"
            : "DELETE FROM user_contacts WHERE owner_email = ? AND contact_email = ?";
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, actor.email());
            ps.setString(2, target);
            ps.executeUpdate();
        }
        sendOk(socket, requestId, "OK");
        chat.broadcastPresence();
    }

    private void handleLoadContacts(WebSocket socket, String requestId) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        StringBuilder rows = new StringBuilder();
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement("""
            SELECT u.*,
                   EXISTS(SELECT 1 FROM blocked_users bu WHERE LOWER(bu.owner_email) = ? AND LOWER(bu.blocked_email) = LOWER(u.email)) AS is_blocked,
                   EXISTS(SELECT 1 FROM blocked_users bu WHERE LOWER(bu.owner_email) = LOWER(u.email) AND LOWER(bu.blocked_email) = ?) AS is_blocked_by
            FROM users u INNER JOIN user_contacts uc ON LOWER(u.email) = LOWER(uc.contact_email)
            WHERE LOWER(uc.owner_email) = ? ORDER BY u.first_name, u.username
        """)) {
            ps.setString(1, actor.email());
            ps.setString(2, actor.email());
            ps.setString(3, actor.email());
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                if (rows.length() > 0) rows.append(";");
                rows.append(serializeUser(rs, false))
                    .append(",").append(rs.getBoolean("is_blocked"))
                    .append(",").append(rs.getBoolean("is_blocked_by"));
            }
        }
        sendOk(socket, requestId, rows.toString());
    }

    private void handleLoadMessages(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(5);
        String peer = frame.decodedEmail(4);
        StringBuilder rows = new StringBuilder();

        try (Connection conn = db.borrow()) {
            String sql;
            boolean isGroup = peer.startsWith("group:");
            String groupId = isGroup ? sanitizeId(peer.substring("group:".length()), 64) : "";
            if (isGroup) {
                if (!chat.isGroupMember(groupId, actor.email())) throw new RequestException("FORBIDDEN");
                sql = """
                    SELECT msg_id, sender_email, body, sent_epoch, status, media_type, media_name, media_size, COALESCE(edited, FALSE) AS edited
                    FROM (SELECT id, msg_id, sender_email, body, sent_epoch, status, media_type, media_name, media_size, edited
                          FROM messages WHERE recipient_email = ? ORDER BY id DESC LIMIT 500) sub ORDER BY id ASC
                """;
            } else {
                sql = """
                    SELECT msg_id, sender_email, body, sent_epoch, status, media_type, media_name, media_size, COALESCE(edited, FALSE) AS edited
                    FROM (SELECT id, msg_id, sender_email, body, sent_epoch, status, media_type, media_name, media_size, edited
                          FROM messages WHERE (sender_email = ? AND recipient_email = ?) OR (sender_email = ? AND recipient_email = ?)
                          ORDER BY id DESC LIMIT 500) sub ORDER BY id ASC
                """;
            }
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                if (isGroup) {
                    ps.setString(1, "group:" + groupId);
                } else {
                    ps.setString(1, actor.email());
                    ps.setString(2, peer);
                    ps.setString(3, peer);
                    ps.setString(4, actor.email());
                }
                ResultSet rs = ps.executeQuery();
                while (rs.next()) {
                    if (rows.length() > 0) rows.append(";");
                    rows.append(encode(rs.getString("msg_id"))).append(",")
                        .append(encode(rs.getString("sender_email"))).append(",")
                        .append(encode(rs.getString("body"))).append(",")
                        .append(rs.getLong("sent_epoch")).append(",")
                        .append(encode(rs.getString("status"))).append(",")
                        .append(encode(rs.getString("media_type"))).append(",")
                        .append(encode(rs.getString("media_name"))).append(",")
                        .append(encode(rs.getString("media_size"))).append(",")
                        .append(rs.getBoolean("edited"));
                }
            }
        }
        sendOk(socket, requestId, rows.toString());
    }

    private void handleUpdateProfile(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(10);

        String firstName = frame.decodedText(4, 100);
        String lastName = frame.decodedText(5, 100);
        String phone = frame.decodedText(6, 50);
        String username = frame.decodedText(7, 100).trim().toLowerCase();
        if (!username.isEmpty() && !username.startsWith("@")) username = "@" + username;
        String country = frame.decodedText(8, 100);
        String bio = frame.decodedText(9, 500);
        String avatarB64 = frame.size() > 10 ? frame.raw(10) : "";
        if (!isValidAvatarBase64(avatarB64)) throw new RequestException("Invalid avatar image format or size.");

        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement("""
            UPDATE users SET first_name = ?, last_name = ?, phone = ?, username = ?, country = ?, bio = ?, avatar_b64 = ?
            WHERE id = ?
        """)) {
            ps.setString(1, firstName);
            ps.setString(2, lastName);
            ps.setString(3, phone);
            ps.setString(4, username);
            ps.setString(5, country);
            ps.setString(6, bio);
            ps.setString(7, avatarB64);
            ps.setLong(8, actor.userId());
            ps.executeUpdate();
        }

        String updateFrame = "PROFILE_UPDATE|" + actor.email() + "|" + encode(firstName) + "|" + encode(lastName)
            + "|" + encode(username) + "|" + encode(bio) + "|" + avatarB64;
        chat.broadcastProfileToContacts(socket, actor.email(), updateFrame);
        sendOk(socket, requestId, "OK");
    }

    private void handleUpdatePrivacy(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(6);
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement(
            "UPDATE users SET two_factor_enabled = ?, hide_phone = ? WHERE id = ?")) {
            ps.setBoolean(1, frame.boolVal(4));
            ps.setBoolean(2, frame.boolVal(5));
            ps.setLong(3, actor.userId());
            ps.executeUpdate();
        }
        sendOk(socket, requestId, "OK");
    }

    private void handleBlockChange(WebSocket socket, String requestId, Frame frame, boolean block) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(5);
        String target = frame.decodedEmail(4);
        if (block && (target.isEmpty() || target.equals(actor.email()))) throw new RequestException("Invalid target");

        String sql = block
            ? "INSERT INTO blocked_users (owner_email, blocked_email) VALUES (?, ?) ON CONFLICT DO NOTHING"
            : "DELETE FROM blocked_users WHERE owner_email = ? AND blocked_email = ?";
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, actor.email());
            ps.setString(2, target);
            ps.executeUpdate();
        }
        sendOk(socket, requestId, "OK");
        chat.sendToUser(target, "BLOCK_STATUS|" + actor.email() + "|" + block);
        chat.broadcastPresence();
    }

    private void handleLoadBlocked(WebSocket socket, String requestId) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        StringBuilder rows = new StringBuilder();
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement("""
            SELECT u.* FROM users u INNER JOIN blocked_users bu ON LOWER(u.email) = LOWER(bu.blocked_email)
            WHERE LOWER(bu.owner_email) = ?
        """)) {
            ps.setString(1, actor.email());
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                if (rows.length() > 0) rows.append(";");
                rows.append(serializeUser(rs, false));
            }
        }
        sendOk(socket, requestId, rows.toString());
    }

    // ==================== GROUPS ====================

    private void handleCreateGroup(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(6);
        if (!groupLimiter.allow("grp:" + actor.userId(), 10, 3_600_000L)) {
            throw new RequestException("Too many groups created. Please try again later.");
        }
        String groupName = frame.decodedText(4, 150).trim();
        if (groupName.isEmpty()) throw new RequestException("Group name required");

        String[] rawMembers = frame.decodedText(5, 8192).split(",");
        LinkedHashSet<String> validMembers = new LinkedHashSet<>();
        for (String member : rawMembers) {
            if (validMembers.size() >= 100) break;
            String normalized = member.trim().toLowerCase();
            if (normalized.isEmpty() || normalized.equals(actor.email())) continue;
            // SA-05: Enforce bidirectional block check so blocked users cannot inject victims into groups
            if (chat.isBlockedBetween(normalized, actor.email()) || chat.isBlockedBetween(actor.email(), normalized)) continue;
            validMembers.add(normalized);
        }

        String groupId = UUID.randomUUID().toString();
        try (Connection conn = db.borrow()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement("INSERT INTO chat_groups (id, name, created_by) VALUES (?, ?, ?)")) {
                    ps.setString(1, groupId);
                    ps.setString(2, groupName);
                    ps.setString(3, actor.email());
                    ps.executeUpdate();
                }
                try (PreparedStatement pm = conn.prepareStatement(
                    "INSERT INTO group_members (group_id, member_email, role) VALUES (?, ?, ?) ON CONFLICT DO NOTHING");
                     PreparedStatement exists = conn.prepareStatement(
                    "SELECT 1 FROM users WHERE LOWER(email) = ? AND verified = TRUE")) {
                    pm.setString(1, groupId);
                    pm.setString(2, actor.email());
                    pm.setString(3, "OWNER");
                    pm.executeUpdate();
                    for (String normalized : validMembers) {
                        exists.setString(1, normalized);
                        if (!exists.executeQuery().next()) continue;
                        pm.setString(1, groupId);
                        pm.setString(2, normalized);
                        pm.setString(3, "MEMBER");
                        pm.executeUpdate();
                    }
                }
                conn.commit();
            } catch (Exception ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(true);
            }
        }
        sendOk(socket, requestId, groupId);
        chat.broadcastPresence();
    }

    private void handleAddGroupMember(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(5);
        String groupId = frame.decodedId(3, 64);
        String newMember = frame.decodedEmail(4);
        if (!chat.isGroupAdminOrOwner(groupId, actor.email())) throw new RequestException("FORBIDDEN");
        if (newMember.isEmpty() || newMember.equals(actor.email())) throw new RequestException("Invalid member");
        // SA-05: Block check & prevent forced re-add after victim explicitly left the group
        if (chat.isBlockedBetween(newMember, actor.email()) || chat.isBlockedBetween(actor.email(), newMember)) {
            throw new RequestException("Cannot add this user to the group.");
        }

        try (Connection conn = db.borrow()) {
            try (PreparedStatement exists = conn.prepareStatement("SELECT 1 FROM users WHERE LOWER(email) = ? AND verified = TRUE")) {
                exists.setString(1, newMember);
                if (!exists.executeQuery().next()) throw new RequestException("User not found.");
            }
            try (PreparedStatement left = conn.prepareStatement("SELECT 1 FROM group_left_members WHERE group_id = ? AND LOWER(member_email) = ?")) {
                left.setString(1, groupId);
                left.setString(2, newMember);
                if (left.executeQuery().next()) {
                    throw new RequestException("This user previously left the group and cannot be re-added.");
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO group_members (group_id, member_email, role) VALUES (?, ?, 'MEMBER') ON CONFLICT DO NOTHING")) {
                ps.setString(1, groupId);
                ps.setString(2, newMember);
                ps.executeUpdate();
            }
        }
        sendOk(socket, requestId, "OK");
        chat.broadcastPresence();
    }

    private void handleLeaveGroup(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(4);
        String groupId = frame.decodedId(3, 64);
        try (Connection conn = db.borrow()) {
            try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM group_members WHERE group_id = ? AND LOWER(member_email) = ?")) {
                ps.setString(1, groupId);
                ps.setString(2, actor.email());
                ps.executeUpdate();
            }
            try (PreparedStatement optOut = conn.prepareStatement(
                "INSERT INTO group_left_members (group_id, member_email) VALUES (?, ?) ON CONFLICT DO NOTHING")) {
                optOut.setString(1, groupId);
                optOut.setString(2, actor.email());
                optOut.executeUpdate();
            }
        }
        sendOk(socket, requestId, "OK");
    }

    private void handleLoadGroups(WebSocket socket, String requestId) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        StringBuilder rows = new StringBuilder();
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement("""
            SELECT g.id, g.name FROM chat_groups g
            INNER JOIN group_members gm ON g.id = gm.group_id
            WHERE LOWER(gm.member_email) = ?
        """)) {
            ps.setString(1, actor.email());
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                String groupId = rs.getString("id");
                if (rows.length() > 0) rows.append(";");
                rows.append(encode(groupId)).append(",")
                    .append(encode(rs.getString("name"))).append(",")
                    .append(encode(String.join(",", chat.getGroupMembers(groupId))));
            }
        }
        sendOk(socket, requestId, rows.toString());
    }

    // ==================== CALL HISTORY ====================

    private void handleLogCall(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(9);
        if (!callLogLimiter.allow("calllog:" + actor.userId(), 20, 600_000L)) {
            throw new RequestException("Too many call log requests.");
        }
        String callId = frame.decodedId(3, 64);
        String peer = frame.decodedEmail(4);
        boolean outgoing = frame.boolVal(5);
        String callType = frame.decodedText(6, 16).trim().toUpperCase();
        String outcome = frame.decodedText(7, 16).trim().toUpperCase();
        long startedAt = frame.longVal(8, System.currentTimeMillis());
        int durationSec = frame.size() > 9 ? (int) Math.max(0, Math.min(86_400, frame.longVal(9, 0))) : 0;

        if (peer.isEmpty() || peer.equals(actor.email())) throw new RequestException("Invalid call peer");
        // SA-08: Reject forged call logs for blocked or unauthorized peers
        if (chat.isBlockedBetween(peer, actor.email()) || chat.isBlockedBetween(actor.email(), peer)
            || !chat.isAuthorizedPeerRelationship(actor.email(), peer)) {
            sendOk(socket, requestId, "OK");
            return;
        }
        if (!"VOICE".equals(callType) && !"VIDEO".equals(callType)) callType = "VOICE";
        if (!Set.of("ANSWERED", "MISSED", "DECLINED", "CANCELLED").contains(outcome)) outcome = "CANCELLED";

        String caller = outgoing ? actor.email() : peer;
        String callee = outgoing ? peer : actor.email();

        // SA-08: Verify participant ownership on conflict update so third parties cannot overwrite another pair's call
        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement("""
            INSERT INTO call_history (call_id, caller_email, callee_email, call_type, outcome, started_at, duration_sec)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (call_id) DO UPDATE SET
                outcome = CASE WHEN EXCLUDED.duration_sec >= call_history.duration_sec THEN EXCLUDED.outcome ELSE call_history.outcome END,
                duration_sec = GREATEST(call_history.duration_sec, EXCLUDED.duration_sec)
            WHERE LOWER(call_history.caller_email) = ? OR LOWER(call_history.callee_email) = ?
        """)) {
            ps.setString(1, callId);
            ps.setString(2, caller);
            ps.setString(3, callee);
            ps.setString(4, callType);
            ps.setString(5, outcome);
            ps.setLong(6, startedAt);
            ps.setInt(7, durationSec);
            ps.setString(8, actor.email());
            ps.setString(9, actor.email());
            ps.executeUpdate();
        }
        sendOk(socket, requestId, "OK");
    }

    private void handleLoadCalls(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        String filterPeer = frame.size() > 3 ? frame.decodedEmail(3) : "";
        StringBuilder rows = new StringBuilder();

        String sql = filterPeer.isEmpty()
            ? """
                SELECT ch.call_id, ch.caller_email, ch.callee_email, ch.call_type, ch.outcome, ch.started_at, ch.duration_sec,
                       u.first_name, u.last_name, u.username, u.avatar_color, u.avatar_b64
                FROM call_history ch
                LEFT JOIN users u ON LOWER(u.email) = CASE WHEN LOWER(ch.caller_email) = ? THEN LOWER(ch.callee_email) ELSE LOWER(ch.caller_email) END
                WHERE (LOWER(ch.caller_email) = ? AND COALESCE(ch.caller_cleared, FALSE) = FALSE)
                   OR (LOWER(ch.callee_email) = ? AND COALESCE(ch.callee_cleared, FALSE) = FALSE)
                ORDER BY ch.started_at DESC
                LIMIT 100
              """
            : """
                SELECT ch.call_id, ch.caller_email, ch.callee_email, ch.call_type, ch.outcome, ch.started_at, ch.duration_sec,
                       u.first_name, u.last_name, u.username, u.avatar_color, u.avatar_b64
                FROM call_history ch
                LEFT JOIN users u ON LOWER(u.email) = CASE WHEN LOWER(ch.caller_email) = ? THEN LOWER(ch.callee_email) ELSE LOWER(ch.caller_email) END
                WHERE (LOWER(ch.caller_email) = ? AND LOWER(ch.callee_email) = ? AND COALESCE(ch.caller_cleared, FALSE) = FALSE)
                   OR (LOWER(ch.caller_email) = ? AND LOWER(ch.callee_email) = ? AND COALESCE(ch.callee_cleared, FALSE) = FALSE)
                ORDER BY ch.started_at DESC
                LIMIT 100
              """;

        try (Connection conn = db.borrow(); PreparedStatement ps = conn.prepareStatement(sql)) {
            if (filterPeer.isEmpty()) {
                ps.setString(1, actor.email());
                ps.setString(2, actor.email());
                ps.setString(3, actor.email());
            } else {
                ps.setString(1, actor.email());
                ps.setString(2, actor.email());
                ps.setString(3, filterPeer);
                ps.setString(4, filterPeer);
                ps.setString(5, actor.email());
            }
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                if (rows.length() > 0) rows.append(";");
                String caller = rs.getString("caller_email").toLowerCase();
                String callee = rs.getString("callee_email").toLowerCase();
                boolean outgoing = caller.equals(actor.email());
                String peerEmail = outgoing ? callee : caller;
                String first = rs.getString("first_name");
                String last = rs.getString("last_name");
                String uname = rs.getString("username");
                String fullName = ((first == null ? "" : first) + " " + (last == null ? "" : last)).trim();
                if (fullName.isEmpty()) fullName = (uname != null && !uname.isBlank()) ? uname : peerEmail;
                String color = rs.getString("avatar_color");
                String avatar = rs.getString("avatar_b64");

                rows.append(encode(rs.getString("call_id"))).append(",")
                    .append(encode(peerEmail)).append(",")
                    .append(encode(fullName)).append(",")
                    .append(encode(uname == null ? "" : uname)).append(",")
                    .append(encode(color == null ? "#6415D5" : color)).append(",")
                    .append(outgoing).append(",")
                    .append(encode(rs.getString("call_type"))).append(",")
                    .append(encode(rs.getString("outcome"))).append(",")
                    .append(rs.getLong("started_at")).append(",")
                    .append(rs.getInt("duration_sec")).append(",")
                    .append(avatar == null ? "" : avatar);
            }
        }
        sendOk(socket, requestId, rows.toString());
    }

    private void handleClearCalls(WebSocket socket, String requestId) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        // SA-08: Soft-delete only the caller's own view; hard-delete only when both parties cleared
        try (Connection conn = db.borrow()) {
            try (PreparedStatement p1 = conn.prepareStatement("UPDATE call_history SET caller_cleared = TRUE WHERE LOWER(caller_email) = ?")) {
                p1.setString(1, actor.email());
                p1.executeUpdate();
            }
            try (PreparedStatement p2 = conn.prepareStatement("UPDATE call_history SET callee_cleared = TRUE WHERE LOWER(callee_email) = ?")) {
                p2.setString(1, actor.email());
                p2.executeUpdate();
            }
            try (PreparedStatement prune = conn.prepareStatement("DELETE FROM call_history WHERE caller_cleared = TRUE AND callee_cleared = TRUE")) {
                prune.executeUpdate();
            }
        }
        sendOk(socket, requestId, "OK");
    }

    private void handleGetSecretTimer(WebSocket socket, String requestId) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        int ttlSec = chat.lookupSecretChatTtlSec(actor.userId());
        sendOk(socket, requestId, String.valueOf(ttlSec));
    }

    private void handleSetSecretTimer(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(4);
        int ttlSec;
        try {
            ttlSec = Integer.parseInt(frame.trimmed(3));
        } catch (NumberFormatException e) {
            throw new RequestException("Invalid secret chat timer value");
        }
        if (ttlSec != 300 && ttlSec != 600 && ttlSec != 1800 && ttlSec != 10800 && ttlSec != 21600 && ttlSec != 86400) {
            throw new RequestException("Unsupported secret chat timer duration");
        }
        try (Connection conn = db.borrow();
             PreparedStatement ps = conn.prepareStatement("UPDATE users SET secret_chat_ttl_sec = ? WHERE id = ?")) {
            ps.setInt(1, ttlSec);
            ps.setLong(2, actor.userId());
            ps.executeUpdate();
        }
        chat.notifySecretTimerUpdated(actor.email());
        sendOk(socket, requestId, String.valueOf(ttlSec));
    }

    private void handleLoadSecretMessages(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(5);
        String peer = frame.decodedEmail(4);
        if (peer.isEmpty()) {
            sendOk(socket, requestId, "");
            return;
        }
        chat.purgeExpiredSecretMessages();
        StringBuilder rows = new StringBuilder();
        try (Connection conn = db.borrow();
             PreparedStatement ps = conn.prepareStatement("""
                 SELECT msg_id, sender_email, body, sent_epoch, expires_at, COALESCE(edited, FALSE) AS edited
                 FROM secret_messages
                 WHERE expires_at > CURRENT_TIMESTAMP
                   AND ((LOWER(sender_email) = ? AND LOWER(recipient_email) = ?)
                     OR (LOWER(sender_email) = ? AND LOWER(recipient_email) = ?))
                 ORDER BY id ASC
                 LIMIT 200
             """)) {
            ps.setString(1, actor.email());
            ps.setString(2, peer);
            ps.setString(3, peer);
            ps.setString(4, actor.email());
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                if (rows.length() > 0) rows.append(";");
                Timestamp exp = rs.getTimestamp("expires_at");
                rows.append(encode(rs.getString("msg_id"))).append(",")
                    .append(encode(rs.getString("sender_email"))).append(",")
                    .append(encode(rs.getString("body"))).append(",")
                    .append(rs.getLong("sent_epoch")).append(",")
                    .append(exp != null ? exp.getTime() : 0L).append(",")
                    .append(rs.getBoolean("edited"));
            }
        }
        sendOk(socket, requestId, rows.toString());
    }

    // ==================== CHAT MANAGEMENT (DELETE HISTORY / DELETE MSG / EDIT MSG) ====================

    private void handleDeleteChatHistory(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(4);
        String peer = frame.decodedEmail(3);
        if (peer.isEmpty()) throw new RequestException("Invalid conversation");

        boolean isGroup = peer.startsWith("group:");
        try (Connection conn = db.borrow()) {
            if (isGroup) {
                String groupId = sanitizeId(peer.substring("group:".length()), 64);
                if (!chat.isGroupMember(groupId, actor.email())) throw new RequestException("FORBIDDEN");
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM messages WHERE recipient_email = ?")) {
                    ps.setString(1, "group:" + groupId);
                    ps.executeUpdate();
                }
                chat.broadcastToGroup(groupId, actor.email(), "CHAT_CLEARED|group:" + groupId);
            } else {
                try (PreparedStatement p1 = conn.prepareStatement("""
                    DELETE FROM messages
                    WHERE (LOWER(sender_email) = ? AND LOWER(recipient_email) = ?)
                       OR (LOWER(sender_email) = ? AND LOWER(recipient_email) = ?)
                """)) {
                    p1.setString(1, actor.email());
                    p1.setString(2, peer);
                    p1.setString(3, peer);
                    p1.setString(4, actor.email());
                    p1.executeUpdate();
                }
                try (PreparedStatement p2 = conn.prepareStatement("""
                    DELETE FROM secret_messages
                    WHERE (LOWER(sender_email) = ? AND LOWER(recipient_email) = ?)
                       OR (LOWER(sender_email) = ? AND LOWER(recipient_email) = ?)
                """)) {
                    p2.setString(1, actor.email());
                    p2.setString(2, peer);
                    p2.setString(3, peer);
                    p2.setString(4, actor.email());
                    p2.executeUpdate();
                }
                chat.sendToUser(peer, "CHAT_CLEARED|" + actor.email());
            }
        }
        sendOk(socket, requestId, "OK");
    }

    private void handleDeleteMessage(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(6);
        String msgId = frame.decodedId(3, 64);
        String peer = frame.decodedEmail(4);
        boolean isPrivate = frame.boolVal(5);

        boolean isGroup = peer.startsWith("group:");
        int deleted;
        try (Connection conn = db.borrow()) {
            if (isPrivate) {
                try (PreparedStatement ps = conn.prepareStatement("""
                    DELETE FROM secret_messages
                    WHERE msg_id = ? AND (LOWER(sender_email) = ? OR LOWER(recipient_email) = ?)
                """)) {
                    ps.setString(1, msgId);
                    ps.setString(2, actor.email());
                    ps.setString(3, actor.email());
                    deleted = ps.executeUpdate();
                }
            } else if (isGroup) {
                String groupId = sanitizeId(peer.substring("group:".length()), 64);
                if (!chat.isGroupMember(groupId, actor.email())) throw new RequestException("FORBIDDEN");
                boolean isAdmin = chat.isGroupAdminOrOwner(groupId, actor.email());
                String sql = isAdmin
                    ? "DELETE FROM messages WHERE msg_id = ? AND recipient_email = ?"
                    : "DELETE FROM messages WHERE msg_id = ? AND recipient_email = ? AND LOWER(sender_email) = ?";
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setString(1, msgId);
                    ps.setString(2, "group:" + groupId);
                    if (!isAdmin) ps.setString(3, actor.email());
                    deleted = ps.executeUpdate();
                }
                if (deleted > 0) {
                    chat.broadcastToGroup(groupId, actor.email(), "MSG_DELETED|group:" + groupId + "|" + msgId + "|false");
                }
                sendOk(socket, requestId, "OK");
                return;
            } else {
                try (PreparedStatement ps = conn.prepareStatement("""
                    DELETE FROM messages
                    WHERE msg_id = ? AND (LOWER(sender_email) = ? OR LOWER(recipient_email) = ?)
                """)) {
                    ps.setString(1, msgId);
                    ps.setString(2, actor.email());
                    ps.setString(3, actor.email());
                    deleted = ps.executeUpdate();
                }
            }
        }
        if (deleted > 0 && !peer.isEmpty() && !isGroup) {
            chat.sendToUser(peer, "MSG_DELETED|" + actor.email() + "|" + msgId + "|" + isPrivate);
        }
        sendOk(socket, requestId, "OK");
    }

    private void handleEditMessage(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(7);
        String msgId = frame.decodedId(3, 64);
        String peer = frame.decodedEmail(4);
        String newBody = frame.decodedText(5, 32_768);
        boolean isPrivate = frame.boolVal(6);
        if (newBody.trim().isEmpty()) throw new RequestException("Message cannot be empty");

        boolean isGroup = peer.startsWith("group:");
        int updated;
        try (Connection conn = db.borrow()) {
            if (isPrivate) {
                try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE secret_messages SET body = ?, edited = TRUE
                    WHERE msg_id = ? AND LOWER(sender_email) = ?
                """)) {
                    ps.setString(1, newBody);
                    ps.setString(2, msgId);
                    ps.setString(3, actor.email());
                    updated = ps.executeUpdate();
                }
            } else {
                if (isGroup) {
                    String groupId = sanitizeId(peer.substring("group:".length()), 64);
                    if (!chat.isGroupMember(groupId, actor.email())) throw new RequestException("FORBIDDEN");
                }
                // Strict ownership: only the original sender can edit their own text message
                try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE messages SET body = ?, edited = TRUE
                    WHERE msg_id = ? AND LOWER(sender_email) = ? AND COALESCE(media_type, '') = ''
                """)) {
                    ps.setString(1, newBody);
                    ps.setString(2, msgId);
                    ps.setString(3, actor.email());
                    updated = ps.executeUpdate();
                }
            }
        }
        if (updated == 0) {
            throw new RequestException("You can only edit your own text messages.");
        }
        if (isGroup) {
            String groupId = sanitizeId(peer.substring("group:".length()), 64);
            chat.broadcastToGroup(groupId, actor.email(), "MSG_EDITED|group:" + groupId + "|" + msgId + "|" + encode(newBody) + "|false");
        } else if (!peer.isEmpty()) {
            chat.sendToUser(peer, "MSG_EDITED|" + actor.email() + "|" + msgId + "|" + encode(newBody) + "|" + isPrivate);
        }
        sendOk(socket, requestId, "OK");
    }

    // ==================== E2EE PUBLIC KEY DIRECTORY & SECRET CHAT SYNC ====================

    private void handleRegisterE2eeKey(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(4);
        String pubKeyB64 = frame.decodedText(3, 512).trim();
        if (pubKeyB64.isEmpty() || pubKeyB64.length() > 128) {
            throw new RequestException("Invalid E2EE public key.");
        }
        // Validate strict X25519 X.509 SPKI public key format before persisting
        try {
            byte[] rawKey = Base64.getDecoder().decode(pubKeyB64);
            if (rawKey.length != 44) throw new RequestException("Invalid E2EE public key.");
            KeyFactory.getInstance("X25519").generatePublic(new X509EncodedKeySpec(rawKey));
        } catch (RequestException re) {
            throw re;
        } catch (Exception ex) {
            throw new RequestException("Invalid E2EE public key.");
        }
        try (Connection conn = db.borrow();
             PreparedStatement ps = conn.prepareStatement("UPDATE users SET e2ee_public_key = ? WHERE id = ?")) {
            ps.setString(1, pubKeyB64);
            ps.setLong(2, actor.userId());
            ps.executeUpdate();
        }
        sendOk(socket, requestId, "OK");
    }

    private void handleGetE2eeKey(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(4);
        String target = frame.decodedEmail(3);
        if (target.isEmpty()) throw new RequestException("Invalid target.");

        if (target.startsWith("group:")) {
            String groupId = sanitizeId(target.substring("group:".length()), 64);
            if (!chat.isGroupMember(groupId, actor.email())) throw new RequestException("FORBIDDEN");
            StringBuilder out = new StringBuilder();
            try (Connection conn = db.borrow();
                 PreparedStatement ps = conn.prepareStatement("""
                     SELECT LOWER(u.email) AS email, COALESCE(u.e2ee_public_key, '') AS pub_key
                     FROM group_members gm
                     JOIN users u ON LOWER(u.email) = LOWER(gm.member_email)
                     WHERE gm.group_id = ? AND COALESCE(u.e2ee_public_key, '') <> ''
                 """)) {
                ps.setString(1, groupId);
                ResultSet rs = ps.executeQuery();
                while (rs.next()) {
                    if (out.length() > 0) out.append(";");
                    out.append(encode(rs.getString("email"))).append(",").append(encode(rs.getString("pub_key")));
                }
            }
            sendOk(socket, requestId, out.toString());
            return;
        }

        // Prevent unprivileged key/email probing: only return peer key for self or authorized contacts/group peers
        if (!target.equals(actor.email()) && !chat.isAuthorizedPeerRelationship(actor.email(), target)) {
            sendOk(socket, requestId, "");
            return;
        }
        try (Connection conn = db.borrow();
             PreparedStatement ps = conn.prepareStatement("SELECT COALESCE(e2ee_public_key, '') FROM users WHERE LOWER(email) = ?")) {
            ps.setString(1, target);
            ResultSet rs = ps.executeQuery();
            String key = rs.next() ? rs.getString(1) : "";
            sendOk(socket, requestId, encode(key));
        }
    }

    private void handleGetSecretChatState(WebSocket socket, String requestId, Frame frame) throws Exception {
        Principal actor = chat.requirePrincipal(socket);
        frame.requireFields(4);
        String peer = frame.decodedEmail(3);
        if (peer.isEmpty() || peer.startsWith("group:")) {
            sendOk(socket, requestId, "false|300");
            return;
        }
        boolean active = chat.isSecretChatActive(actor.email(), peer);
        int effectiveTtl = chat.effectiveSecretTtl(actor.email(), peer);
        sendOk(socket, requestId, active + "|" + effectiveTtl);
    }
}
