package com.influencer.payment.core.domain.model;

/** Loại sự kiện trong nhật ký lệnh chi (payout_events, append-only). */
public enum PayoutEventType {
    /** Admin / service yêu cầu chi, đã lưu. */
    CREATED,
    /** PayOS nhận lệnh chi. */
    SUBMITTED,
    /** PayOS từ chối (số dư không đủ, vượt hạn mức, sai tài khoản...). Tiền chưa đi. */
    SUBMIT_REJECTED,
    /** Không biết PayOS đã nhận chưa (lỗi mạng, timeout, chữ ký phản hồi sai) → đối soát sau. */
    SUBMIT_UNKNOWN,
    /** Đọc trạng thái mới từ PayOS. */
    STATUS_SYNCED,
    /** Đối soát lỗi (không đọc được PayOS). */
    SYNC_FAILED
}
