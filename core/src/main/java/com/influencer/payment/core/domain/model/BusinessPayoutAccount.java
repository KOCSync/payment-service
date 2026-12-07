package com.influencer.payment.core.domain.model;

import java.text.Normalizer;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Tài khoản ngân hàng nhận lại tiền dư của doanh nghiệp khi chiến dịch kết thúc (PayOS chi hộ) — mỗi doanh nghiệp
 * một tài khoản, upsert theo businessId. Cùng quy tắc với tài khoản nhận thù lao của KOC. Không log số tài khoản.
 */
public class BusinessPayoutAccount {

    /** Mã BIN ngân hàng (NAPAS / VietQR) 6 số, vd 970415. */
    private static final Pattern BIN = Pattern.compile("^\\d{6}$");
    /** Khớp kiểm tra số tài khoản khi tạo lệnh chi PayOS. */
    private static final Pattern ACCOUNT = Pattern.compile("^[0-9A-Za-z]{4,30}$");
    private static final Pattern HOLDER = Pattern.compile("^[A-Z0-9 ]{2,100}$");

    private final UUID id;
    private final UUID businessId;
    private String bankBin;
    private String accountNumber;
    private String accountHolderName;
    private final Instant createdAt;
    private Instant updatedAt;

    private BusinessPayoutAccount(UUID id, UUID businessId, String bankBin, String accountNumber,
                                  String accountHolderName, Instant createdAt, Instant updatedAt) {
        this.id = Objects.requireNonNull(id, "id");
        this.businessId = Objects.requireNonNull(businessId, "businessId");
        this.bankBin = bankBin;
        this.accountNumber = accountNumber;
        this.accountHolderName = accountHolderName;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public static BusinessPayoutAccount create(UUID businessId, String bankBin, String accountNumber,
                                               String accountHolderName, Instant now) {
        BusinessPayoutAccount account = new BusinessPayoutAccount(UUID.randomUUID(), businessId, null, null, null,
                now, now);
        account.change(bankBin, accountNumber, accountHolderName, now);
        return account;
    }

    @SuppressWarnings("java:S107")
    public static BusinessPayoutAccount restore(UUID id, UUID businessId, String bankBin, String accountNumber,
                                                String accountHolderName, Instant createdAt, Instant updatedAt) {
        return new BusinessPayoutAccount(id, businessId, bankBin, accountNumber, accountHolderName, createdAt,
                updatedAt);
    }

    /** Thay toàn bộ (cả 3 trường bắt buộc). Tên chủ tài khoản chuẩn hoá: in hoa, bỏ dấu (như ngân hàng in). */
    public void change(String bankBin, String accountNumber, String accountHolderName, Instant now) {
        String bin = bankBin == null ? "" : bankBin.strip();
        String number = accountNumber == null ? "" : accountNumber.replace(" ", "").strip();
        String holder = normalizeHolder(accountHolderName);
        if (!BIN.matcher(bin).matches()) {
            throw new IllegalArgumentException("Mã ngân hàng (BIN) phải gồm 6 chữ số");
        }
        if (!ACCOUNT.matcher(number).matches()) {
            throw new IllegalArgumentException("Số tài khoản 4-30 ký tự, chỉ gồm chữ và số");
        }
        if (!HOLDER.matcher(holder).matches()) {
            throw new IllegalArgumentException("Tên chủ tài khoản 2-100 ký tự, chỉ gồm chữ cái và số");
        }
        this.bankBin = bin;
        this.accountNumber = number;
        this.accountHolderName = holder;
        this.updatedAt = now;
    }

    static String normalizeHolder(String name) {
        if (name == null) {
            return "";
        }
        String noMarks = Normalizer.normalize(name.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "");
        return noMarks.toUpperCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }

    public UUID getId() {
        return id;
    }

    public UUID getBusinessId() {
        return businessId;
    }

    public String getBankBin() {
        return bankBin;
    }

    public String getAccountNumber() {
        return accountNumber;
    }

    public String getAccountHolderName() {
        return accountHolderName;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
