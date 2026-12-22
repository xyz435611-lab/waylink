package chatapp;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;

/**
 * Strict End-to-End Encryption (E2EE) engine for Waylink media transfers.
 * Uses X25519 ephemeral-static ECDH + HKDF-SHA256 + AES-256-GCM (128-bit auth tag).
 *
 * Wire envelope formats:
 * - Single recipient (1-to-1):
 *   "WLE2" (4B) | ephPubLen (2B) | ephPubX509 | salt (16B) | iv (12B) | aesGcmCiphertext+Tag
 * - Multi-recipient (Group):
 *   "WLG2" (4B) | recipientCount (2B) | [ emailLen (2B) | emailUtf8 | wrappedCekLen (2B) | WLE2(CEK) ]*
 *   | iv (12B) | aesGcmCiphertext+Tag(fileBytes, CEK)
 *
 * The server and PostgreSQL database only ever receive/store E2EE ciphertext envelopes.
 */
public final class E2eeCrypto {

    public static final byte[] MAGIC_DIRECT = "WLE2".getBytes(StandardCharsets.US_ASCII);
    public static final byte[] MAGIC_GROUP = "WLG2".getBytes(StandardCharsets.US_ASCII);
    private static final int GCM_IV_LEN = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final int SALT_LEN = 16;
    private static final SecureRandom RNG = new SecureRandom();
    private static final Path KEY_DIR = Path.of(System.getProperty("user.home", "."), ".waylink");

    private static volatile String activeUserEmail = "";
    private static volatile KeyPair activeKeyPair = null;

    private E2eeCrypto() {}

    /** Initializes or loads the persistent X25519 identity keypair for the logged-in user (DPAPI-protected on Windows). */
    public static synchronized String initializeForUser(String email) throws Exception {
        String norm = normalizeEmail(email);
        if (norm.equals(activeUserEmail) && activeKeyPair != null) {
            return getPublicKeyBase64();
        }
        Files.createDirectories(KEY_DIR);
        SessionStore.restrictPathOwnerOnly(KEY_DIR);

        String safe = norm.replaceAll("[^a-zA-Z0-9._-]", "_");
        Path privFile = KEY_DIR.resolve("e2ee_" + safe + ".priv");
        Path pubFile = KEY_DIR.resolve("e2ee_" + safe + ".pub");

        KeyPair loaded = tryLoadKeyPair(privFile, pubFile);
        if (loaded == null) {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("X25519");
            loaded = kpg.generateKeyPair();
            byte[] privPkcs8 = loaded.getPrivate().getEncoded();
            byte[] pubSpki = loaded.getPublic().getEncoded();
            byte[] wrappedPriv = SessionStore.protectKeyMaterial(privPkcs8);
            Files.write(privFile, wrappedPriv);
            Files.write(pubFile, pubSpki);
            SessionStore.restrictPathOwnerOnly(privFile);
            SessionStore.restrictPathOwnerOnly(pubFile);
        }
        activeUserEmail = norm;
        activeKeyPair = loaded;
        return Base64.getEncoder().encodeToString(loaded.getPublic().getEncoded());
    }

    public static String getPublicKeyBase64() {
        KeyPair kp = activeKeyPair;
        if (kp == null) return "";
        return Base64.getEncoder().encodeToString(kp.getPublic().getEncoded());
    }

    public static PrivateKey getActivePrivateKey() {
        KeyPair kp = activeKeyPair;
        return kp != null ? kp.getPrivate() : null;
    }

    public static boolean hasE2eeEnvelopeMagic(byte[] data) {
        if (data == null || data.length < 4) return false;
        boolean direct = data[0] == MAGIC_DIRECT[0] && data[1] == MAGIC_DIRECT[1]
            && data[2] == MAGIC_DIRECT[2] && data[3] == MAGIC_DIRECT[3];
        boolean group = data[0] == MAGIC_GROUP[0] && data[1] == MAGIC_GROUP[1]
            && data[2] == MAGIC_GROUP[2] && data[3] == MAGIC_GROUP[3];
        return direct || group;
    }

    /** Encrypts plaintext bytes for a single recipient using ephemeral X25519 + HKDF-SHA256 + AES-256-GCM. */
    public static byte[] encryptDirect(byte[] plaintext, String recipientPubKeyB64,
                                       String senderEmail, String recipientEmail, String fileName) throws Exception {
        if (plaintext == null) throw new IllegalArgumentException("Plaintext required");
        if (recipientPubKeyB64 == null || recipientPubKeyB64.isBlank()) {
            throw new IllegalStateException("Recipient E2EE public key is not available.");
        }
        PublicKey recipientPub = decodePublicKey(recipientPubKeyB64);
        byte[] aad = buildAad(senderEmail, recipientEmail, fileName);
        return encryptDirectInternal(plaintext, recipientPub, aad);
    }

    /** Decrypts a WLE2 direct envelope using the recipient's X25519 private key. */
    public static byte[] decryptDirect(byte[] envelope, PrivateKey myPrivateKey,
                                       String senderEmail, String recipientEmail, String fileName) throws Exception {
        if (myPrivateKey == null) throw new IllegalStateException("E2EE private key not initialized.");
        byte[] aad = buildAad(senderEmail, recipientEmail, fileName);
        return decryptDirectInternal(envelope, myPrivateKey, aad);
    }

    /** Encrypts plaintext bytes for a group by wrapping a random 256-bit CEK for each member's X25519 public key. */
    public static byte[] encryptGroup(byte[] plaintext, Map<String, String> memberPubKeys,
                                      String senderEmail, String groupKey, String fileName) throws Exception {
        if (plaintext == null) throw new IllegalArgumentException("Plaintext required");
        if (memberPubKeys == null || memberPubKeys.isEmpty()) {
            throw new IllegalStateException("No group member E2EE public keys available.");
        }
        byte[] cek = new byte[32];
        RNG.nextBytes(cek);
        byte[] iv = new byte[GCM_IV_LEN];
        RNG.nextBytes(iv);

        byte[] contentAad = buildAad(senderEmail, groupKey, fileName);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
        cipher.updateAAD(contentAad);
        byte[] ciphertext = cipher.doFinal(plaintext);

        List<Map.Entry<String, byte[]>> wrappedEntries = new ArrayList<>();
        for (Map.Entry<String, String> entry : memberPubKeys.entrySet()) {
            String member = normalizeEmail(entry.getKey());
            String pubB64 = entry.getValue();
            if (member.isEmpty() || pubB64 == null || pubB64.isBlank()) continue;
            try {
                PublicKey pub = decodePublicKey(pubB64);
                byte[] wrapped = encryptDirectInternal(cek, pub, ("cek|" + member + "|" + groupKey).getBytes(StandardCharsets.UTF_8));
                wrappedEntries.add(Map.entry(member, wrapped));
            } catch (Exception ignored) {}
        }
        Arrays.fill(cek, (byte) 0);
        if (wrappedEntries.isEmpty()) {
            throw new IllegalStateException("No valid group member E2EE keys found.");
        }

        ByteArrayOutputStream bos = new ByteArrayOutputStream(ciphertext.length + wrappedEntries.size() * 160 + 64);
        DataOutputStream dos = new DataOutputStream(bos);
        dos.write(MAGIC_GROUP);
        dos.writeShort(wrappedEntries.size());
        for (Map.Entry<String, byte[]> e : wrappedEntries) {
            byte[] emailBytes = e.getKey().getBytes(StandardCharsets.UTF_8);
            dos.writeShort(emailBytes.length);
            dos.write(emailBytes);
            dos.writeShort(e.getValue().length);
            dos.write(e.getValue());
        }
        dos.write(iv);
        dos.write(ciphertext);
        dos.flush();
        return bos.toByteArray();
    }

    /** Decrypts either a WLE2 direct envelope or a WLG2 group envelope for the active user. */
    public static byte[] decryptEnvelope(byte[] envelope, PrivateKey myPrivateKey,
                                         String senderEmail, String chatKey, String myEmail, String fileName) throws Exception {
        if (envelope == null || envelope.length < 36) {
            throw new SecurityException("Invalid E2EE envelope.");
        }
        if (envelope[0] == MAGIC_DIRECT[0] && envelope[1] == MAGIC_DIRECT[1]
            && envelope[2] == MAGIC_DIRECT[2] && envelope[3] == MAGIC_DIRECT[3]) {
            return decryptDirect(envelope, myPrivateKey, senderEmail, myEmail, fileName);
        }
        if (envelope[0] == MAGIC_GROUP[0] && envelope[1] == MAGIC_GROUP[1]
            && envelope[2] == MAGIC_GROUP[2] && envelope[3] == MAGIC_GROUP[3]) {
            return decryptGroup(envelope, myPrivateKey, senderEmail, chatKey, myEmail, fileName);
        }
        throw new SecurityException("Unencrypted or unsupported media payload rejected.");
    }

    private static byte[] decryptGroup(byte[] envelope, PrivateKey myPrivateKey,
                                       String senderEmail, String groupKey, String myEmail, String fileName) throws Exception {
        if (myPrivateKey == null) throw new IllegalStateException("E2EE private key not initialized.");
        String normMe = normalizeEmail(myEmail);
        DataInputStream dis = new DataInputStream(new ByteArrayInputStream(envelope));
        byte[] magic = dis.readNBytes(4);
        if (!Arrays.equals(magic, MAGIC_GROUP)) throw new SecurityException("Invalid WLG2 magic.");
        int count = dis.readUnsignedShort();
        if (count <= 0 || count > 256) throw new SecurityException("Invalid WLG2 recipient count.");

        byte[] myWrappedCek = null;
        for (int i = 0; i < count; i++) {
            int emailLen = dis.readUnsignedShort();
            if (emailLen <= 0 || emailLen > 512) throw new SecurityException("Invalid WLG2 email entry.");
            String email = new String(dis.readNBytes(emailLen), StandardCharsets.UTF_8);
            int wrappedLen = dis.readUnsignedShort();
            if (wrappedLen <= 0 || wrappedLen > 4096) throw new SecurityException("Invalid WLG2 key entry.");
            byte[] wrapped = dis.readNBytes(wrappedLen);
            if (normMe.equals(normalizeEmail(email))) {
                myWrappedCek = wrapped;
            }
        }
        if (myWrappedCek == null) {
            throw new SecurityException("No E2EE key slot for this recipient.");
        }
        byte[] iv = dis.readNBytes(GCM_IV_LEN);
        byte[] ciphertext = dis.readAllBytes();
        if (iv.length != GCM_IV_LEN || ciphertext.length < 16) {
            throw new SecurityException("Truncated WLG2 ciphertext.");
        }

        byte[] cek = decryptDirectInternal(myWrappedCek, myPrivateKey, ("cek|" + normMe + "|" + normalizeEmail(groupKey)).getBytes(StandardCharsets.UTF_8));
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
            cipher.updateAAD(buildAad(senderEmail, groupKey, fileName));
            return cipher.doFinal(ciphertext);
        } finally {
            Arrays.fill(cek, (byte) 0);
        }
    }

    private static byte[] encryptDirectInternal(byte[] plaintext, PublicKey recipientPub, byte[] aad) throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("X25519");
        KeyPair eph = kpg.generateKeyPair();

        KeyAgreement ka = KeyAgreement.getInstance("X25519");
        ka.init(eph.getPrivate());
        ka.doPhase(recipientPub, true);
        byte[] sharedSecret = ka.generateSecret();

        byte[] salt = new byte[SALT_LEN];
        byte[] iv = new byte[GCM_IV_LEN];
        RNG.nextBytes(salt);
        RNG.nextBytes(iv);

        byte[] aesKey = hkdfSha256(sharedSecret, salt, aad, 32);
        Arrays.fill(sharedSecret, (byte) 0);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
            cipher.updateAAD(aad);
            byte[] ciphertext = cipher.doFinal(plaintext);

            byte[] ephPubBytes = eph.getPublic().getEncoded();
            ByteArrayOutputStream bos = new ByteArrayOutputStream(4 + 2 + ephPubBytes.length + SALT_LEN + GCM_IV_LEN + ciphertext.length);
            DataOutputStream dos = new DataOutputStream(bos);
            dos.write(MAGIC_DIRECT);
            dos.writeShort(ephPubBytes.length);
            dos.write(ephPubBytes);
            dos.write(salt);
            dos.write(iv);
            dos.write(ciphertext);
            dos.flush();
            return bos.toByteArray();
        } finally {
            Arrays.fill(aesKey, (byte) 0);
        }
    }

    private static byte[] decryptDirectInternal(byte[] envelope, PrivateKey myPrivateKey, byte[] aad) throws Exception {
        DataInputStream dis = new DataInputStream(new ByteArrayInputStream(envelope));
        byte[] magic = dis.readNBytes(4);
        if (!Arrays.equals(magic, MAGIC_DIRECT)) throw new SecurityException("Invalid WLE2 magic.");
        int ephPubLen = dis.readUnsignedShort();
        if (ephPubLen <= 0 || ephPubLen > 256) throw new SecurityException("Invalid X25519 key length.");
        byte[] ephPubBytes = dis.readNBytes(ephPubLen);
        byte[] salt = dis.readNBytes(SALT_LEN);
        byte[] iv = dis.readNBytes(GCM_IV_LEN);
        byte[] ciphertext = dis.readAllBytes();
        if (ephPubBytes.length != ephPubLen || salt.length != SALT_LEN || iv.length != GCM_IV_LEN || ciphertext.length < 16) {
            throw new SecurityException("Truncated WLE2 envelope.");
        }

        PublicKey ephPub = KeyFactory.getInstance("X25519").generatePublic(new X509EncodedKeySpec(ephPubBytes));
        KeyAgreement ka = KeyAgreement.getInstance("X25519");
        ka.init(myPrivateKey);
        ka.doPhase(ephPub, true);
        byte[] sharedSecret = ka.generateSecret();

        byte[] aesKey = hkdfSha256(sharedSecret, salt, aad, 32);
        Arrays.fill(sharedSecret, (byte) 0);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
            cipher.updateAAD(aad);
            return cipher.doFinal(ciphertext);
        } finally {
            Arrays.fill(aesKey, (byte) 0);
        }
    }

    /** RFC 5869 HKDF-SHA256 (Extract + Expand). */
    private static byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int outLen) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(salt, "HmacSHA256"));
        byte[] prk = mac.doFinal(ikm);

        byte[] out = new byte[outLen];
        byte[] prev = new byte[0];
        int offset = 0;
        byte counter = 1;
        while (offset < outLen) {
            mac.init(new SecretKeySpec(prk, "HmacSHA256"));
            mac.update(prev);
            mac.update(info);
            mac.update(counter++);
            prev = mac.doFinal();
            int take = Math.min(prev.length, outLen - offset);
            System.arraycopy(prev, 0, out, offset, take);
            offset += take;
        }
        Arrays.fill(prk, (byte) 0);
        return out;
    }

    private static byte[] buildAad(String senderEmail, String targetKey, String fileName) {
        String s = "waylink-e2ee-v1|" + normalizeEmail(senderEmail) + "|" + normalizeEmail(targetKey) + "|"
            + (fileName == null ? "" : fileName.trim());
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static PublicKey decodePublicKey(String pubB64) throws Exception {
        byte[] raw = Base64.getDecoder().decode(pubB64.trim());
        return KeyFactory.getInstance("X25519").generatePublic(new X509EncodedKeySpec(raw));
    }

    private static KeyPair tryLoadKeyPair(Path privFile, Path pubFile) {
        try {
            if (!Files.exists(privFile) || !Files.exists(pubFile)) return null;
            byte[] rawPriv = SessionStore.unprotectKeyMaterial(Files.readAllBytes(privFile));
            if (rawPriv == null || rawPriv.length == 0) return null;
            byte[] rawPub = Files.readAllBytes(pubFile);
            KeyFactory kf = KeyFactory.getInstance("X25519");
            PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(rawPriv));
            PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(rawPub));
            return new KeyPair(pub, priv);
        } catch (Exception e) {
            return null;
        }
    }

    private static String normalizeEmail(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }
}
