package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.api.TransactionLoggingFilter;
import com.epam.gymcrm.exception.ResourceNotFoundException;
import com.epam.gymcrm.exception.WorkloadUnavailableException;
import com.epam.gymcrm.integration.reports.TrainerWorkloadResponse;
import com.epam.gymcrm.model.WorkloadOutboxEntry;
import com.epam.gymcrm.model.WorkloadOutboxEntry.Kind;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

@Component
@Profile("task2")
class WorkloadRestClient implements WorkloadReader {

    private static final Logger log = LoggerFactory.getLogger(WorkloadRestClient.class);

    private final RestClient http;
    private final WorkloadServiceTokens tokens;
    private final CircuitBreaker reads;
    private final CircuitBreaker writes;

    WorkloadRestClient(@Qualifier("workloadHttpClient") RestClient http, WorkloadServiceTokens tokens,
                       MeterRegistry meters) {
        this.http = http;
        this.tokens = tokens;
        this.reads = breaker("read", meters);
        this.writes = breaker("write", meters);
    }

    @Override
    public TrainerWorkloadResponse findWorkload(String trainerUsername, Integer year, Integer month) {
        return call(reads, () -> {
            var report = http.get().uri(uri -> {
                uri.path("/api/v1/reports/trainers/{trainerUsername}/workload");
                if (year != null) {
                    uri.queryParam("year", year);
                }
                if (month != null) {
                    uri.queryParam("month", month);
                }
                return uri.build(trainerUsername);
            }).headers(headers -> authorize(headers, "workload.read"))
                    .retrieve().onStatus(HttpStatusCode::isError, (request, response) -> {
                        if (response.getStatusCode().value() == 404) {
                            throw new ResourceNotFoundException("Trainer workload was not found");
                        }
                        throw downstream(response.getStatusCode());
                    }).body(TrainerWorkloadResponse.class);
            if (report == null || report.periods() == null || report.status() == null
                    || !"MINUTES".equals(report.unit()) || !trainerUsername.equals(report.trainerUsername())) {
                throw unavailable(HttpStatus.BAD_GATEWAY, true, "Workload returned an invalid report");
            }
            return report;
        });
    }

    void deliver(WorkloadOutboxEntry entry) {
        call(writes, () -> {
            if (entry.kind() == Kind.PROFILE) {
                return http.put().uri("/api/v1/trainers/{trainerUsername}/workload-profile", entry.trainerUsername())
                        .headers(headers -> authorize(headers, "workload.write"))
                        .body(new WorkloadPayloads.Profile(entry.trainerFirstName(), entry.trainerLastName(),
                                entry.active(), entry.id()))
                        .retrieve().onStatus(HttpStatusCode::isError, (request, response) -> {
                            throw downstream(response.getStatusCode());
                        }).toBodilessEntity();
            }
            var change = new WorkloadPayloads.Change(entry.trainingId(), entry.trainerUsername(),
                    entry.trainerFirstName(), entry.trainerLastName(), entry.active(), entry.trainingDate(),
                    entry.trainingDuration(), entry.kind().name());
            return http.post().uri("/api/v1/trainer-workload-changes").headers(headers -> {
                authorize(headers, "workload.write");
                headers.set("Idempotency-Key", entry.operationId());
            }).body(change).retrieve().onStatus(HttpStatusCode::isError, (request, response) -> {
                throw downstream(response.getStatusCode());
            }).toBodilessEntity();
        });
    }

    void replaceProjection(WorkloadPayloads.Snapshot snapshot) {
        call(writes, () -> http.post().uri("/api/v1/trainer-workload-snapshots")
                .headers(headers -> authorize(headers, "workload.rebuild"))
                .body(snapshot).retrieve().onStatus(HttpStatusCode::isError, (request, response) -> {
                    throw downstream(response.getStatusCode());
                }).toBodilessEntity());
    }

    private void authorize(org.springframework.http.HttpHeaders headers, String scope) {
        headers.setBearerAuth(tokens.issue(scope));
        String id = MDC.get(TransactionLoggingFilter.TRANSACTION_ID);
        headers.set(TransactionLoggingFilter.HEADER, id == null ? UUID.randomUUID().toString() : id);
    }

    private static CircuitBreaker breaker(String name, MeterRegistry meters) {
        var config = CircuitBreakerConfig.custom()
                .slidingWindowSize(10).minimumNumberOfCalls(3).failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(8)).permittedNumberOfCallsInHalfOpenState(1)
                .ignoreException(error -> error instanceof ResourceNotFoundException
                        || error instanceof WorkloadUnavailableException workload && !workload.retryable())
                .build();
        var circuit = CircuitBreaker.of("gym-workload-" + name, config);
        circuit.getEventPublisher().onStateTransition(event ->
                log.info("Workload circuit operation={} transition={}", name, event.getStateTransition()));
        io.micrometer.core.instrument.Gauge.builder("gym.workload.circuit.state", circuit,
                        current -> current.getState().getOrder())
                .tag("operation", name).register(meters);
        return circuit;
    }

    private static <T> T call(CircuitBreaker breaker, Supplier<T> request) {
        try {
            return breaker.executeSupplier(() -> {
                try {
                    return request.get();
                } catch (ResourceAccessException exception) {
                    if (hasTimeout(exception)) {
                        throw unavailable(HttpStatus.GATEWAY_TIMEOUT, true, "Workload request timed out");
                    }
                    throw unavailable(HttpStatus.SERVICE_UNAVAILABLE, true, "Workload is unavailable");
                } catch (RestClientException exception) {
                    throw unavailable(HttpStatus.BAD_GATEWAY, true, "Workload returned an invalid response");
                } catch (IllegalStateException exception) {
                    if (exception.getMessage() != null
                            && exception.getMessage().startsWith("No instances available for ")) {
                        throw unavailable(HttpStatus.SERVICE_UNAVAILABLE, true, "Workload is not registered");
                    }
                    throw exception;
                }
            });
        } catch (CallNotPermittedException exception) {
            throw unavailable(HttpStatus.SERVICE_UNAVAILABLE, true, "Workload circuit is open");
        }
    }

    private static boolean hasTimeout(Throwable throwable) {
        for (Throwable cause = throwable; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private static WorkloadUnavailableException downstream(HttpStatusCode status) {
        if (status.value() == 503 || status.value() == 429) {
            return unavailable(HttpStatus.SERVICE_UNAVAILABLE, true, "Workload is temporarily unavailable");
        }
        if (status.value() == 504) {
            return unavailable(HttpStatus.GATEWAY_TIMEOUT, true, "Workload request timed out");
        }
        return unavailable(HttpStatus.BAD_GATEWAY, status.is5xxServerError(),
                "Workload rejected the request (HTTP " + status.value() + ")");
    }

    private static WorkloadUnavailableException unavailable(HttpStatus status, boolean retryable, String message) {
        return new WorkloadUnavailableException(status, retryable, message);
    }
}
