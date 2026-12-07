package com.influencer.payment.infra.persistence.entity;

import com.influencer.payment.core.domain.model.BusinessPayoutAccount;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** Bảng {@code business_payout_accounts} — tài khoản nhận hoàn tiền dư chiến dịch của doanh nghiệp. */
@Entity
@Table(name = "business_payout_accounts")
public class BusinessPayoutAccountJpaEntity {

    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "business_id")
    private UUID businessId;

    @Column(name = "bank_bin", length = 6)
    private String bankBin;

    @Column(name = "account_number", length = 64)
    private String accountNumber;

    @Column(name = "account_holder_name", length = 100)
    private String accountHolderName;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "created_by")
    private String createdBy;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "updated_by")
    private String updatedBy;

    protected BusinessPayoutAccountJpaEntity() {
    }

    public static BusinessPayoutAccountJpaEntity from(BusinessPayoutAccount a, String createdBy, String actor) {
        BusinessPayoutAccountJpaEntity e = new BusinessPayoutAccountJpaEntity();
        e.id = a.getId();
        e.businessId = a.getBusinessId();
        e.bankBin = a.getBankBin();
        e.accountNumber = a.getAccountNumber();
        e.accountHolderName = a.getAccountHolderName();
        e.createdAt = a.getCreatedAt();
        e.createdBy = createdBy;
        e.updatedAt = a.getUpdatedAt();
        e.updatedBy = actor;
        return e;
    }

    public BusinessPayoutAccount toDomain() {
        return BusinessPayoutAccount.restore(id, businessId, bankBin, accountNumber, accountHolderName, createdAt,
                updatedAt);
    }

    public String getCreatedBy() {
        return createdBy;
    }
}
