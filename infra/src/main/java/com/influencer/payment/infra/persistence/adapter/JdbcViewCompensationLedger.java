package com.influencer.payment.infra.persistence.adapter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.influencer.payment.core.application.port.out.ViewCompensationLedger;
import com.influencer.payment.core.domain.model.ViewCompensation;
import com.influencer.payment.core.domain.model.ViewCompensation.Policy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
@ConditionalOnProperty(prefix = "app.view-compensation", name = "enabled", havingValue = "true")
public class JdbcViewCompensationLedger implements ViewCompensationLedger {
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final ObjectMapper json;

    public JdbcViewCompensationLedger(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
        this.json = json;
    }

    @Override
    public Policy registerPolicy(Policy policy) {
        jdbc.update("""
                INSERT INTO view_compensation_policies (version, parameters) VALUES (?, ?)
                ON CONFLICT DO NOTHING
                """, policy.version(), encode(policy));
        return jdbc.queryForObject("SELECT parameters FROM view_compensation_policies WHERE version = ?",
                (row, index) -> decode(row.getString(1), Policy.class), policy.version());
    }

    @Override
    public void insertIfAbsent(ViewCompensation simulation) {
        jdbc.update("""
                INSERT INTO view_compensation_ledger (task_id, policy_version, state) VALUES (?, ?, ?)
                ON CONFLICT DO NOTHING
                """, simulation.agreement().taskId(), simulation.policy().version(), encode(simulation));
    }

    @Override
    public Optional<ViewCompensation> find(UUID taskId) {
        return query("SELECT state FROM view_compensation_ledger WHERE task_id = ?", taskId);
    }

    @Override
    public List<ViewCompensation> findByTasks(List<UUID> taskIds) {
        return namedJdbc.query(
                "SELECT state FROM view_compensation_ledger WHERE task_id IN (:taskIds)",
                Map.of("taskIds", taskIds),
                (row, index) -> decode(row.getString(1), ViewCompensation.class));
    }

    @Override
    public Optional<ViewCompensation> lock(UUID taskId) {
        return query("SELECT state FROM view_compensation_ledger WHERE task_id = ? FOR UPDATE", taskId);
    }

    @Override
    public void update(ViewCompensation simulation) {
        jdbc.update("UPDATE view_compensation_ledger SET state = ? WHERE task_id = ?",
                encode(simulation), simulation.agreement().taskId());
    }

    private Optional<ViewCompensation> query(String sql, UUID taskId) {
        return jdbc.query(sql, (row, index) -> decode(row.getString(1), ViewCompensation.class), taskId)
                .stream().findFirst();
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot encode simulation ledger", e);
        }
    }

    private <T> T decode(String value, Class<T> type) {
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read simulation ledger", e);
        }
    }
}
