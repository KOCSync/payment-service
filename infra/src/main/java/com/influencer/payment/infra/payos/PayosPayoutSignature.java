package com.influencer.payment.infra.payos;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.influencer.payment.core.domain.util.PayosSignature;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.StringJoiner;

/**
 * Chữ ký kênh chi PayOS (header {@code x-signature}), KHÁC chữ ký payment-requests.
 * Theo SDK chính thức payos-lib-node {@code createSignature} (encodeUri = true, sortArrays = false):
 * <ol>
 *   <li>Sắp key theo alphabet, đệ quy vào object con (cả object nằm trong mảng); thứ tự phần tử mảng giữ nguyên.</li>
 *   <li>Giá trị mảng / object → JSON thu gọn ({@code JSON.stringify}); null → "".</li>
 *   <li>{@code encodeURIComponent(key)=encodeURIComponent(value)} nối bằng "&".</li>
 *   <li>HMAC-SHA256 hex với checksum key của kênh chi.</li>
 * </ol>
 * Request: ký toàn bộ body. Response: ký object {@code data}.
 */
public final class PayosPayoutSignature {

    private PayosPayoutSignature() {
    }

    public static String sign(JsonNode object, String checksumKey, ObjectMapper mapper) {
        return PayosSignature.hmacSha256Hex(canonical(object, mapper), checksumKey);
    }

    public static boolean verify(JsonNode object, String signature, String checksumKey, ObjectMapper mapper) {
        if (signature == null || signature.isBlank()) {
            return false;
        }
        String expected = sign(object, checksumKey, mapper);
        return java.security.MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII),
                signature.toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
    }

    static String canonical(JsonNode object, ObjectMapper mapper) {
        JsonNode sorted = deepSort(object, mapper);
        StringJoiner out = new StringJoiner("&");
        Iterator<String> names = sorted.fieldNames();
        while (names.hasNext()) {
            String key = names.next();
            JsonNode value = sorted.get(key);
            String text;
            if (value == null || value.isNull() || value.isMissingNode()) {
                text = "";
            } else if (value.isContainerNode()) {
                text = toJson(value, mapper);
            } else {
                text = value.asText();
            }
            out.add(encodeUriComponent(key) + "=" + encodeUriComponent(text));
        }
        return out.toString();
    }

    private static JsonNode deepSort(JsonNode node, ObjectMapper mapper) {
        if (node.isObject()) {
            List<String> keys = new ArrayList<>();
            node.fieldNames().forEachRemaining(keys::add);
            keys.sort(null); // JS Array.sort mặc định: so theo UTF-16 code unit, giống String.compareTo
            ObjectNode sorted = mapper.createObjectNode();
            for (String k : keys) {
                sorted.set(k, deepSort(node.get(k), mapper));
            }
            return sorted;
        }
        if (node.isArray()) {
            ArrayNode arr = mapper.createArrayNode();
            node.forEach(item -> arr.add(item.isObject() ? deepSort(item, mapper) : item));
            return arr;
        }
        return node;
    }

    private static String toJson(JsonNode node, ObjectMapper mapper) {
        try {
            return mapper.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** = JS encodeURIComponent: giữ nguyên A-Z a-z 0-9 - _ . ! ~ * ' ( ). */
    static String encodeUriComponent(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("%21", "!")
                .replace("%27", "'")
                .replace("%28", "(")
                .replace("%29", ")")
                .replace("%7E", "~");
    }
}
