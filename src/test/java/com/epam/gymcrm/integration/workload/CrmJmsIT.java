
package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.exception.WorkloadUnavailableException;
import com.epam.gymcrm.service.TraineeService;
import com.epam.gymcrm.service.TrainerService;
import com.epam.gymcrm.service.TrainingService;
import jakarta.jms.Message;
import jakarta.jms.TextMessage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@ActiveProfiles({"test", "workload"})
@SpringBootTest(properties = {"eureka.client.enabled=false", "gym.messaging.request-timeout=2s"})
class CrmJmsIT {

    @Container
    static final GenericContainer<?> BROKER = ClassicBroker.container();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.activemq.broker-url", () -> ClassicBroker.url(BROKER));
        registry.add("spring.activemq.user", () -> "crm");
        registry.add("spring.activemq.password", () -> ClassicBroker.PASSWORD);
    }

    @Autowired
    private WorkloadReader reader;
    @Autowired
    private TrainerService trainers;
    @Autowired
    private TraineeService trainees;
    @Autowired
    private TrainingService trainings;
    private final JsonMapper json = JsonMapper.shared();

    @Test
    void correlatesAnaAndLuzRepliesInReverseArrivalOrder() throws Exception {
        JmsTemplate operator = ClassicBroker.operator(BROKER);
        try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
            var firstReply = callers.submit(() -> reader.findWorkload("ana.rojas", 2026, 10));
            Message first = operator.receive("workload.queries");
            assertThat(first).isNotNull();
            var secondReply = callers.submit(() -> reader.findWorkload("luz.castro", null, null));
            Message second = operator.receive("workload.queries");
            assertThat(second).isNotNull();
            assertThat(first.getJMSCorrelationID()).isNotEqualTo(second.getJMSCorrelationID());
            reply(operator, second, "luz.castro", "Luz", "Castro");
            reply(operator, first, "ana.rojas", "Ana", "Rojas");
            assertThat(secondReply.get(5, TimeUnit.SECONDS).trainerUsername()).isEqualTo("luz.castro");
            var report = firstReply.get(5, TimeUnit.SECONDS);
            assertThat(report.trainerUsername()).isEqualTo("ana.rojas");
            assertThat(report.periods().getFirst().trainingHours()).isEqualByComparingTo("2.75");
        }
        assertThatThrownBy(() -> reader.findWorkload("ana.rojas", null, null))
                .isInstanceOfSatisfying(WorkloadUnavailableException.class,
                        error -> assertThat(error.status()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT));
    }

    @Test
    void publishesAnaCommittedClassAfterBrokerRestart() throws Exception {
        var trainer = trainers.registerTrainer("Ana", "Rojas", "FITNESS").username();
        var trainee = trainees.registerTrainee("Luz", "Castro", null, null).username();
        var docker = BROKER.getDockerClient();
        docker.stopContainerCmd(BROKER.getContainerId()).exec();
        try {
            var saved = trainings.createTraining(trainee, trainer, "Training", LocalDate.of(2026, 10, 20), 45);
            assertThat(trainings.selectTraineeTrainings(trainee, null, null, null, null))
                    .anyMatch(training -> training.getId().equals(saved.getId()));
            assertThatThrownBy(() -> reader.findWorkload(trainer, null, null))
                    .isInstanceOfSatisfying(WorkloadUnavailableException.class,
                            error -> assertThat(error.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        } finally {
            docker.startContainerCmd(BROKER.getContainerId()).exec();
        }

        var operator = ClassicBroker.operator(BROKER);
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(20).toNanos();
        while (System.nanoTime() < deadline) {
            try {
                var message = (TextMessage) operator.receive("workload.changes");
                if (message == null) {
                    continue;
                }
                var body = json.readTree(message.getText());
                if (body.path("change").path("trainingDuration").asInt(-1) == 45) {
                    assertThat(message.getStringProperty("operationId")).isEqualTo(body.path("operationId").stringValue());
                    return;
                }
            } catch (org.springframework.jms.JmsException exception) {
                Thread.sleep(200);
            }
        }
        throw new AssertionError("Committed class did not reach ActiveMQ after restart");
    }

    private static void reply(JmsTemplate operator, Message request, String username, String firstName,
                              String lastName) throws Exception {
        String correlationId = request.getJMSCorrelationID();
        String body = """
                {"status":200,"body":{"trainerUsername":"%s","firstName":"%s","lastName":"%s","status":"ACTIVE",
                "unit":"MINUTES","periods":[{"year":2026,"month":10,"trainingDuration":165,"trainingHours":2.75}]}}
                """.formatted(username, firstName, lastName);
        operator.send(request.getJMSReplyTo(), session -> {
            var message = session.createTextMessage(body);
            message.setJMSCorrelationID(correlationId);
            return message;
        });
    }
}
