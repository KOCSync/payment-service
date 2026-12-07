package com.influencer.payment.core.application.port.in;

import java.util.List;
import java.util.UUID;

/**
 * @param amount         số thực chuyển cho người nhận
 * @param sourceType     loại đối tượng được chi (vd CAMPAIGN_TASK), cùng sourceId → không cho chi lần 2
 * @param recipientKocId KOC nhận tiền (tuỳ chọn, để tra cứu)
 * @param platformFee    phí nền tảng giữ lại, không chuyển (0 nếu không có)
 */
public record CreatePayoutCommand(long amount, String description, String toBin, String toAccountNumber,
                                  List<String> category, String sourceType, String sourceId,
                                  UUID recipientKocId, long platformFee) {

    public CreatePayoutCommand(long amount, String description, String toBin, String toAccountNumber,
                               List<String> category, String sourceType, String sourceId, UUID recipientKocId) {
        this(amount, description, toBin, toAccountNumber, category, sourceType, sourceId, recipientKocId, 0);
    }
}
