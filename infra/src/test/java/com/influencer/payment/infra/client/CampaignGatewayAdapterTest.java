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
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/api/v1/workspaces/", exchange -> {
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
}
