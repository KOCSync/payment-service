package com.influencer.payment.core.domain.util;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PayosSignatureTest {

    @Test
    void hmacMatchesKnownVector() {
        // RFC / Wikipedia test vector cho HMAC-SHA256
        assertThat(PayosSignature.hmacSha256Hex("The quick brown fox jumps over the lazy dog", "key"))
                .isEqualTo("f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8");
    }

    @Test
    void dataStringSortsKeysAndBlanksNulls() {
        Map<String, String> fields = new HashMap<>();
        fields.put("returnUrl", "https://r");
        fields.put("amount", "2000");
        fields.put("orderCode", "123");
        fields.put("description", "VQRIO123");
        fields.put("cancelUrl", null);

        assertThat(PayosSignature.dataString(fields))
                .isEqualTo("amount=2000&cancelUrl=&description=VQRIO123&orderCode=123&returnUrl=https://r");
    }

    @Test
    void verifyIsCaseInsensitiveAndRejectsTampering() {
        Map<String, String> fields = Map.of("amount", "2000", "orderCode", "123");
        String sig = PayosSignature.sign(fields, "k");

        assertThat(PayosSignature.verify(fields, sig.toUpperCase(), "k")).isTrue();
        assertThat(PayosSignature.verify(Map.of("amount", "3000", "orderCode", "123"), sig, "k")).isFalse();
        assertThat(PayosSignature.verify(fields, null, "k")).isFalse();
    }
}
