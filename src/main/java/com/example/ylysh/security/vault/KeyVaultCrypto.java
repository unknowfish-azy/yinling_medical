package com.example.ylysh.security.vault;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 密钥加解密：AES-256-GCM，两级密钥（KEK 包裹 DEK，DEK 包裹业务密钥）。
 * <p>
 * 落库格式统一为 Base64(IV(12B) || 密文 || Tag(16B))，任何环节不产生明文。
 * 删除凭证时清空 dekCipher 即等同于不可解。
 */
public class KeyVaultCrypto {

    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final int DEK_LENGTH = 32;
    private static final int KEK_LENGTH = 32;

    private final byte[] kek;
    private final SecureRandom random = new SecureRandom();

    public KeyVaultCrypto(String kekBase64) {
        if (kekBase64 == null || kekBase64.isBlank()) {
            throw new IllegalStateException(
                    "security.key-vault.kek 未配置：密钥中台需要 32 字节 Base64 主密钥（环境变量 KEY_VAULT_KEK）");
        }
        byte[] decoded = Base64.getDecoder().decode(kekBase64.trim());
        if (decoded.length != KEK_LENGTH) {
            throw new IllegalStateException("security.key-vault.kek 必须解码为 32 字节（AES-256）");
        }
        this.kek = decoded;
    }

    /**
     * 生成新 DEK 并加密业务密钥，返回需要落库的两段密文。
     */
    public CipherPair encrypt(String plaintext) {
        byte[] dek = new byte[DEK_LENGTH];
        random.nextBytes(dek);
        String secretCipher = encryptWith(dek, plaintext.getBytes(StandardCharsets.UTF_8));
        String dekCipher = encryptWith(kek, dek);
        Arrays.fill(dek, (byte) 0);
        return new CipherPair(dekCipher, secretCipher);
    }

    /**
     * 先解出 DEK，再解出业务密钥；任一环节失败即抛异常。
     */
    public String decrypt(String dekCipher, String secretCipher) {
        byte[] dek = decryptWith(kek, dekCipher);
        try {
            return new String(decryptWith(dek, secretCipher), StandardCharsets.UTF_8);
        } finally {
            Arrays.fill(dek, (byte) 0);
        }
    }

    /**
     * 掩码：保留前 7 位与后 2 位，其余打码；过短时整体打码。
     */
    public String mask(String secret) {
        if (secret == null || secret.isEmpty()) {
            return "";
        }
        if (secret.length() <= 9) {
            return "****";
        }
        return secret.substring(0, 7) + "****" + secret.substring(secret.length() - 2);
    }

    private String encryptWith(byte[] key, byte[] plain) {
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] cipherText = cipher.doFinal(plain);
            byte[] packed = new byte[IV_LENGTH + cipherText.length];
            System.arraycopy(iv, 0, packed, 0, IV_LENGTH);
            System.arraycopy(cipherText, 0, packed, IV_LENGTH, cipherText.length);
            return Base64.getEncoder().encodeToString(packed);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("密钥加密失败", e);
        }
    }

    private byte[] decryptWith(byte[] key, String packedBase64) {
        try {
            byte[] packed = Base64.getDecoder().decode(packedBase64);
            if (packed.length <= IV_LENGTH) {
                throw new IllegalArgumentException("密文长度不足");
            }
            byte[] iv = Arrays.copyOfRange(packed, 0, IV_LENGTH);
            byte[] cipherText = Arrays.copyOfRange(packed, IV_LENGTH, packed.length);
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            return cipher.doFinal(cipherText);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("密钥解密失败（密文或 KEK 不匹配）", e);
        }
    }

    /**
     * 两段密文：被 KEK 包裹的 DEK、被 DEK 包裹的业务密钥。
     */
    public record CipherPair(String dekCipher, String secretCipher) {
    }
}
