package com.influencer.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencer.payment.core.application.port.out.TransactionRunner;
import com.influencer.payment.core.application.port.out.ViewCompensationLedger;
import com.influencer.payment.core.application.service.ViewCompensationService;
import com.influencer.payment.core.domain.exception.InvalidPaymentStateException;
import com.influencer.payment.core.domain.model.ViewCompensation;
import com.influencer.payment.core.domain.model.ViewCompensation.Agreement;
import com.influencer.payment.core.domain.model.ViewCompensation.HistoricalPost;
import com.influencer.payment.core.domain.model.ViewCompensation.Policy;
import com.influencer.payment.core.domain.model.ViewCompensation.Post;
import com.influencer.payment.core.domain.model.ViewCompensation.Snapshot;
import com.influencer.payment.core.domain.model.ViewCompensation.Status;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.hamcrest.Matchers.containsInAnyOrder;

@SpringBootTest(properties = {
        "spring.datasource.url=${SIMULATION_TEST_DB_URL:jdbc:h2:mem:view_compensation;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1}",
        "spring.datasource.username=${SIMULATION_TEST_DB_USERNAME:sa}",
        "spring.datasource.password=${SIMULATION_TEST_DB_PASSWORD:}",
        "spring.liquibase.enabled=true",
        "spring.liquibase.change-log=classpath:db/changelog/changes/20261210100000-create-view-compensation-simulation.xml",
        "app.view-compensation.enabled=true",
        "app.view-compensation.policy.version=test-v1",
        "app.view-compensation.policy.approved=true",
        "app.view-compensation.policy.floor-percent=50",
        "app.view-compensation.policy.ceiling-percent=150",
        "app.view-compensation.policy.fee-percent=10",
        "app.view-compensation.policy.history-window=30d",
        "app.view-compensation.policy.max-posts=10",
        "app.view-compensation.policy.cutoff-age=2d",
        "app.view-compensation.policy.snapshot-tolerance=2h"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ViewCompensationIntegrationTest {
    private static final String INTERNAL = "/api/v1/internal/view-compensation";
    private static final String SECRET = "test-internal-secret";
    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final Instant PUBLISHED = NOW.minus(Duration.ofDays(3));
    private static final Instant DEADLINE = PUBLISHED.plus(Duration.ofDays(2));
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private ViewCompensationService service;
    @Autowired private ViewCompensationLedger ledger;
    @Autowired private TransactionRunner transactions;
    @Autowired private DataSource dataSource;

    @Test
    void trustedRequestsAndModeratorDecisionPersistOnlyInSimulationLedger() throws Exception {
        Agreement agreement = agreement();
        UUID taskId = agreement.taskId();
        Post confirmed = confirmedPost(agreement);
        Snapshot locked = snapshot(confirmed, 75, DEADLINE);
        UUID moderator = UUID.randomUUID();
        var reserve = Map.of("agreement", agreement, "history", history(agreement));

        mvc.perform(post(INTERNAL).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(reserve)))
                .andExpect(status().isForbidden());
        mvc.perform(internalPost(INTERNAL, reserve))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESERVED"))
                .andExpect(jsonPath("$.simulation.policy.minSamples").value(5))
                .andExpect(jsonPath("$.simulation.held").value(156));
        mvc.perform(internalPost(INTERNAL + "/" + taskId + "/complete", confirmed))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.simulation.completion.gross").value(51));
        Snapshot late = snapshot(confirmed, 200, DEADLINE.plusSeconds(1));
        mvc.perform(internalPost(INTERNAL + "/" + taskId + "/close-views",
                        Map.of("flagged", true, "snapshots", List.of(late))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_RECONCILIATION"));
        mvc.perform(internalPost(INTERNAL + "/" + taskId + "/close-views",
                        Map.of("flagged", false, "snapshots", List.of(locked))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_MODERATOR"))
                .andExpect(jsonPath("$.simulation.cutoff.variable.net").value(24));

        String decision = "/api/v1/view-compensation/" + taskId + "/decision";
        mvc.perform(post(decision).with(role("BUSINESS", moderator))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"valid\":true}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(decision).with(role("MODERATOR", moderator))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"valid\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.simulation.decision.moderatorId").value(moderator.toString()));
        mvc.perform(get(INTERNAL + "/" + taskId).header("X-Internal-Secret", SECRET))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SETTLED"))
                .andExpect(jsonPath("$.simulation.cutoff.snapshot.id").value(locked.id().toString()))
                .andExpect(jsonPath("$.simulation.settlement.refunded").value(79));
        assertThat(rowCount("view_compensation_ledger", taskId)).isEqualTo(1);
        assertThat(countRows("payments")).isZero();
        assertThat(countRows("payouts")).isZero();
    }

    @Test
    void policyChangesApplyOnlyToNewAgreementsAndVersionCannotBeReused() {
        Agreement agreement = agreement();
        var old = service.reserve(agreement, history(agreement));
        var changed = new ViewCompensationService(ledger, transactions, () -> new Policy("test-v2", 5,
                BigDecimal.TEN, new BigDecimal("200"), BigDecimal.ZERO, Duration.ofDays(30), 10,
                Duration.ofDays(2), Duration.ofHours(2)), CLOCK);
        assertThat(changed.reserve(agreement, List.of())).isEqualTo(old);
        assertThat(changed.complete(agreement.taskId(), confirmedPost(agreement)).completion().gross())
                .isEqualByComparingTo("51");

        Agreement next = agreement();
        var nextSimulation = changed.reserve(next, history(next));
        assertThat(nextSimulation.policy().version()).isEqualTo("test-v2");
        assertThat(nextSimulation.held()).isEqualByComparingTo("207");
        var reusedVersion = new ViewCompensationService(ledger, transactions, () -> new Policy("test-v2", 5,
                BigDecimal.TEN, new BigDecimal("300"), BigDecimal.ZERO, Duration.ofDays(30), 10,
                Duration.ofDays(2), Duration.ofHours(2)), CLOCK);
        assertThatThrownBy(() -> reusedVersion.reserve(agreement(), List.of()))
                .isInstanceOf(InvalidPaymentStateException.class);
    }

    @Test
    void settlementStatsReturnGrossAndOnlyAcceptedCutoffViews() throws Exception {
        Agreement fixed = agreement();
        service.reserve(fixed, List.of());
        service.complete(fixed.taskId(), confirmedPost(fixed));

        Agreement rejected = agreement();
        Post rejectedPost = confirmedPost(rejected);
        service.reserve(rejected, history(rejected));
        service.complete(rejected.taskId(), rejectedPost);
        service.closeViews(rejected.taskId(), List.of(snapshot(rejectedPost, 75, DEADLINE)), true);

        Agreement accepted = agreement();
        Post acceptedPost = confirmedPost(accepted);
        service.reserve(accepted, history(accepted));
        service.complete(accepted.taskId(), acceptedPost);
        service.closeViews(accepted.taskId(), List.of(snapshot(acceptedPost, 75, DEADLINE)), false);
        var body = Map.of("taskIds", List.of(fixed.taskId(), rejected.taskId(), accepted.taskId(), UUID.randomUUID()));
        String stats = INTERNAL + "/stats/by-task";

        mvc.perform(post(stats).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
                .andExpect(status().isForbidden());
        mvc.perform(internalPost(stats, body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].taskId", containsInAnyOrder(fixed.taskId().toString(), accepted.taskId().toString())));

        service.decide(rejected.taskId(), UUID.randomUUID(), false);
        String response = mvc.perform(internalPost(stats, body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].gross", containsInAnyOrder(51, 77, 103)))
                .andExpect(jsonPath("$[*].held").isEmpty())
                .andExpect(jsonPath("$[*].settlement").isEmpty())
                .andReturn().getResponse().getContentAsString();
        var byTask = new HashMap<String, JsonNode>();
        json.readTree(response).forEach(row -> byTask.put(row.path("taskId").asText(), row));
        assertThat(byTask.get(accepted.taskId().toString()).path("views").longValue()).isEqualTo(75);
        assertThat(byTask.get(rejected.taskId().toString()).path("views").isNull()).isTrue();
        assertThat(byTask.get(fixed.taskId().toString()).path("views").isNull()).isTrue();
    }

    @Test
    void concurrentRetriesCreateOneHoldAndOneSettlement() throws Exception {
        Agreement agreement = agreement();
        List<HistoricalPost> history = history(agreement);
        Post confirmed = confirmedPost(agreement);
        List<Snapshot> evidence = List.of(snapshot(confirmed, 75, DEADLINE));
        UUID taskId = agreement.taskId();

        assertThat(concurrently(() -> service.reserve(agreement, history))).allMatch(
                result -> result.status() == Status.RESERVED && result.held().equals(new BigDecimal("156")));
        assertThat(concurrently(() -> service.complete(taskId, confirmed))).allMatch(
                result -> result.status() == Status.AWAITING_CUTOFF);
        var settled = concurrently(() -> service.closeViews(taskId, evidence, false));
        assertThat(settled).containsOnly(settled.getFirst());
        assertThat(settled.getFirst().settlement().total().gross()).isEqualByComparingTo("77");
        assertThat(rowCount("view_compensation_ledger", taskId)).isEqualTo(1);
    }

    private MockHttpServletRequestBuilder internalPost(String path, Object body) throws Exception {
        return post(path).header("X-Internal-Secret", SECRET)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
    }

    private static RequestPostProcessor role(String role, UUID user) {
        return jwt().jwt(token -> token.subject(user.toString())).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private static Agreement agreement() {
        return new Agreement(UUID.randomUUID(), UUID.randomUUID(), "YOUTUBE", new BigDecimal("206.74"),
                new BigDecimal("50"));
    }

    private static Post confirmedPost(Agreement agreement) {
        return new Post(UUID.randomUUID(), agreement.taskId(), agreement.kocId(), agreement.platform(), PUBLISHED);
    }

    private static List<HistoricalPost> history(Agreement agreement) {
        return IntStream.range(0, 5).mapToObj(i -> {
            Instant published = NOW.minus(Duration.ofDays(5L + i));
            var post = new Post(UUID.randomUUID(), UUID.randomUUID(), agreement.kocId(), agreement.platform(), published);
            return new HistoricalPost(post, true, List.of(snapshot(post, 100, published.plus(Duration.ofDays(2)))));
        }).toList();
    }

    private static Snapshot snapshot(Post post, long views, Instant at) {
        return new Snapshot(UUID.randomUUID(), post.id(), views, at, true);
    }

    private int rowCount(String table, UUID taskId) throws SQLException {
        try (var connection = dataSource.getConnection();
             var statement = connection.prepareStatement("SELECT COUNT(*) FROM " + table + " WHERE task_id = ?")) {
            statement.setObject(1, taskId);
            try (var result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        }
    }

    private int countRows(String table) throws SQLException {
        try (var connection = dataSource.getConnection();
             var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            result.next();
            return result.getInt(1);
        }
    }

    private static List<ViewCompensation> concurrently(Callable<ViewCompensation> action) throws Exception {
        int requests = 4;
        var ready = new CountDownLatch(requests);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(requests)) {
            List<Future<ViewCompensation>> futures = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for concurrent requests");
                    }
                    return action.call();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<ViewCompensation> results = new ArrayList<>();
            for (Future<ViewCompensation> future : futures) {
                results.add(future.get(15, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    @TestConfiguration
    static class TestClock {
        @Bean
        @Primary
        Clock simulationClock() {
            return CLOCK;
        }
    }
}
