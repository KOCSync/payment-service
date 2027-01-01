package com.influencer.payment.infra.client;

import com.influencer.payment.core.application.port.out.CampaignGatewayPort.TaskInfo;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Đọc JSON task của campaign-service → TaskInfo (gồm % KPI đạt và cờ KPI). */
class CampaignGatewayAdapterTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private CampaignGatewayAdapter serving(String json) throws IOException {
        return serving("/api/v1/workspaces/", json);
    }

    private CampaignGatewayAdapter serving(String path, String json) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext(path, exchange -> {
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return new CampaignGatewayAdapter("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @Test
    void mapsKpiTargetsToKpiFlagAndKeepsAchievedPercent() throws IOException {
        var adapter = serving("""
                [
                  {"id":"%s","status":"DONE","weightPercent":40,"score":null,
                   "kpiTargetViews":20000,"kpiTargetLikes":null,"kpiActualViews":12000,
                   "achievedPercent":85.5,"achievedPercentOverridden":true,"title":"bỏ qua"},
                  {"id":"%s","status":"done","weightPercent":30,"score":null,
                   "kpiTargetViews":null,"kpiTargetLikes":1000,"achievedPercent":null},
                  {"id":"%s","status":"DONE","weightPercent":30,"score":7}
                ]
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()));

        List<TaskInfo> tasks = adapter.tasks(UUID.randomUUID(), "jwt");

        assertThat(tasks).hasSize(3);
        assertThat(tasks.get(0).kpi()).isTrue();
        assertThat(tasks.get(0).achievedPercent()).isEqualByComparingTo(new BigDecimal("85.5"));
        assertThat(tasks.get(0).weightPercent()).isEqualByComparingTo("40");
        assertThat(tasks.get(1).kpi()).isTrue(); // chỉ mục tiêu like vẫn là task KPI
        assertThat(tasks.get(1).achievedPercent()).isNull();
        assertThat(tasks.get(1).done()).isTrue();
        // Không có mục tiêu (response cũ không có trường KPI) → task chấm tay.
        assertThat(tasks.get(2).kpi()).isFalse();
        assertThat(tasks.get(2).achievedPercent()).isNull();
        assertThat(tasks.get(2).score()).isEqualTo(7);
    }

    private static String campaignJson(UUID id, String status, String audit) {
        return """
                {"id":"%s","code":"CMP-1","businessId":"%s","name":"X","status":"%s","budget":100000,
                 "paymentModel":"FIXED","acceptedKocQty":1%s}
                """.formatted(id, UUID.randomUUID(), status, audit == null ? "" : ",\"audit\":" + audit);
    }

    @Test
    void endedAtIsLastUpdateOnlyWhenCampaignEnded() throws IOException {
        UUID id = UUID.randomUUID();
        String audit = "{\"createdAt\":\"2026-10-01T00:00:00Z\",\"updatedAt\":\"2026-11-20T08:30:00Z\"}";
        for (String status : List.of("COMPLETED", "cancelled")) {
            var adapter = serving("/api/v1/campaigns/", campaignJson(id, status, audit));
            assertThat(adapter.campaign(id, "jwt").endedAt()).isEqualTo(Instant.parse("2026-11-20T08:30:00Z"));
            stop();
        }
        var active = serving("/api/v1/campaigns/", campaignJson(id, "ACTIVE", audit));
        assertThat(active.campaign(id, "jwt").endedAt()).isNull();
        stop();
        var noAudit = serving("/api/v1/campaigns/", campaignJson(id, "COMPLETED", null));
        assertThat(noAudit.campaign(id, "jwt").endedAt()).isNull();
        stop();
        var nullUpdated = serving("/api/v1/campaigns/", campaignJson(id, "COMPLETED", "{\"updatedAt\":null}"));
        assertThat(nullUpdated.campaign(id, "jwt").endedAt()).isNull();
        stop();
        var garbage = serving("/api/v1/campaigns/", campaignJson(id, "COMPLETED", "{\"updatedAt\":\"hôm qua\"}"));
        assertThat(garbage.campaign(id, "jwt").endedAt()).isNull();
    }
}
