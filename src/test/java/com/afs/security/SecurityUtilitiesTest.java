package com.afs.security;

import com.afs.service.PasswordService;
import com.afs.utils.AppUtils;
import com.afs.utils.Coder;
import com.afs.utils.LogSanitizer;
import java.nio.charset.StandardCharsets;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecurityUtilitiesTest {
    @Test
    void logSanitizerNeutralizesLineBreaksAndControlCharacters() {
        assertThat(LogSanitizer.sanitize("line1\r\nline2\u0000tail"))
                .isEqualTo("line1__line2_tail");
    }

    @Test
    void ruleExpressionIsWhitelistedAndCannotCallTypesOrMethods() {
        assertThat(AppUtils.parseExpression("AD_SPEND >= 80 && ROI < 0.85",
                Map.of("AD_SPEND", 90, "ROI", 0.8))).isTrue();
        assertThatThrownBy(() -> AppUtils.parseExpression(
                "T(java.lang.Runtime).getRuntime().exec('id')", Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AppUtils.parseExpression("#ROI.getClass().getName()",
                Map.of("ROI", 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rsaDefaultsTo2048BitsAndRejectsWeakSizes() throws Exception {
        String[] keys = Coder.rsaKeyBase64();
        var publicKey = (RSAPublicKey) java.security.KeyFactory.getInstance("RSA")
                .generatePublic(new java.security.spec.X509EncodedKeySpec(Base64.getDecoder().decode(keys[0])));
        assertThat(publicKey.getModulus().bitLength()).isEqualTo(2048);
        assertThatThrownBy(() -> Coder.rsaKeyBase64(1024))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aesUsesAuthenticatedEncryptionAndRejectsTampering() {
        byte[] key = Coder.aesKey().getBytes(StandardCharsets.UTF_8);
        byte[] iv = Coder.aesIv().getBytes(StandardCharsets.UTF_8);
        byte[] encrypted = Coder.from("sensitive-payload").aesEncrypt(key, iv).asBytes();
        assertThat(Coder.from(encrypted).aesDecrypt(key, iv).asString()).isEqualTo("sensitive-payload");

        encrypted[0] ^= 1;
        assertThatThrownBy(() -> Coder.from(encrypted).aesDecrypt(key, iv))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void passwordsAreBcryptHashedAndVerified() {
        PasswordService passwords = new PasswordService();
        String hash = passwords.encode("correct-horse-battery");
        assertThat(hash).startsWith("$2a$").isNotEqualTo("correct-horse-battery");
        assertThat(passwords.matches("correct-horse-battery", hash)).isTrue();
        assertThat(passwords.matches("wrong-password", hash)).isFalse();
        assertThat(passwords.needsUpgrade(hash)).isFalse();
    }
}
