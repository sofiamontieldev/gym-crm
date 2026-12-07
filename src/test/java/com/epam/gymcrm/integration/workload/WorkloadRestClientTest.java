package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.exception.ResourceNotFoundException;
import com.epam.gymcrm.exception.WorkloadUnavailableException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class WorkloadRestClientTest {

    private static final String URI = "http://gym-workload/api/v1/reports/trainers/ana/workload";
    private MockRestServiceServer server;
    private WorkloadRestClient client;

    @BeforeEach
    void client() {
        var builder = RestClient.builder().baseUrl("http://gym-workload");
        server = MockRestServiceServer.bindTo(builder).build();
        var tokens = mock(WorkloadServiceTokens.class);
        when(tokens.issue("workload.read")).thenReturn("service-token");
        client = new WorkloadRestClient(builder.build(), tokens, new SimpleMeterRegistry());
    }

    @Test
    void preservesClientErrorsAndPropagatesServiceIdentityAndCorrelation() {
        server.expect(requestTo(URI)).andExpect(header("Authorization", "Bearer service-token"))
                .andExpect(header("X-Transaction-Id", "read-123")).andRespond(withStatus(HttpStatus.NOT_FOUND));
        MDC.put("transactionId", "read-123");
        try {
            assertThatThrownBy(() -> client.findWorkload("ana", null, null))
                    .isInstanceOf(ResourceNotFoundException.class);
        } finally {
            MDC.remove("transactionId");
        }
        assertThat(circuit().getMetrics().getNumberOfBufferedCalls()).isZero();
        server.verify();
    }

    @Test
    void mapsTimeoutOpensCircuitAndClosesAfterAHalfOpenProbe() {
        for (int i = 0; i < 3; i++) {
            server.expect(requestTo(URI)).andRespond(withException(new SocketTimeoutException("slow")));
        }
        server.expect(requestTo(URI)).andRespond(withSuccess("""
                {"trainerUsername":"ana","firstName":"Ana","lastName":"Coach","status":"ACTIVE",
                 "unit":"MINUTES","periods":[]}
                """, MediaType.APPLICATION_JSON));
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> client.findWorkload("ana", null, null))
                    .isInstanceOfSatisfying(WorkloadUnavailableException.class,
                            exception -> assertThat(exception.status()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT));
        }
        assertThat(circuit().getState()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThatThrownBy(() -> client.findWorkload("ana", null, null))
                .isInstanceOfSatisfying(WorkloadUnavailableException.class,
                        exception -> assertThat(exception.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        circuit().transitionToHalfOpenState();
        assertThat(client.findWorkload("ana", null, null).trainerUsername()).isEqualTo("ana");
        assertThat(circuit().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        server.verify();
    }

    private CircuitBreaker circuit() {
        return (CircuitBreaker) ReflectionTestUtils.getField(client, "reads");
    }
}
