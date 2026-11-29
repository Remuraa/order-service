package com.estudos.orderservice.web;

import com.estudos.orderservice.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Endpoints do Actuator: métricas expostas para o Prometheus e probes preservadas. */
@AutoConfigureMockMvc
class PrometheusEndpointIT extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void prometheusExposesHttpHistogramAndJvmMetricsWithApplicationTag() throws Exception {
        // a métrica HTTP só existe depois da primeira requisição
        mockMvc.perform(get("/api/v1/orders")).andExpect(status().isOk());

        String body = mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(body.lines())
                .anyMatch(line -> line.startsWith("http_server_requests_seconds_bucket{")
                        && line.contains("application=\"order-service\"")
                        && line.contains("uri=\"/api/v1/orders\"")
                        && line.contains("le=\"+Inf\""))
                // um bucket finito só aparece com o histograma habilitado
                .anyMatch(line -> line.startsWith("http_server_requests_seconds_bucket{")
                        && !line.contains("le=\"+Inf\""))
                .anyMatch(line -> line.startsWith("jvm_memory_used_bytes{")
                        && line.contains("application=\"order-service\"")
                        && line.contains("area=\"heap\""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness", "/actuator/info"})
    void existingEndpointsRemainExposed(String path) throws Exception {
        mockMvc.perform(get(path)).andExpect(status().isOk());
    }

    @Test
    void otherEndpointsRemainHidden() throws Exception {
        mockMvc.perform(get("/actuator/env")).andExpect(status().isNotFound());
    }
}
