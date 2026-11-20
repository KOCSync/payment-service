package com.influencer.payment.core.application.port.in;

import java.util.List;
import java.util.UUID;

/**
 * @param sourceType     loại đối tượng được chi (vd CAMPAIGN_TASK), cùng sourceId → không cho chi lần 2
 * @param recipientKocId KOC nhận tiền (tuỳ chọn, để tra cứu)
 */
public record CreatePayoutCommand(long amount, String description, String toBin, String toAccountNumber,
                                  List<String> category, String sourceType, String sourceId,
                                  UUID recipientKocId) {
}
