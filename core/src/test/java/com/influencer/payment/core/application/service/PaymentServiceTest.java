package com.influencer.payment.core.application.service;

import com.influencer.payment.core.application.port.in.Actor;
import com.influencer.payment.core.application.port.in.CreatePaymentCommand;
import com.influencer.payment.core.application.port.in.PaymentUseCase;
import com.influencer.payment.core.application.port.in.PayosWebhook;
import com.influencer.payment.core.application.port.out.PaymentRepositoryPort;
import com.influencer.payment.core.application.port.out.PaymentTransactionLogPort;
import com.influencer.payment.core.application.port.out.PayosGatewayPort;
import com.influencer.payment.core.application.port.out.TransactionRunner;
import com.influencer.payment.core.domain.exception.InvalidSignatureException;
import com.influencer.payment.core.domain.exception.OperationNotPermittedException;
import com.influencer.payment.core.domain.exception.PayosException;
import com.influencer.payment.core.domain.model.Payment;
import com.influencer.payment.core.domain.model.PaymentEventType;
import com.influencer.payment.core.domain.model.PaymentStatus;
import com.influencer.payment.core.domain.model.PaymentTransaction;
import com.influencer.payment.core.domain.util.PayosSignature;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentServiceTest {

    private static final String CHECKSUM = "test-checksum-key";
    private static final Instant NOW = Instant.parse("2026-11-20T03:00:00Z");

    private final InMemoryRepo repo = new InMemoryRepo();
    private final List<PaymentTransaction> log = new ArrayList<>();
    private final FakeGateway gateway = new FakeGateway();
    private final Actor owner = new Actor(UUID.randomUUID(), UUID.randomUUID(), false);
    private PaymentService service;

    @BeforeEach
    void setUp() {
        PaymentTransactionLogPort logPort = new PaymentTransactionLogPort() {
            @Override
            public void append(PaymentTransaction t) {
                log.add(t);
            }

            @Override
            public List<PaymentTransaction> findByPaymentId(UUID id) {
                return log.stream().filter(t -> id.equals(t.paymentId())).toList();
            }
        };
        TransactionRunner tx = new TransactionRunner() {
            @Override
            public <T> T inTransaction(java.util.function.Supplier<T> work) {
                return work.get();
            }
        };
        AtomicLong codes = new AtomicLong(1_000);
        service = new PaymentService(repo, logPort, gateway, tx, Clock.fixed(NOW, ZoneOffset.UTC),
                codes::incrementAndGet, "https://ko-sync.io.vn/ok", "https://ko-sync.io.vn/cancel",
                Duration.ofMinutes(15));
    }

    @Test
    void createSavesPendingWithLinkAndLogs() {
        Payment p = service.create(new CreatePaymentCommand(50_000, null, "CAMPAIGN", UUID.randomUUID(),
                null, null, null), owner);

        assertThat(p.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(p.getCheckoutUrl()).isEqualTo("https://pay.payos.vn/web/abc");
        assertThat(p.getDescription()).isEqualTo("KOSYNC " + p.getOrderCode());
        assertThat(p.getExpiredAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
        assertThat(gateway.lastRequest.returnUrl()).isEqualTo("https://ko-sync.io.vn/ok");
        assertThat(log).extracting(PaymentTransaction::eventType).containsExactly(PaymentEventType.LINK_CREATED);
    }

    @Test
    void campaignFundingSumsPaidAndOpenPendingInvoicesOfThatCampaign() {
        UUID campaign = UUID.randomUUID();
        assertThat(service.campaignFunding(campaign)).isEqualTo(new PaymentUseCase.CampaignFunding(0, 0)); // chưa nạp
        Payment paid1 = invoice(campaign, 300_000);
        paid1.markPaid("FT1", NOW, NOW);
        repo.save(paid1);
        Payment paid2 = invoice(campaign, 200_000);
        paid2.markPaid("FT2", NOW, NOW);
        repo.save(paid2);
        Payment open = invoice(campaign, 999_000); // PENDING, link còn hạn → đang nạp
        open.attachLink("l1", "https://pay.payos.vn/x", "qr", NOW);
        repo.save(open);
        repo.save(invoice(campaign, 11_000)); // PENDING chưa có link (tạo link lỗi giữa chừng) → không trả được
        Payment expiredLink = Payment.newPending(9_100, owner.userId(), owner.businessProfileId(), "CAMPAIGN_INVOICE",
                campaign, 22_000, "x", NOW.minus(Duration.ofMinutes(1)), NOW.minus(Duration.ofMinutes(16)));
        expiredLink.attachLink("l2", "https://pay.payos.vn/y", "qr", NOW.minus(Duration.ofMinutes(16)));
        repo.save(expiredLink); // quá expiredAt
        Payment cancelledLink = invoice(campaign, 33_000);
        cancelledLink.attachLink("l3", "https://pay.payos.vn/z", "qr", NOW);
        cancelledLink.cancel("x", owner.userId(), NOW);
        repo.save(cancelledLink);
        Payment failed = invoice(campaign, 44_000);
        failed.markLinkFailed("x", NOW);
        repo.save(failed);
        Payment otherRef = Payment.newPending(9_001, owner.userId(), owner.businessProfileId(), "CAMPAIGN", campaign,
                700_000, "x", NOW.plus(Duration.ofMinutes(15)), NOW);
        otherRef.markPaid("FT3", NOW, NOW);
        repo.save(otherRef); // khác referenceType
        Payment otherCampaign = invoice(UUID.randomUUID(), 50_000);
        otherCampaign.markPaid("FT4", NOW, NOW);
        repo.save(otherCampaign);

        assertThat(service.campaignFunding(campaign)).isEqualTo(new PaymentUseCase.CampaignFunding(500_000, 999_000));
    }

    private Payment invoice(UUID campaign, long amount) {
        return repo.save(Payment.newPending(repo.all().size() + 5_000L, owner.userId(), owner.businessProfileId(),
                "CAMPAIGN_INVOICE", campaign, amount, "x", NOW.plus(Duration.ofMinutes(15)), NOW));
    }

    @Test
    void createMarksFailedWhenGatewayFails() {
        gateway.failCreate = true;
        assertThatThrownBy(() -> service.create(command(50_000), owner)).isInstanceOf(PayosException.class);

        assertThat(repo.all()).singleElement().extracting(Payment::getStatus).isEqualTo(PaymentStatus.FAILED);
        assertThat(log).extracting(PaymentTransaction::eventType)
                .containsExactly(PaymentEventType.LINK_CREATE_FAILED);
    }

    @Test
    void validWebhookMarksPaidOnceThenDuplicate() {
        Payment p = service.create(command(50_000), owner);

        PayosWebhook hook = webhook(p.getOrderCode(), 50_000, "00", true);
        assertThat(service.handleWebhook(hook)).isEqualTo(PaymentEventType.WEBHOOK_PAID);
        assertThat(service.handleWebhook(hook)).isEqualTo(PaymentEventType.WEBHOOK_DUPLICATE);

        Payment paid = repo.findById(p.getId()).orElseThrow();
        assertThat(paid.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(paid.getBankReference()).isEqualTo("FT123");
        assertThat(paid.getPaidAt()).isEqualTo(Instant.parse("2026-11-20T02:58:00Z")); // 09:58 giờ VN
        PaymentTransaction entry = log.stream()
                .filter(t -> t.eventType() == PaymentEventType.WEBHOOK_PAID).findFirst().orElseThrow();
        assertThat(entry.statusFrom()).isEqualTo(PaymentStatus.PENDING);
        assertThat(entry.counterAccountName()).isEqualTo("NGUYEN VAN A");
        assertThat(entry.signatureValid()).isTrue();
    }

    @Test
    void invalidSignatureIsLoggedAndRejected() {
        Payment p = service.create(command(50_000), owner);
        PayosWebhook hook = webhook(p.getOrderCode(), 50_000, "00", false);

        assertThatThrownBy(() -> service.handleWebhook(hook)).isInstanceOf(InvalidSignatureException.class);
        assertThat(repo.findById(p.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(log).extracting(PaymentTransaction::eventType)
                .contains(PaymentEventType.WEBHOOK_INVALID_SIGNATURE);
    }

    @Test
    void underpaidAndUnknownOrderAreLoggedWithoutPaying() {
        Payment p = service.create(command(50_000), owner);

        assertThat(service.handleWebhook(webhook(p.getOrderCode(), 10_000, "00", true)))
                .isEqualTo(PaymentEventType.WEBHOOK_AMOUNT_MISMATCH);
        assertThat(service.handleWebhook(webhook(123, 2_000, "00", true)))
                .isEqualTo(PaymentEventType.WEBHOOK_UNKNOWN_ORDER);
        assertThat(repo.findById(p.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.PENDING);
    }

    @Test
    void cancelAndSyncAndOwnership() {
        Payment p = service.create(command(50_000), owner);
        Actor stranger = new Actor(UUID.randomUUID(), null, false);

        assertThatThrownBy(() -> service.get(p.getId(), stranger))
                .isInstanceOf(OperationNotPermittedException.class);

        Payment cancelled = service.cancel(p.getId(), null, owner);
        assertThat(cancelled.getStatus()).isEqualTo(PaymentStatus.CANCELLED);

        // Chuyển khoản trễ sau khi huỷ: tiền đã vào → PAID
        gateway.infoStatus = PaymentStatus.PAID;
        gateway.amountPaid = 50_000;
        Payment synced = service.sync(p.getId(), new Actor(UUID.randomUUID(), null, true));
        assertThat(synced.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(synced.getLateFromStatus()).isEqualTo(PaymentStatus.CANCELLED);
        assertThat(log.get(log.size() - 1).gatewayDesc()).contains("thanh toán trễ");
        assertThat(service.transactions(p.getId(), owner)).extracting(PaymentTransaction::eventType)
                .containsExactly(PaymentEventType.LINK_CREATED, PaymentEventType.CANCELLED,
                        PaymentEventType.STATUS_SYNCED);
    }

    @Test
    void lateWebhookAfterCancelOrExpiryStillRecordsMoneyReceived() {
        Payment cancelled = service.create(command(50_000), owner);
        service.cancel(cancelled.getId(), "đổi ý", owner);
        assertThat(service.handleWebhook(webhook(cancelled.getOrderCode(), 50_000, "00", true)))
                .isEqualTo(PaymentEventType.WEBHOOK_LATE_PAID);
        Payment late = repo.findById(cancelled.getId()).orElseThrow();
        assertThat(late.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(late.isLatePaid()).isTrue();
        assertThat(late.getLateFromStatus()).isEqualTo(PaymentStatus.CANCELLED);
        assertThat(late.getStatusReason()).contains("trễ").contains("CANCELLED");
        assertThat(late.getBankReference()).isEqualTo("FT123");

        Payment expired = service.create(command(50_000), owner);
        gateway.infoStatus = PaymentStatus.EXPIRED;
        assertThat(service.sync(expired.getId(), owner).getStatus()).isEqualTo(PaymentStatus.EXPIRED);
        assertThat(service.handleWebhook(webhook(expired.getOrderCode(), 50_000, "00", true)))
                .isEqualTo(PaymentEventType.WEBHOOK_LATE_PAID);
        PaymentTransaction entry = log.get(log.size() - 1);
        assertThat(entry.statusFrom()).isEqualTo(PaymentStatus.EXPIRED);
        assertThat(entry.statusTo()).isEqualTo(PaymentStatus.PAID);
        assertThat(repo.findById(expired.getId()).orElseThrow().getLateFromStatus()).isEqualTo(PaymentStatus.EXPIRED);
    }

    @Test
    void lateWebhookRepeatedIsDuplicateAndCountedOnceInFunding() {
        UUID campaign = UUID.randomUUID();
        Payment old = invoice(campaign, 100_000);
        old.attachLink("l1", "https://pay.payos.vn/a", "qr", NOW);
        old.cancel("đổi ngân sách", owner.userId(), NOW);
        repo.save(old);
        Payment fresh = invoice(campaign, 150_000); // link mới còn hạn
        fresh.attachLink("l2", "https://pay.payos.vn/b", "qr", NOW);
        repo.save(fresh);

        PayosWebhook hook = webhook(old.getOrderCode(), 100_000, "00", true);
        assertThat(service.handleWebhook(hook)).isEqualTo(PaymentEventType.WEBHOOK_LATE_PAID);
        assertThat(service.handleWebhook(hook)).isEqualTo(PaymentEventType.WEBHOOK_DUPLICATE);
        assertThat(service.handleWebhook(hook)).isEqualTo(PaymentEventType.WEBHOOK_DUPLICATE);
        // Invoice trễ tính là đã nạp đúng một lần; link mới vẫn là đang nạp
        assertThat(service.campaignFunding(campaign)).isEqualTo(new PaymentUseCase.CampaignFunding(100_000, 150_000));

        // Sync sau webhook trễ: đã PAID → không đổi, không cộng thêm
        gateway.infoStatus = PaymentStatus.PAID;
        gateway.amountPaid = 100_000;
        service.sync(old.getId(), new Actor(UUID.randomUUID(), null, true));
        assertThat(service.campaignFunding(campaign).paidAmount()).isEqualTo(100_000);
        assertThat(log).filteredOn(t -> old.getId().equals(t.paymentId()))
                .extracting(PaymentTransaction::eventType)
                .containsExactly(PaymentEventType.WEBHOOK_LATE_PAID, PaymentEventType.WEBHOOK_DUPLICATE,
                        PaymentEventType.WEBHOOK_DUPLICATE, PaymentEventType.STATUS_SYNCED);
    }

    @Test
    void lateWebhookWithWrongAmountOrFailedCodeStaysCancelled() {
        Payment p = service.create(command(50_000), owner);
        service.cancel(p.getId(), null, owner);
        assertThat(service.handleWebhook(webhook(p.getOrderCode(), 49_999, "00", true)))
                .isEqualTo(PaymentEventType.WEBHOOK_AMOUNT_MISMATCH);
        assertThat(service.handleWebhook(webhook(p.getOrderCode(), 50_000, "01", true)))
                .isEqualTo(PaymentEventType.WEBHOOK_FAILED);
        Payment still = repo.findById(p.getId()).orElseThrow();
        assertThat(still.getStatus()).isEqualTo(PaymentStatus.CANCELLED);
        assertThat(still.getLateFromStatus()).isNull();
        assertThat(still.isLatePaid()).isFalse();
        // Trả dư: ghi nhận đúng số hoá đơn (link PayOS cố định số tiền)
        assertThat(service.handleWebhook(webhook(p.getOrderCode(), 50_001, "00", true)))
                .isEqualTo(PaymentEventType.WEBHOOK_LATE_PAID);
        assertThat(repo.findById(p.getId()).orElseThrow().getAmount()).isEqualTo(50_000);
    }

    @Test
    void onTimeWebhookIsNotLateButTransferAfterLinkExpiryIs() {
        Payment onTime = service.create(command(50_000), owner); // hạn NOW + 15', giờ chuyển khoản 09:58 VN < hạn
        service.handleWebhook(webhook(onTime.getOrderCode(), 50_000, "00", true));
        Payment paid = repo.findById(onTime.getId()).orElseThrow();
        assertThat(paid.isLatePaid()).isFalse();
        assertThat(paid.getStatusReason()).isNull();

        // Còn PENDING (chưa sync hết hạn) nhưng PayOS báo giờ chuyển khoản sau hạn link → đánh dấu trễ
        Payment stale = repo.save(Payment.newPending(8_800, owner.userId(), owner.businessProfileId(), "CAMPAIGN",
                UUID.randomUUID(), 50_000, "x", Instant.parse("2026-11-20T02:00:00Z"), NOW.minus(Duration.ofHours(2))));
        assertThat(service.handleWebhook(webhook(stale.getOrderCode(), 50_000, "00", true)))
                .isEqualTo(PaymentEventType.WEBHOOK_LATE_PAID);
        assertThat(repo.findById(stale.getId()).orElseThrow().getLateFromStatus()).isEqualTo(PaymentStatus.PENDING);

        // Sync không có giờ chuyển khoản thật → không suy ra trễ từ thời điểm sync
        Payment syncOnly = repo.save(Payment.newPending(8_801, owner.userId(), owner.businessProfileId(), "CAMPAIGN",
                UUID.randomUUID(), 50_000, "x", NOW.minusSeconds(1), NOW.minus(Duration.ofMinutes(20))));
        gateway.infoStatus = PaymentStatus.PAID;
        gateway.amountPaid = 50_000;
        assertThat(service.sync(syncOnly.getId(), new Actor(UUID.randomUUID(), null, true)).isLatePaid()).isFalse();
    }

    @Test
    void webhookAmountBoundaries() {
        Payment shortByOne = service.create(command(50_000), owner);
        assertThat(service.handleWebhook(webhook(shortByOne.getOrderCode(), 49_999, "00", true)))
                .isEqualTo(PaymentEventType.WEBHOOK_AMOUNT_MISMATCH);
        assertThat(repo.findById(shortByOne.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.PENDING);
        // Sau khi báo thiếu, webhook đúng số tiền vẫn ghi nhận được
        assertThat(service.handleWebhook(webhook(shortByOne.getOrderCode(), 50_000, "00", true)))
                .isEqualTo(PaymentEventType.WEBHOOK_PAID);

        Payment over = service.create(command(50_000), owner);
        assertThat(service.handleWebhook(webhook(over.getOrderCode(), 50_001, "00", true)))
                .isEqualTo(PaymentEventType.WEBHOOK_PAID);
        assertThat(repo.findById(over.getId()).orElseThrow().getAmount()).isEqualTo(50_000);
    }

    @Test
    void failedCodeOrMissingFieldsNeverMarkPaid() {
        Payment p = service.create(command(50_000), owner);
        assertThat(service.handleWebhook(webhook(p.getOrderCode(), 50_000, "01", true)))
                .isEqualTo(PaymentEventType.WEBHOOK_FAILED);
        assertThat(repo.findById(p.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.PENDING);

        // Chữ ký hợp lệ nhưng thiếu amount → không coi là đã trả
        Map<String, String> noAmount = new LinkedHashMap<>(webhook(p.getOrderCode(), 50_000, "00", true).data());
        noAmount.put("amount", "");
        PayosWebhook hook = new PayosWebhook("00", "success", true, noAmount,
                PayosSignature.sign(noAmount, CHECKSUM), "{}");
        assertThat(service.handleWebhook(hook)).isEqualTo(PaymentEventType.WEBHOOK_AMOUNT_MISMATCH);

        // Thiếu orderCode → đơn không xác định, không ném lỗi (PayOS không gửi lại vô hạn)
        Map<String, String> noOrder = new LinkedHashMap<>(noAmount);
        noOrder.put("orderCode", "abc");
        PayosWebhook unknown = new PayosWebhook("00", "success", true, noOrder,
                PayosSignature.sign(noOrder, CHECKSUM), "{}");
        assertThat(service.handleWebhook(unknown)).isEqualTo(PaymentEventType.WEBHOOK_UNKNOWN_ORDER);
        assertThat(repo.findById(p.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.PENDING);
    }

    @Test
    void duplicateWebhookKeepsFirstBankReference() {
        Payment p = service.create(command(50_000), owner);
        service.handleWebhook(webhook(p.getOrderCode(), 50_000, "00", true));
        Map<String, String> replay = new LinkedHashMap<>(webhook(p.getOrderCode(), 50_000, "00", true).data());
        replay.put("reference", "FT999");
        PayosWebhook second = new PayosWebhook("00", "success", true, replay, PayosSignature.sign(replay, CHECKSUM),
                "{}");
        assertThat(service.handleWebhook(second)).isEqualTo(PaymentEventType.WEBHOOK_DUPLICATE);
        assertThat(repo.findById(p.getId()).orElseThrow().getBankReference()).isEqualTo("FT123");
    }

    @Test
    void createRejectsNonPositiveAmount() {
        assertThatThrownBy(() -> service.create(command(0), owner)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(command(-1), owner)).isInstanceOf(IllegalArgumentException.class);
        assertThat(repo.all()).isEmpty();
    }

    // ------------------------------------------------------------------------------------------

    private static CreatePaymentCommand command(long amount) {
        return new CreatePaymentCommand(amount, "Nap tien", null, null, null, null, null);
    }

    private static PayosWebhook webhook(long orderCode, long amount, String code, boolean validSignature) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("orderCode", String.valueOf(orderCode));
        data.put("amount", String.valueOf(amount));
        data.put("description", "Nap tien");
        data.put("accountNumber", "12345678");
        data.put("reference", "FT123");
        data.put("transactionDateTime", "2026-11-20 09:58:00");
        data.put("currency", "VND");
        data.put("paymentLinkId", "abc");
        data.put("code", code);
        data.put("desc", "success");
        data.put("counterAccountBankId", "970415");
        data.put("counterAccountBankName", null);
        data.put("counterAccountName", "NGUYEN VAN A");
        data.put("counterAccountNumber", "0011");
        data.put("virtualAccountName", null);
        data.put("virtualAccountNumber", null);
        String signature = validSignature ? PayosSignature.sign(data, CHECKSUM) : "deadbeef";
        return new PayosWebhook(code, "success", "00".equals(code), data, signature, "{}");
    }

    private static final class FakeGateway implements PayosGatewayPort {
        boolean failCreate;
        LinkRequest lastRequest;
        PaymentStatus infoStatus = PaymentStatus.PENDING;
        long amountPaid;

        @Override
        public CreatedLink createLink(LinkRequest request) {
            lastRequest = request;
            if (failCreate) {
                throw new PayosException("PayOS 20: Invalid params");
            }
            return new CreatedLink("abc", "https://pay.payos.vn/web/abc", "000201...", "00", "success", "{}");
        }

        @Override
        public LinkInfo getLink(long orderCode) {
            return new LinkInfo(infoStatus, infoStatus.name(), amountPaid, "00", "success", "{}");
        }

        @Override
        public LinkInfo cancelLink(long orderCode, String reason) {
            return new LinkInfo(PaymentStatus.CANCELLED, "CANCELLED", 0, "00", "success", "{}");
        }

        @Override
        public boolean isValidWebhookSignature(Map<String, String> data, String signature) {
            return PayosSignature.verify(data, signature, CHECKSUM);
        }
    }

    private static final class InMemoryRepo implements PaymentRepositoryPort {
        private final Map<UUID, Payment> store = new HashMap<>();

        @Override
        public List<Payment> findByReference(String referenceType, UUID referenceId) {
            return store.values().stream().filter(p -> referenceType.equals(p.getReferenceType())
                    && referenceId.equals(p.getReferenceId())).toList();
        }

        @Override
        public List<Payment> lockPaidByReference(String referenceType, UUID referenceId) {
            return findByReference(referenceType, referenceId).stream()
                    .filter(p -> p.getStatus() == PaymentStatus.PAID).toList();
        }

        @Override
        public Payment save(Payment payment) {
            store.put(payment.getId(), payment);
            return payment;
        }

        @Override
        public Optional<Payment> findById(UUID id) {
            return Optional.ofNullable(store.get(id));
        }

        @Override
        public Optional<Payment> findByIdForUpdate(UUID id) {
            return findById(id);
        }

        @Override
        public Optional<Payment> findByOrderCodeForUpdate(long orderCode) {
            return store.values().stream().filter(p -> p.getOrderCode() == orderCode).findFirst();
        }

        @Override
        public boolean existsByOrderCode(long orderCode) {
            return findByOrderCodeForUpdate(orderCode).isPresent();
        }

        @Override
        public List<Payment> findByPayer(UUID payerUserId, int limit) {
            return store.values().stream().filter(p -> p.isOwnedBy(payerUserId))
                    .sorted(Comparator.comparing(Payment::getCreatedAt).reversed()).limit(limit).toList();
        }

        List<Payment> all() {
            return List.copyOf(store.values());
        }
    }
}
