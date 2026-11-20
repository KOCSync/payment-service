package com.influencer.payment.core.domain.util;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;

/**
 * Chữ ký PayOS = HMAC-SHA256 (hex) với checksum key, trên chuỗi
 * {@code key1=value1&key2=value2...}: key sắp xếp theo alphabet, value null → chuỗi rỗng.
 * <ul>
 *   <li>Tạo link: 5 field amount, cancelUrl, description, orderCode, returnUrl.</li>
 *   <li>Webhook: mọi field trong {@code data}.</li>
 * </ul>
 */
public final class PayosSignature {

    private PayosSignature() {
    }

    public static String dataString(Map<String, String> fields) {
        StringJoiner joiner = new StringJoiner("&");
        new TreeMap<>(fields).forEach((k, v) -> joiner.add(k + "=" + (v == null ? "" : v)));
        return joiner.toString();
    }

    public static String sign(Map<String, String> fields, String checksumKey) {
        return hmacSha256Hex(dataString(fields), checksumKey);
    }

    /** So sánh constant-time, không phân biệt hoa thường. */
    public static boolean verify(Map<String, String> fields, String signature, String checksumKey) {
        if (signature == null || signature.isBlank()) {
            return false;
        }
        byte[] expected = sign(fields, checksumKey).getBytes(StandardCharsets.US_ASCII);
        byte[] actual = signature.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, actual);
    }

    public static String hmacSha256Hex(String data, String key) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 không khả dụng", e);
        }
    }
}
