package com.influencer.payment.core.application.port.in;

import java.util.UUID;

/**
 * Yêu cầu tạo link thanh toán PayOS.
 *
 * @param amount        số tiền VND (số nguyên &gt; 0)
 * @param description   nội dung chuyển khoản (PayOS giới hạn 25 ký tự); null → tự sinh
 * @param referenceType loại đối tượng được thanh toán (vd CAMPAIGN), tuỳ chọn
 * @param referenceId   id đối tượng được thanh toán (vd campaignId), tuỳ chọn
 * @param returnUrl     URL PayOS chuyển về khi thanh toán xong; null → mặc định cấu hình
 * @param cancelUrl     URL PayOS chuyển về khi người dùng huỷ; null → mặc định cấu hình
 * @param buyerName     tên người mua hiển thị trên trang PayOS, tuỳ chọn
 */
public record CreatePaymentCommand(
        long amount,
        String description,
        String referenceType,
        UUID referenceId,
        String returnUrl,
        String cancelUrl,
        String buyerName) {
}
