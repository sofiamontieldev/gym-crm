
package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.api.TransactionLoggingFilter;
import com.epam.gymcrm.exception.ReportsUnavailableException;
import com.epam.gymcrm.exception.ResourceNotFoundException;
import com.epam.gymcrm.exception.WorkloadUnavailableException;
import com.epam.gymcrm.model.WorkloadOutboxEntry;
import com.epam.gymcrm.model.WorkloadOutboxEntry.Kind;
import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.JMSException;
import jakarta.jms.MessageConsumer;
import jakarta.jms.MessageProducer;
import jakarta.jms.Queue;
import jakarta.jms.Session;
import jakarta.jms.TemporaryQueue;
import jakarta.jms.TextMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.jms.core.MessageCreator;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkloadJmsClientTest {

    private final JsonMapper json = JsonMapper.shared();
    private final JmsTemplate publisher = mock(JmsTemplate.class);
    private final ConnectionFactory connections = mock(ConnectionFactory.class);
    private final Session session = mock(Session.class);
    private final TextMessage request = mock(TextMessage.class);
    private final TextMessage response = mock(TextMessage.class);
    private final MessageConsumer consumer = mock(MessageConsumer.class);
    private String correlationId;

    @BeforeEach
    void jms() throws Exception {
        var connection = mock(Connection.class);
        var destination = mock(Queue.class);
        var replyTo = mock(TemporaryQueue.class);
        when(connections.createConnection()).thenReturn(connection);
        when(connection.createSession(false, Session.AUTO_ACKNOWLEDGE)).thenReturn(session);
        when(session.createQueue(anyString())).thenReturn(destination);
        when(session.createTemporaryQueue()).thenReturn(replyTo);
        when(session.createProducer(destination)).thenReturn(mock(MessageProducer.class));
        when(session.createConsumer(replyTo)).thenReturn(consumer);
        when(session.createConsumer(eq(replyTo), anyString())).thenReturn(consumer);
        when(session.createTextMessage(anyString())).thenReturn(request);
        org.mockito.Mockito.doAnswer(call -> {
            correlationId = call.getArgument(0);
            return null;
        }).when(request).setJMSCorrelationID(anyString());
        when(response.getJMSCorrelationID()).thenAnswer(call -> correlationId);
    }

    @Test
    void readsAnaWorkloadWithHoursAndCorrelation() throws Exception {
        response("""
                {"status":200,"body":{"trainerUsername":"ana.rojas","firstName":"Ana","lastName":"Rojas","status":"ACTIVE",
                "unit":"MINUTES","periods":[{"year":2026,"month":10,"trainingDuration":165,"trainingHours":2.75}]}}
                """);
        var report = client(true).findWorkload("ana.rojas", 2026, 10);
        assertThat(report.periods().getFirst().trainingHours()).isEqualByComparingTo("2.75");
        assertThat(UUID.fromString(correlationId)).isNotNull();
        verify(session).createQueue("workload.queries");
    }

    @Test
    void mapsLuzMissingReportAndReportsBrokerFailure() throws Exception {
        response("{\"status\":404}");
        var client = client(false);
        assertThatThrownBy(() -> client.findWorkload("luz.castro", null, null))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(session).createQueue("reports.queries");
        when(connections.createConnection()).thenThrow(new JMSException("secret broker detail"));
        assertThatThrownBy(() -> client.findWorkload("luz.castro", null, null))
                .isInstanceOf(ReportsUnavailableException.class)
                .hasMessage("gym-reports is unavailable");
    }

    @ParameterizedTest
    @CsvSource({"false,reports.queries", "true,workload.queries"})
    void propagatesOnlyTheInternalTraceOnReportsQueries(boolean workloadMode, String queue) throws Exception {
        String transactionId = UUID.randomUUID().toString();
        response("{\"status\":404}");
        try {
            MDC.put(TransactionLoggingFilter.TRANSACTION_ID, "client-reference");
            MDC.put(TransactionLoggingFilter.LOG_ID, transactionId);
            var client = client(workloadMode);
            assertThatThrownBy(() -> client.findWorkload("luz.castro", null, null))
                    .isInstanceOf(ResourceNotFoundException.class);
        } finally {
            MDC.remove(TransactionLoggingFilter.TRANSACTION_ID);
            MDC.remove(TransactionLoggingFilter.LOG_ID);
        }

        verify(session).createQueue(queue);
        verify(request, never()).setStringProperty("transactionId", "client-reference");
        if (workloadMode) {
            verify(request, never()).setStringProperty(eq("transactionId"), anyString());
        } else {
            verify(request).setStringProperty("transactionId", transactionId);
        }
        assertThat(correlationId).isNotEqualTo(transactionId);
        verify(request).setJMSCorrelationID(correlationId);
    }

    @Test
    void distinguishesWorkloadTimeoutAndInvalidResponse() throws Exception {
        var client = client(true);
        assertThatThrownBy(() -> client.findWorkload("ana.rojas", null, null))
                .isInstanceOfSatisfying(WorkloadUnavailableException.class,
                        unavailable -> assertThat(unavailable.status()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT));
        for (String invalid : List.of("{", "{}", "{\"status\":\"200\"}")) {
            response(invalid);
            assertThatThrownBy(() -> client.findWorkload("ana.rojas", null, null))
                    .isInstanceOfSatisfying(WorkloadUnavailableException.class,
                            unavailable -> assertThat(unavailable.status()).isEqualTo(HttpStatus.BAD_GATEWAY));
        }
    }

    @Test
    void checksBothFieldsOfTheRebuildAcknowledgement() throws Exception {
        var client = client(true);
        var id = UUID.randomUUID();
        var rebuild = new WorkloadPayloads.Rebuild(id, 0, new WorkloadPayloads.Snapshot(List.of(), List.of()));
        response("{\"status\":200,\"body\":{\"rebuildId\":\"" + id + "\",\"cutoff\":0}}");
        client.replaceProjection(rebuild);
        response("{\"status\":200,\"body\":{\"rebuildId\":\"" + id + "\",\"cutoff\":1}}");
        assertThatThrownBy(() -> client.replaceProjection(rebuild))
                .isInstanceOf(WorkloadUnavailableException.class).hasMessageContaining("did not match");
    }

    @ParameterizedTest
    @CsvSource({"REPORT_ADD,TRAINING_ADDED", "REPORT_DELETE,TRAINING_CANCELLED",
            "REPORT_PROFILE,TRAINER_STATUS_CHANGED"})
    void publishesReportsV2WithTheStoredIdentity(Kind kind, String eventType) throws Exception {
        var entry = mock(WorkloadOutboxEntry.class);
        var id = UUID.randomUUID().toString();
        var transaction = UUID.randomUUID().toString();
        when(entry.id()).thenReturn(12L);
        when(entry.operationId()).thenReturn(id);
        when(entry.transactionId()).thenReturn(transaction);
        when(entry.kind()).thenReturn(kind);
        when(entry.trainerUsername()).thenReturn("ana.rojas");
        when(entry.trainerFirstName()).thenReturn("Ana");
        when(entry.trainerLastName()).thenReturn("Rojas");
        if (kind != Kind.REPORT_PROFILE) {
            when(entry.trainingId()).thenReturn(4L);
            when(entry.trainingDate()).thenReturn(LocalDate.of(2026, 10, 20));
            when(entry.trainingDuration()).thenReturn(45);
        } else {
            when(entry.trainingId()).thenReturn(null);
            when(entry.trainingDuration()).thenReturn(null);
        }
        client(false).deliver(entry);
        var creator = ArgumentCaptor.forClass(MessageCreator.class);
        verify(publisher).send(eq("trainer.workload"), creator.capture());
        creator.getValue().createMessage(session);
        verify(request).setStringProperty("_type", "trainer-workload-v2");
        verify(request).setStringProperty("operationId", id);
        verify(request).setLongProperty("sequence", 12L);
        verify(request).setStringProperty("transactionId", transaction);
        var body = ArgumentCaptor.forClass(String.class);
        verify(session).createTextMessage(body.capture());
        var payload = json.readTree(body.getValue());
        assertThat(payload.path("eventId").asString()).isEqualTo(id);
        assertThat(payload.path("eventType").asString()).isEqualTo(eventType);
        assertThat(payload.path("sequence").longValue()).isEqualTo(12L);
        assertThat(payload.path("transactionId").asString()).isEqualTo(transaction);
        if (kind == Kind.REPORT_PROFILE) {
            assertThat(payload.path("profileRevision").longValue()).isEqualTo(12L);
            assertThat(payload.has("trainingDate")).isFalse();
            assertThat(payload.has("trainingDuration")).isFalse();
            assertThat(payload.has("trainingId")).isFalse();
            verify(request, never()).setLongProperty(eq("trainingId"), org.mockito.ArgumentMatchers.anyLong());
        } else {
            verify(request).setLongProperty("trainingId", 4L);
            assertThat(payload.path("trainingId").longValue()).isEqualTo(4L);
            assertThat(payload.path("trainingDate").asString()).isEqualTo("2026-10-20");
            assertThat(payload.path("trainingDuration").intValue()).isEqualTo(45);
            assertThat(payload.has("profileRevision")).isFalse();
        }
    }

    @Test
    void publishesLuzProfileUsingItsStoredSequence() throws Exception {
        var entry = mock(WorkloadOutboxEntry.class);
        var id = UUID.randomUUID();
        when(entry.id()).thenReturn(12L);
        when(entry.operationId()).thenReturn(id.toString());
        when(entry.kind()).thenReturn(Kind.PROFILE);
        when(entry.trainerUsername()).thenReturn("luz.castro");
        when(entry.trainerFirstName()).thenReturn("Luz");
        when(entry.trainerLastName()).thenReturn("Castro");
        client(true).deliver(entry);
        var creator = ArgumentCaptor.forClass(MessageCreator.class);
        verify(publisher).send(eq("workload.changes"), creator.capture());
        creator.getValue().createMessage(session);
        var body = ArgumentCaptor.forClass(String.class);
        verify(session).createTextMessage(body.capture());
        var payload = json.readTree(body.getValue());
        assertThat(payload.path("operationId").asString()).isEqualTo(id.toString());
        assertThat(payload.path("sequence").longValue()).isEqualTo(12);
        assertThat(payload.path("profile").path("revision").longValue()).isEqualTo(12);
    }

    private WorkloadJmsClient client(boolean workloadMode) {
        return new WorkloadJmsClient(publisher, connections, json, workloadMode, !workloadMode,
                "workload.changes", "trainer.workload", "workload.queries", "reports.queries",
                "workload.rebuild", "reports.rebuild", Duration.ofMillis(500));
    }

    private void response(String body) throws Exception {
        when(consumer.receive(500)).thenReturn(response);
        when(response.getText()).thenReturn(body);
    }
}
