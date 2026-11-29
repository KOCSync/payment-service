package com.influencer.payment.core.application.service;

import com.influencer.payment.core.application.port.in.Actor;
import com.influencer.payment.core.application.port.in.CreatePaymentCommand;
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
        assertThat(service.transactions(p.getId(), owner)).extracting(PaymentTransaction::eventType)
                .containsExactly(PaymentEventType.LINK_CREATED, PaymentEventType.CANCELLED,
                        PaymentEventType.STATUS_SYNCED);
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
