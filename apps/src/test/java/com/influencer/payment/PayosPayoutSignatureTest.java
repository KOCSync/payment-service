package com.influencer.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencer.payment.infra.payos.PayosPayoutSignature;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Vector sinh bằng đúng thuật toán createSignature của SDK payos-lib-node (Node 22):
 * deepSortObj + JSON.stringify mảng/object + encodeURIComponent key/value + HMAC-SHA256 hex.
 */
class PayosPayoutSignatureTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String KEY = "test-payout-checksum-key";

    @Test
    void requestBodyMatchesSdk() throws Exception {
        JsonNode body = JSON.readTree("""
                {"referenceId":"po_8f1c2a4e","amount":150000,"description":"Chi tra KOC (T11) ~ok!",
                 "toBin":"970415","toAccountNumber":"0123456789","category":["koc_payout"]}""");
        assertThat(PayosPayoutSignature.sign(body, KEY, JSON))
                .isEqualTo("a04e985fb10b855d53ce3408674df25745ba49f04922baaf684a898f9f24c63c");
    }

    @Test
    void responseDataWithNestedArrayAndNullsMatchesSdk() throws Exception {
        JsonNode data = JSON.readTree("""
                {"id":"batch_1","referenceId":"po_8f1c2a4e","category":["koc_payout"],"approvalState":"PROCESSING",
                 "createdAt":"2026-11-20T10:00:00+07:00",
                 "transactions":[{"id":"tx_1","referenceId":"po_8f1c2a4e","amount":150000,"description":"Chi tra KOC",
                   "toBin":"970415","toAccountNumber":"0123456789","toAccountName":"NGUYEN VAN A","reference":null,
                   "transactionDatetime":null,"errorMessage":null,"errorCode":null,"state":"PROCESSING"}]}""");
        String sig = "779480090bc8fe08f3924c4868aac78ae787ab4dfa7a347e0310a051aaf8b804";
        assertThat(PayosPayoutSignature.sign(data, KEY, JSON)).isEqualTo(sig);
        assertThat(PayosPayoutSignature.verify(data, sig.toUpperCase(), KEY, JSON)).isTrue();
        assertThat(PayosPayoutSignature.verify(data, sig, "other-key", JSON)).isFalse();
        assertThat(PayosPayoutSignature.verify(data, null, KEY, JSON)).isFalse();
    }
}
