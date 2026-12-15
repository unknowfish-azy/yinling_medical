package com.example.ylysh.security.vault;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 密钥加解密测试：密文不泄露明文、KEK 不匹配即失败、掩码可展示不可还原。
 */
class KeyVaultCryptoTest {

    /** 测试专用假密钥，禁止在测试中使用真实凭证 */
    private static final String SECRET = "sk-unittest-0000000000000000";
    private static final String KEK = base64Key(32);
    private static final String OTHER_KEK = base64Key(31);

    @Test
    @DisplayName("加密再解密可还原，且密文中不含明文")
    void roundTripAndNoPlaintextLeak() {
        KeyVaultCrypto crypto = new KeyVaultCrypto(KEK);
        KeyVaultCrypto.CipherPair pair = crypto.encrypt(SECRET);

        assertThat(pair.secretCipher()).isNotBlank().doesNotContain(SECRET);
        assertThat(pair.dekCipher()).isNotBlank().doesNotContain(SECRET);
        assertThat(crypto.decrypt(pair.dekCipher(), pair.secretCipher())).isEqualTo(SECRET);
    }

    @Test
    @DisplayName("每次加密使用独立 DEK，同一明文两次密文不同")
    void differentDekPerEncryption() {
        KeyVaultCrypto crypto = new KeyVaultCrypto(KEK);
        KeyVaultCrypto.CipherPair first = crypto.encrypt(SECRET);
        KeyVaultCrypto.CipherPair second = crypto.encrypt(SECRET);

        assertThat(first.dekCipher()).isNotEqualTo(second.dekCipher());
        assertThat(first.secretCipher()).isNotEqualTo(second.secretCipher());
    }

    @Test
    @DisplayName("KEK 不匹配时解密失败，无法用别的主密钥还原")
    void wrongKekCannotDecrypt() {
        KeyVaultCrypto encryptor = new KeyVaultCrypto(KEK);
        KeyVaultCrypto.CipherPair pair = encryptor.encrypt(SECRET);

        KeyVaultCrypto decryptor = new KeyVaultCrypto(base64KeyFilled(32, 1));
        assertThatThrownBy(() -> decryptor.decrypt(pair.dekCipher(), pair.secretCipher()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("密文被篡改：GCM 校验失败，解密抛异常")
    void tamperedCipherCannotDecrypt() {
        KeyVaultCrypto crypto = new KeyVaultCrypto(KEK);
        KeyVaultCrypto.CipherPair pair = crypto.encrypt(SECRET);
        byte[] raw = Base64.getDecoder().decode(pair.secretCipher());
        raw[raw.length - 1] ^= 0x01;
        String tampered = Base64.getEncoder().encodeToString(raw);

        assertThatThrownBy(() -> crypto.decrypt(pair.dekCipher(), tampered))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("掩码保留首尾，长度不足以掩码时整体打码")
    void maskKeepsPrefixAndSuffix() {
        KeyVaultCrypto crypto = new KeyVaultCrypto(KEK);

        assertThat(crypto.mask(SECRET)).isEqualTo("sk-u****00");
        assertThat(crypto.mask("sk-12")).isEqualTo("****");
        assertThat(crypto.mask(null)).isEmpty();
    }

    @Test
    @DisplayName("KEK 轮换：上一代 KEK 仍可解密历史 DEK，加密仍用当前 KEK")
    void previousKekCanDecryptHistoricalDek() {
        KeyVaultCrypto oldCrypto = new KeyVaultCrypto(KEK);
        KeyVaultCrypto.CipherPair pair = oldCrypto.encrypt(SECRET);

        KeyVaultCrypto rotated = new KeyVaultCrypto(base64KeyFilled(32, 1), KEK);
        assertThat(rotated.decrypt(pair.dekCipher(), pair.secretCipher())).isEqualTo(SECRET);

        KeyVaultCrypto withoutPrevious = new KeyVaultCrypto(base64KeyFilled(32, 1));
        assertThatThrownBy(() -> withoutPrevious.decrypt(pair.dekCipher(), pair.secretCipher()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("KEK 缺失或长度不足时快速失败，不静默降级")
    void invalidKekRejected() {
        assertThatThrownBy(() -> new KeyVaultCrypto(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new KeyVaultCrypto("  ")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new KeyVaultCrypto(OTHER_KEK)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("密文格式非法（非 Base64 / 过短 / 缺失）：解密快速失败，不静默返回")
    void malformedCipherFailsFast() {
        KeyVaultCrypto crypto = new KeyVaultCrypto(KEK);
        KeyVaultCrypto.CipherPair pair = crypto.encrypt(SECRET);

        assertThatThrownBy(() -> crypto.decrypt(pair.dekCipher(), "not-base64"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> crypto.decrypt(pair.dekCipher(), "AAAA"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> crypto.decrypt("", pair.secretCipher()))
                .isInstanceOf(IllegalStateException.class);
    }

    private static String base64Key(int length) {
        return Base64.getEncoder().encodeToString(new byte[length]);
    }

    private static String base64KeyFilled(int length, int fill) {
        byte[] key = new byte[length];
        java.util.Arrays.fill(key, (byte) fill);
        return Base64.getEncoder().encodeToString(key);
    }
}
