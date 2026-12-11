
package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.exception.ReportsUnavailableException;
import com.epam.gymcrm.exception.ResourceNotFoundException;
import com.epam.gymcrm.exception.WorkloadUnavailableException;
import com.epam.gymcrm.api.TransactionLoggingFilter;
import com.epam.gymcrm.integration.reports.EventType;
import com.epam.gymcrm.integration.reports.TrainerStatus;
import com.epam.gymcrm.integration.reports.TrainerWorkloadEvent;
import com.epam.gymcrm.integration.reports.TrainerWorkloadResponse;
import com.epam.gymcrm.model.WorkloadOutboxEntry;
import com.epam.gymcrm.model.WorkloadOutboxEntry.Kind;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.JMSException;
import jakarta.jms.TextMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.HttpStatus;
import org.springframework.jms.JmsException;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.UUID;

@Component
@EnableScheduling
@ConditionalOnExpression("${gym.integrations.reports.enabled:false} || ${gym.integrations.workload.enabled:false}")
class WorkloadJmsClient implements WorkloadReader {

    private static final Logger log = LoggerFactory.getLogger(WorkloadJmsClient.class);

    private final JmsTemplate publisher;
    private final JmsTemplate requests;
    private final ObjectMapper json;
    private final boolean workloadMode;
    private final String changes;
    private final String queries;
    private final String rebuild;

    WorkloadJmsClient(JmsTemplate publisher, ConnectionFactory connections, ObjectMapper json,
            @Value("${gym.integrations.workload.enabled:false}") boolean workloadMode,
            @Value("${gym.integrations.reports.enabled:false}") boolean reportsMode,
            @Value("${gym.messaging.workload-changes-queue:workload.changes}") String workloadChanges,
            @Value("${gym.messaging.trainer-workload-queue:trainer.workload}") String reportsChanges,
            @Value("${gym.messaging.workload-queries-queue:workload.queries}") String workloadQueries,
            @Value("${gym.messaging.reports-queries-queue:reports.queries}") String reportsQueries,
            @Value("${gym.messaging.workload-rebuild-queue:workload.rebuild}") String workloadRebuild,
            @Value("${gym.messaging.reports-rebuild-queue:reports.rebuild}") String reportsRebuild,
            @Value("${gym.messaging.request-timeout:3s}") Duration timeout) {
        if (workloadMode == reportsMode || timeout.toMillis() < 1) {
            throw new IllegalArgumentException("Configure one JMS integration mode and a positive request timeout");
        }
        this.publisher = publisher;
        this.requests = new JmsTemplate(connections);
        this.requests.setReceiveTimeout(timeout.toMillis());
        this.requests.setTimeToLive(timeout.toMillis());
        this.requests.setExplicitQosEnabled(true);
        this.json = json;
        this.workloadMode = workloadMode;
        this.changes = workloadMode ? workloadChanges : reportsChanges;
        this.queries = workloadMode ? workloadQueries : reportsQueries;
        this.rebuild = workloadMode ? workloadRebuild : reportsRebuild;
    }

    void deliver(WorkloadOutboxEntry entry) {
        String body = json.writeValueAsString(workloadMode ? workloadCommand(entry) : reportEvent(entry));
        publisher.send(changes, session -> {
            var message = session.createTextMessage(body);
            message.setStringProperty("operationId", entry.operationId());
            if (!workloadMode) {
                message.setStringProperty("_type", TrainerWorkloadEvent.JMS_TYPE);
                message.setLongProperty("sequence", entry.id());
                message.setStringProperty("transactionId", entry.transactionId());
                if (entry.trainingId() != null) {
                    message.setLongProperty("trainingId", entry.trainingId());
                }
            }
            return message;
        });
    }

    private static WorkloadPayloads.Command workloadCommand(WorkloadOutboxEntry entry) {
        UUID id = UUID.fromString(entry.operationId());
        if (entry.kind() == Kind.PROFILE) {
            return new WorkloadPayloads.Command(id, entry.id(), null, entry.trainerUsername(),
                    new WorkloadPayloads.Profile(entry.trainerFirstName(), entry.trainerLastName(),
                            entry.active(), entry.id()));
        }
        return new WorkloadPayloads.Command(id, entry.id(),
                new WorkloadPayloads.Change(entry.trainingId(), entry.trainerUsername(), entry.trainerFirstName(),
                        entry.trainerLastName(), entry.active(), entry.trainingDate(),
                        entry.trainingDuration(), entry.kind().name()), null, null);
    }

    private static TrainerWorkloadEvent reportEvent(WorkloadOutboxEntry entry) {
        EventType type = switch (entry.kind()) {
            case REPORT_ADD -> EventType.TRAINING_ADDED;
            case REPORT_DELETE -> EventType.TRAINING_CANCELLED;
            case REPORT_PROFILE -> EventType.TRAINER_STATUS_CHANGED;
            default -> throw new IllegalArgumentException("Outbox row does not belong to Reports");
        };
        return new TrainerWorkloadEvent(UUID.fromString(entry.operationId()), type, entry.id(),
                UUID.fromString(entry.transactionId()),
                entry.trainerUsername(), entry.trainerFirstName(), entry.trainerLastName(),
                entry.active() ? TrainerStatus.ACTIVE : TrainerStatus.INACTIVE,
                entry.trainingId(), entry.trainingDate(), entry.trainingDuration(),
                entry.kind() == Kind.REPORT_PROFILE ? entry.id() : null);
    }

    @Override
    public TrainerWorkloadResponse findWorkload(String trainerUsername, Integer year, Integer month) {
        return request(queries, new WorkloadPayloads.Query(trainerUsername, year, month), TrainerWorkloadResponse.class);
    }

    void replaceProjection(WorkloadPayloads.Rebuild payload) {
        var ack = request(rebuild, payload, WorkloadPayloads.Acknowledgement.class);
        if (!payload.rebuildId().equals(ack.rebuildId()) || !Long.valueOf(payload.cutoff()).equals(ack.cutoff())) {
            throw unavailable(HttpStatus.BAD_GATEWAY, "Rebuild acknowledgement did not match the requested cut");
        }
        log.info("JMS queue={} rebuildId={} cutoff={} result=confirmed", rebuild, payload.rebuildId(), payload.cutoff());
    }

    private <T> T request(String queue, Object payload, Class<T> responseType) {
        String correlationId = UUID.randomUUID().toString();
        try {
            String body = json.writeValueAsString(payload);
            var received = requests.sendAndReceive(queue, session -> {
                var message = session.createTextMessage(body);
                message.setJMSCorrelationID(correlationId);
                String transactionId = MDC.get(TransactionLoggingFilter.LOG_ID);
                if (!workloadMode && transactionId != null) {
                    message.setStringProperty("transactionId", transactionId);
                }
                return message;
            });
            if (received == null) {
                log.warn("JMS queue={} correlationId={} result=failed reason=TIMEOUT", queue, correlationId);
                throw unavailable(HttpStatus.GATEWAY_TIMEOUT, "Workload request timed out");
            }
            if (!(received instanceof TextMessage response) || !correlationId.equals(response.getJMSCorrelationID())) {
                throw unavailable(HttpStatus.BAD_GATEWAY, "Workload returned an invalid response");
            }
            JsonNode reply = json.readTree(response.getText());
            JsonNode statusCode = reply.path("status");
            int status = statusCode.isIntegralNumber() ? statusCode.intValue() : 0;
            log.info("JMS queue={} correlationId={} status={}", queue, correlationId, status);
            return switch (status) {
                case 200 -> {
                    T result = json.treeToValue(reply.path("body"), responseType);
                    if (result == null) {
                        throw unavailable(HttpStatus.BAD_GATEWAY, "Workload returned an invalid response");
                    }
                    yield result;
                }
                case 400 -> throw new IllegalArgumentException("Check the workload filters and request fields.");
                case 404 -> throw new ResourceNotFoundException("No workload report was found for this trainer.");
                case 503 -> throw unavailable(HttpStatus.SERVICE_UNAVAILABLE, "Workload is temporarily unavailable");
                default -> throw unavailable(HttpStatus.BAD_GATEWAY, "Workload rejected the request");
            };
        } catch (JmsException | JMSException exception) {
            log.warn("JMS queue={} correlationId={} result=failed reason=BROKER_UNAVAILABLE", queue, correlationId);
            throw unavailable(HttpStatus.SERVICE_UNAVAILABLE, "Workload is temporarily unavailable");
        } catch (JacksonException exception) {
            log.warn("JMS queue={} correlationId={} result=failed reason=INVALID_RESPONSE", queue, correlationId);
            throw unavailable(HttpStatus.BAD_GATEWAY, "Workload returned an invalid response");
        }
    }

    private RuntimeException unavailable(HttpStatus status, String message) {
        return workloadMode ? new WorkloadUnavailableException(status, true, message)
                : new ReportsUnavailableException("gym-reports is unavailable", null);
    }
}
