package io.github.xiaowuiot.wusim.core.update;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 更新包签名：Ed25519。
 * <p>
 * 签的不是整个文件，而是 {@code wusim-update:组件名:版本:SHA-256} 这一串，组件名和版本一起签进去，
 * 拿别的组件或旧版本的包冒充也过不了。公钥编进内核（资源文件 update-public-key.txt），私钥只在发布机上。
 */
public final class UpdateSignature {

    private UpdateSignature() {
    }

    static String message(String name, String version, String sha256) {
        return "wusim-update:" + name + ":" + version + ":" + sha256.toLowerCase();
    }

    public static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sign(PrivateKey key, String name, String version, String sha256) throws GeneralSecurityException {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(key);
        s.update(message(name, version, sha256).getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(s.sign());
    }

    public static boolean verify(PublicKey key, String name, String version, String sha256, String sig) {
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(key);
            s.update(message(name, version, sha256).getBytes(StandardCharsets.UTF_8));
            return s.verify(Base64.getDecoder().decode(sig));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    public static KeyPair generate() throws GeneralSecurityException {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    public static PublicKey publicKey(String base64) throws GeneralSecurityException {
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64.trim())));
    }

    public static PrivateKey privateKey(String base64) throws GeneralSecurityException {
        return KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64.trim())));
    }

    /** 内核自带的公钥；没有就返回 null（这样的构建不能自动更新） */
    public static PublicKey bundledKey() {
        try (InputStream in = UpdateSignature.class.getResourceAsStream("/update-public-key.txt")) {
            if (in == null) {
                return null;
            }
            String s = new String(in.readAllBytes(), StandardCharsets.US_ASCII).trim();
            return s.isEmpty() ? null : publicKey(s);
        } catch (Exception e) {
            return null;
        }
    }
}
