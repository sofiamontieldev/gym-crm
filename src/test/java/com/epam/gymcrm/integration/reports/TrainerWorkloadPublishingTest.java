package com.epam.gymcrm.integration.reports;

import com.epam.gymcrm.config.ActiveMqConfig;
import jakarta.jms.JMSException;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jms.core.JmsTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TrainerWorkloadPublishingTest {

    private final TrainerWorkloadEvent event = new TrainerWorkloadEvent(
            UUID.randomUUID(), EventType.TRAINING_ADDED, "Andres.Gomez", "Andres", "Gomez",
            TrainerStatus.ACTIVE, LocalDate.of(2026, 10, 20), 60);

    @Test
    void publishesToConfiguredQueueOnlyWhenAfterCommitListenerRuns() {
        JmsTemplate jmsTemplate = mock(JmsTemplate.class);
        ActiveMqTrainerWorkloadMessagePublisher publisher =
                new ActiveMqTrainerWorkloadMessagePublisher(jmsTemplate, "trainer.workload");
        TrainerWorkloadOutboundListener listener = new TrainerWorkloadOutboundListener(publisher);

        listener.afterCommit(event);

        verify(jmsTemplate).convertAndSend("trainer.workload", event);
    }

    @Test
    void sendsTheJsonFormatExpectedByGymReports() throws JMSException {
        Session session = mock(Session.class);
        TextMessage message = mock(TextMessage.class);
        when(session.createTextMessage(anyString())).thenReturn(message);
        JsonMapper mapper = JsonMapper.shared();

        new ActiveMqConfig().trainerWorkloadMessageConverter(mapper).toMessage(event, session);

        verify(message).setStringProperty("_type", "trainer-workload-v1");
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(session).createTextMessage(json.capture());
        JsonNode body = mapper.readTree(json.getValue());
        assertEquals("TRAINING_ADDED", body.path("eventType").stringValue());
        assertEquals("2026-10-20", body.path("trainingDate").stringValue());
        assertEquals(60, body.path("trainingDuration").intValue());
    }
}
