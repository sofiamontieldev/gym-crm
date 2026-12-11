package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.api.TransactionLoggingFilter;
import com.epam.gymcrm.integration.reports.TrainerWorkloadResponse;
import com.epam.gymcrm.integration.reports.EventType;
import com.epam.gymcrm.integration.reports.TrainerStatus;
import com.epam.gymcrm.integration.reports.TrainerWorkloadEvent;
import com.epam.gymcrm.exception.ForbiddenException;
import com.epam.gymcrm.service.TraineeService;
import com.epam.gymcrm.service.TrainerService;
import com.epam.gymcrm.service.TrainingService;
import jakarta.jms.TextMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@EnabledIfSystemProperty(named = "gym.reports.jar", matches = ".+")
@ExtendWith(OutputCaptureExtension.class)
@ActiveProfiles("test")
@SpringBootTest(properties = {"gym.integrations.reports.enabled=true", "eureka.client.enabled=false",
        "gym.workload.background-delivery=false", "gym.messaging.request-timeout=2s",
        "gym.workload.rebuild-key=local-only-rebuild-key-integration",
        "spring.jpa.hibernate.ddl-auto=update"})
class CrmReportsJmsIT {

    private static final String CHANGES = "trainer.workload";
    private static final String DLQ = "DLQ." + CHANGES;
    private static final String OUTBOX_DB = "gymcrm";
    private static final String OUTBOX_USER = "crm_fixture";
    private static final String PASSWORD = ClassicBroker.PASSWORD;
    private static final LocalDate DATE = LocalDate.of(2026, 10, 20);
    private static final Duration WAIT = Duration.ofSeconds(20);

    @Container
    static final GenericContainer<?> BROKER = ClassicBroker.container();

    @Container
    static final GenericContainer<?> MYSQL = new GenericContainer<>("mysql:8.4")
            .withEnv("MYSQL_DATABASE", OUTBOX_DB).withEnv("MYSQL_USER", OUTBOX_USER)
            .withEnv("MYSQL_PASSWORD", PASSWORD).withEnv("MYSQL_ROOT_PASSWORD", PASSWORD)
            .withExposedPorts(3306).waitingFor(Wait.forLogMessage(".*ready for connections.*port: 3306.*\\n", 1));

    @Container
    static final MongoDBContainer MONGO = new MongoDBContainer("mongo:8.0");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.activemq.broker-url", () -> ClassicBroker.url(BROKER));
        registry.add("spring.activemq.user", () -> "crm");
        registry.add("spring.activemq.password", () -> PASSWORD);
        registry.add("spring.datasource.url", CrmReportsJmsIT::outboxUrl);
        registry.add("spring.datasource.username", () -> OUTBOX_USER);
        registry.add("spring.datasource.password", () -> PASSWORD);
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
    }

    @Autowired TrainerService trainers;
    @Autowired TraineeService trainees;
    @Autowired TrainingService trainings;
    @Autowired PlatformTransactionManager transactions;
    @Autowired WorkloadDispatcher dispatcher;
    @Autowired WorkloadReader reader;
    @Autowired WorkloadSnapshotSource snapshots;
    @Autowired WorkloadRebuildController rebuilds;
    @Autowired JdbcTemplate database;
    @TempDir Path temporary;

    private final JsonMapper json = JsonMapper.shared();

    @Test
    void capturesTheSameMySqlCutForConcurrentAgendaAndOutboxTransactions() throws Exception {
        var trainer = trainers.registerTrainer("Lucía", "Navarro", "FITNESS").username();
        var trainee = trainees.registerTrainee("Raúl", "Soto", null, null).username();
        var agendaWritten = new CountDownLatch(1);
        var captureStarted = new CountDownLatch(1);
        var commitAgenda = new CountDownLatch(1);
        var transaction = new TransactionTemplate(transactions);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var write = workers.submit(() -> transaction.execute(status -> {
                long trainingId = trainings.createTraining(trainee, trainer, "Concurrent", DATE, 45).getId();
                agendaWritten.countDown();
                await(commitAgenda);
                return trainingId;
            }));
            var capture = workers.submit(() -> {
                await(agendaWritten);
                captureStarted.countDown();
                return snapshots.capture();
            });
            try {
                await(captureStarted);
                assertThatThrownBy(() -> capture.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            } finally {
                commitAgenda.countDown();
            }
            long trainingId = write.get(10, TimeUnit.SECONDS);
            var cut = capture.get(10, TimeUnit.SECONDS);
            assertThat(cut.snapshot().trainings()).extracting(WorkloadPayloads.SnapshotTraining::trainingId)
                    .contains(trainingId);
            assertThat(cut.cutoff()).isGreaterThanOrEqualTo(outbox(trainingId).sequence());
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "gym.workload.jar", matches = ".+")
    void comparesTwoReportsReplicasWithWorkloadBeforeRetirement() throws Exception {
        String trainer = trainers.registerTrainer("Elena", "Vargas", "FITNESS").username();
        String other = trainers.registerTrainer("Mateo", "Moreno", "FITNESS").username();
        String retained = trainees.registerTrainee("Daniela", "Ruiz", null, null).username();
        String cancelled = trainees.registerTrainee("Andrés", "Silva", null, null).username();
        long keptId = trainings.createTraining(retained, trainer, "Retained", DATE, 60).getId();
        long cancelledId = trainings.createTraining(cancelled, trainer, "Cancelled", DATE, 45).getId();
        trainers.updateTrainer(other, "Mateo", "Moreno", false);
        var cut = snapshots.capture();
        UUID rebuildId = UUID.nameUUIDFromBytes(("workload-rebuild:" + cut.cutoff())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var snapshot = new WorkloadPayloads.Rebuild(rebuildId, cut.cutoff(), cut.snapshot());
        assertThat(cut.snapshot().trainings()).extracting(WorkloadPayloads.SnapshotTraining::trainingId)
                .contains(keptId, cancelledId);
        Outbox kept = outbox(keptId);
        database.update("update workload_outbox set delivery_state = 'PENDING' where id = ?", kept.sequence());

        var operator = ClassicBroker.operator(BROKER);
        Path firstLog = temporary.resolve("reports-one.log");
        Path secondLog = temporary.resolve("reports-two.log");
        Path workloadLog = temporary.resolve("workload.log");
        var processes = new ArrayList<Process>();
        try {
            processes.add(startReports(firstLog));
            processes.add(startReports(secondLog));
            processes.add(startReferenceWorkload(workloadLog));
            awaitReportsLog(processes.get(0), firstLog, "Started GymReportsApplication", Duration.ofSeconds(90));
            awaitReportsLog(processes.get(1), secondLog, "Started GymReportsApplication", Duration.ofSeconds(90));
            awaitReportsLog(processes.get(2), workloadLog, "Started GymWorkloadApplication", Duration.ofSeconds(90));
            assertThatThrownBy(() -> rebuilds.rebuild("invalid")).isInstanceOf(ForbiddenException.class);

            abandonReply(operator, "reports.rebuild", snapshot);
            awaitLogOnEitherReplica(firstLog, secondLog, "rebuildId=" + rebuildId + " cutoff=" + cut.cutoff());
            assertThat(outbox(keptId).state()).isEqualTo("PENDING");
            assertAcknowledgement(request(operator, "workload.rebuild", snapshot), snapshot);
            assertParity(operator, trainer, 105, "1.75", "ACTIVE");
            assertThat(rebuilds.rebuild("local-only-rebuild-key-integration")).containsKey("trainings");
            assertThat(outbox(keptId).state()).isEqualTo("SENT");
            assertParity(operator, other, 0, null, "INACTIVE");

            sendToBoth(operator, parityEvent(cut.cutoff() - 1, 1_000_001, trainer, EventType.TRAINING_ADDED, 99));
            sendToBoth(operator, parityEvent(cut.cutoff(), 1_000_002, trainer, EventType.TRAINING_ADDED, 99));
            var postCut = parityEvent(cut.cutoff() + 3, 1_000_003, trainer, EventType.TRAINING_ADDED, 30);
            sendToBoth(operator, postCut);
            sendToBoth(operator, postCut);
            assertParity(operator, trainer, 135, "2.25", "ACTIVE");

            trainees.deleteTrainee(cancelled);
            Outbox cancellation = outbox(cancelledId, "REPORT_DELETE");
            var cancel = new TrainerWorkloadEvent(UUID.fromString(cancellation.operationId()),
                    EventType.TRAINING_CANCELLED, cancellation.sequence(), UUID.fromString(cancellation.transactionId()),
                    trainer, "Elena", "Vargas", TrainerStatus.ACTIVE, cancelledId, DATE, 45, null);
            sendToBoth(operator, cancel);
            sendToBoth(operator, cancel);
            assertParity(operator, trainer, 90, "1.50", "ACTIVE");

            var old = new WorkloadPayloads.Rebuild(UUID.randomUUID(), cut.cutoff() - 1,
                    new WorkloadPayloads.Snapshot(List.of(), List.of()));
            for (String queue : List.of("reports.rebuild", "workload.rebuild")) {
                assertThat(request(operator, queue, old).path("status").asInt()).isEqualTo(409);
                assertAcknowledgement(request(operator, queue, snapshot), snapshot);
            }

            var wrongOwner = parityEvent(cut.cutoff() + 4, keptId, other, EventType.TRAINING_ADDED, 60);
            var reusedOperation = new TrainerWorkloadEvent(postCut.eventId(), EventType.TRAINING_ADDED,
                    cut.cutoff() + 5, postCut.transactionId(), other, "Mateo", "Moreno", TrainerStatus.INACTIVE,
                    1_000_004L, DATE, 30, null);
            sendToBoth(operator, wrongOwner);
            sendToBoth(operator, reusedOperation);
            UUID profileOperation = UUID.randomUUID();
            var profile = new TrainerWorkloadEvent(profileOperation, EventType.TRAINER_STATUS_CHANGED,
                    cut.cutoff() + 6, UUID.randomUUID(), other, "Mateo", "Moreno", TrainerStatus.ACTIVE,
                    null, null, null, cut.cutoff() + 6);
            sendToBoth(operator, profile);
            sendToBoth(operator, profile);
            assertParity(operator, other, 0, null, "ACTIVE");
            var profileCollision = new TrainerWorkloadEvent(profileOperation, EventType.TRAINING_ADDED,
                    cut.cutoff() + 7, UUID.randomUUID(), trainer, "Elena", "Vargas", TrainerStatus.ACTIVE,
                    1_000_005L, DATE, 35, null);
            sendToBoth(operator, profileCollision);
            for (String queue : List.of(DLQ, "DLQ.workload.changes")) {
                for (UUID operation : List.of(wrongOwner.eventId(), reusedOperation.eventId(), profileOperation)) {
                    var rejected = operator.receiveSelected(queue, "operationId = '" + operation + "'");
                    assertThat(rejected).as("%s %s", queue, operation).isNotNull();
                    assertThat(rejected.getStringProperty("failureReason")).isEqualTo("CONFLICT");
                }
            }
            assertParity(operator, trainer, 90, "1.50", "ACTIVE");
            assertParity(operator, other, 0, null, "ACTIVE");

            stop(processes.get(0));
            stop(processes.get(1));
            Path restartLog = temporary.resolve("reports-restarted.log");
            processes.add(startReports(restartLog));
            awaitReportsLog(processes.getLast(), restartLog, "Started GymReportsApplication", Duration.ofSeconds(90));
            assertAcknowledgement(request(operator, "reports.rebuild", snapshot), snapshot);
            assertParity(operator, trainer, 90, "1.50", "ACTIVE");
        } finally {
            for (Process process : processes) {
                stop(process);
            }
        }
    }

    private static TrainerWorkloadEvent parityEvent(long sequence, long trainingId, String trainer,
                                                     EventType type, int minutes) {
        boolean elena = trainer.equalsIgnoreCase("Elena.Vargas");
        return new TrainerWorkloadEvent(UUID.randomUUID(), type, sequence, UUID.randomUUID(), trainer,
                elena ? "Elena" : "Mateo", elena ? "Vargas" : "Moreno",
                elena ? TrainerStatus.ACTIVE : TrainerStatus.INACTIVE, trainingId, DATE, minutes, null);
    }

    private void sendToBoth(JmsTemplate operator, TrainerWorkloadEvent event) {
        operator.send(CHANGES, session -> {
            var message = session.createTextMessage(json.writeValueAsString(event));
            message.setStringProperty("_type", TrainerWorkloadEvent.JMS_TYPE);
            message.setStringProperty("operationId", event.eventId().toString());
            message.setStringProperty("transactionId", event.transactionId().toString());
            if (event.trainingId() != null) {
                message.setLongProperty("trainingId", event.trainingId());
            }
            message.setLongProperty("sequence", event.sequence());
            return message;
        });
        boolean active = event.trainerStatus() == TrainerStatus.ACTIVE;
        var command = event.eventType() == EventType.TRAINER_STATUS_CHANGED
                ? new WorkloadPayloads.Command(event.eventId(), event.sequence(), null, event.trainerUsername(),
                        new WorkloadPayloads.Profile(event.trainerFirstName(), event.trainerLastName(), active,
                                event.profileRevision()))
                : new WorkloadPayloads.Command(event.eventId(), event.sequence(), new WorkloadPayloads.Change(
                        event.trainingId(), event.trainerUsername(), event.trainerFirstName(), event.trainerLastName(),
                        active, event.trainingDate(), event.trainingDuration(),
                        event.eventType() == EventType.TRAINING_ADDED ? "ADD" : "DELETE"), null, null);
        operator.send("workload.changes", session -> session.createTextMessage(json.writeValueAsString(command)));
    }

    private JsonNode request(JmsTemplate operator, String queue, Object payload) throws Exception {
        String correlation = UUID.randomUUID().toString();
        var message = operator.sendAndReceive(queue, session -> {
            var request = session.createTextMessage(json.writeValueAsString(payload));
            request.setJMSCorrelationID(correlation);
            return request;
        });
        assertThat(message).as(queue).isInstanceOf(TextMessage.class);
        assertThat(message.getJMSCorrelationID()).isEqualTo(correlation);
        return json.readTree(((TextMessage) message).getText());
    }

    private void abandonReply(JmsTemplate operator, String queue, Object payload) throws Exception {
        try (var connection = operator.getConnectionFactory().createConnection();
             var session = connection.createSession()) {
            var temporaryReply = session.createTemporaryQueue();
            try (var producer = session.createProducer(session.createQueue(queue))) {
                var message = session.createTextMessage(json.writeValueAsString(payload));
                message.setJMSReplyTo(temporaryReply);
                message.setJMSCorrelationID(UUID.randomUUID().toString());
                producer.send(message);
            }
        }
    }

    private static void assertAcknowledgement(JsonNode reply, WorkloadPayloads.Rebuild request) {
        assertThat(reply.path("status").asInt()).isEqualTo(200);
        assertThat(reply.path("body").path("rebuildId").asString()).isEqualTo(request.rebuildId().toString());
        assertThat(reply.path("body").path("cutoff").asLong()).isEqualTo(request.cutoff());
    }

    private void assertParity(JmsTemplate operator, String trainer, long minutes, String hours, String profile)
            throws Exception {
        var report = awaitMinutes(trainer, minutes, profile);
        assertThat(report.status().name()).isEqualTo(profile);
        if (hours == null) {
            assertThat(report.periods()).isEmpty();
        } else {
            assertThat(report.periods().getFirst().trainingHours()).isEqualByComparingTo(hours);
        }
        var query = new WorkloadPayloads.Query(trainer, 2026, 10);
        long deadline = System.nanoTime() + WAIT.toNanos();
        TrainerWorkloadResponse reference = null;
        do {
            var reply = request(operator, "workload.queries", query);
            if (reply.path("status").asInt() == 200) {
                reference = json.treeToValue(reply.path("body"), TrainerWorkloadResponse.class);
                if (report.equals(reference)) {
                    return;
                }
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        assertThat(reference).isEqualTo(report);
    }

    private static void awaitLogOnEitherReplica(Path first, Path second, String content) throws Exception {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (System.nanoTime() < deadline) {
            if (Files.readString(first).contains(content) || Files.readString(second).contains(content)) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("No Reports replica logged " + content);
    }

    @Test
    void rollsBackBothAgendaAndOutboxForAnAdditionAndACancellation() {
        var trainer = trainers.registerTrainer("Mariana", "Vega", "FITNESS").username();
        var trainee = trainees.registerTrainee("Diego", "Ponce", null, null).username();
        var transaction = new TransactionTemplate(transactions);
        long rolledBackId = transaction.execute(status -> {
            var saved = trainings.createTraining(trainee, trainer, "Rollback", DATE, 45);
            assertThat(rowCount(saved.getId(), "REPORT_ADD")).isOne();
            status.setRollbackOnly();
            return saved.getId();
        });
        assertThat(rowCount(rolledBackId, "REPORT_ADD")).isZero();
        assertThat(trainings.selectTraineeTrainings(trainee, null, null, null, null)).isEmpty();

        var retained = trainings.createTraining(trainee, trainer, "Retained", DATE, 30);
        transaction.executeWithoutResult(status -> {
            trainees.deleteTrainee(trainee);
            assertThat(rowCount(retained.getId(), "REPORT_DELETE")).isOne();
            status.setRollbackOnly();
        });
        assertThat(rowCount(retained.getId(), "REPORT_DELETE")).isZero();
        assertThat(trainings.selectTraineeTrainings(trainee, null, null, null, null))
                .extracting(training -> training.getId()).containsExactly(retained.getId());
    }

    @Test
    void retainsTheReportsIdentityAcrossAnActualBrokerOutage() throws Exception {
        var trainer = trainers.registerTrainer("Cecilia", "Vargas", "FITNESS").username();
        var trainee = trainees.registerTrainee("Mateo", "Salazar", null, null).username();
        var docker = BROKER.getDockerClient();
        var container = BROKER.getContainerId();
        long trainingId;
        Outbox pending;
        docker.stopContainerCmd(container).exec();
        try {
            trainingId = trainings.createTraining(trainee, trainer, "Pending", DATE, 45).getId();
            assertThat(trainings.selectTraineeTrainings(trainee, null, null, null, null))
                    .extracting(training -> training.getId()).containsExactly(trainingId);
            assertThat(rowCount(trainingId, "REPORT_ADD")).isOne();
            pending = outbox(trainingId);
            assertThat(pending.state()).isEqualTo("PENDING");
            assertThat(pending.attempts()).isOne();
        } finally {
            docker.startContainerCmd(container).exec();
        }

        long deadline = System.nanoTime() + WAIT.toNanos();
        while (dispatcher.deliver(pending.sequence()) != WorkloadDispatcher.Result.SENT && System.nanoTime() < deadline) {
            Thread.sleep(200);
        }
        Outbox sent = outbox(trainingId);
        assertThat(sent).usingRecursiveComparison().ignoringFields("state", "attempts").isEqualTo(pending);
        assertThat(sent.state()).isEqualTo("SENT");
        assertThat(sent.attempts()).isGreaterThanOrEqualTo(2);
        var delivery = takeOperation(ClassicBroker.operator(BROKER), pending.operationId());
        assertThat(delivery.getStringProperty("_type")).isEqualTo("trainer-workload-v2");
        assertThat(delivery.getObjectProperty("trainingId")).isEqualTo(trainingId);
        assertThat(delivery.getObjectProperty("sequence")).isEqualTo(pending.sequence());
        assertThat(delivery.getStringProperty("transactionId")).isEqualTo(pending.transactionId());
        assertThat(json.readTree(delivery.getText()).path("eventId").asString()).isEqualTo(pending.operationId());
    }

    @Test
    void operatorStillReplaysWorkloadWithOnlyBrokerCredentials() throws Exception {
        String queue = "workload.changes";
        String dlq = "DLQ." + queue;
        var operator = ClassicBroker.operator(BROKER);
        var operationId = UUID.randomUUID().toString();
        String original = """
                {"operationId":"%s","sequence":9,"change":{"trainingId":1,"trainerUsername":"ana.rojas",
                "trainerFirstName":"Ana","trainerLastName":"Rojas","isActive":true,
                "trainingDate":"2026-10-20","actionType":"ADD"}}
                """.formatted(operationId);
        var corrected = (ObjectNode) json.readTree(original);
        ((ObjectNode) corrected.path("change")).put("trainingDuration", 45);
        Path file = Files.writeString(temporary.resolve("workload.json"), corrected.toString());
        operator.send(dlq, session -> {
            var message = session.createTextMessage(original);
            message.setStringProperty("operationId", operationId);
            return message;
        });

        String selector = "operationId = '" + operationId + "'";
        String id = operator.browseSelected(dlq, selector, (session, browser) -> {
            var messages = browser.getEnumeration();
            assertThat(messages.hasMoreElements()).isTrue();
            return ((TextMessage) messages.nextElement()).getJMSMessageID();
        });
        assertThat(replay(queue, id, file)).as("%s", operatorLog()).isZero();
        var restored = (TextMessage) operator.receiveSelected(queue, selector);
        assertThat(restored).isNotNull();
        assertThat(json.readTree(restored.getText())).isEqualTo(corrected);
        assertThat(restored.getStringProperty("operationId")).isEqualTo(operationId);
        assertThat(restored.propertyExists("_type")).isFalse();
        assertThat(restored.propertyExists("transactionId")).isFalse();
        boolean remains = Boolean.TRUE.equals(operator.browseSelected(dlq, selector,
                (session, browser) -> browser.getEnumeration().hasMoreElements()));
        assertThat(remains).isFalse();
    }

    @Test
    void recoversAnUnreadableEventOnceWithTheRealOperatorAndPreservesTracing(CapturedOutput crmLog) throws Exception {
        var trainer = trainers.registerTrainer("Ana", "Rojas", "FITNESS").username();
        var retained = trainees.registerTrainee("Luz", "Castro", null, null).username();
        var cancelled = trainees.registerTrainee("Sara", "Mora", null, null).username();
        trainings.createTraining(retained, trainer, "First", DATE, 60);
        trainings.createTraining(retained, trainer, "Second", DATE.plusDays(1), 60);
        Outbox operation = createTracedTraining(trainer, cancelled);
        var broker = ClassicBroker.operator(BROKER);
        var intact = takeOperation(broker, operation.operationId());
        String corrected = intact.getText();
        var correctedFile = Files.writeString(temporary.resolve("corrected.json"), corrected);
        assertThat(crmLog.getAll()).contains("[" + operation.transactionId() + "]",
                "operationId=" + operation.operationId() + " attempt=1 result=sent").doesNotContain("client-reference");

        Path reportLog = temporary.resolve("reports.log");
        var reports = startReports(reportLog);
        try {
            awaitReportsLog(reports, reportLog, "Started GymReportsApplication", Duration.ofSeconds(90));
            var baseline = awaitMinutes(trainer, 120);
            assertThat(baseline.periods().getFirst().trainingHours()).isEqualByComparingTo("2.00");

            String brokenId = quarantine(broker, intact, "{", intact.getLongProperty("trainingId"), "INVALID_JSON");
            var wrongJson = (ObjectNode) json.readTree(corrected);
            wrongJson.put("trainingDuration", 46);
            var wrong = Files.writeString(temporary.resolve("wrong.json"), wrongJson.toString());
            assertThat(replay(CHANGES, brokenId, wrong)).isEqualTo(1);
            assertThat(operatorLog()).contains("trainingDuration differs from the CRM outbox");
            assertThat(isInDlq(broker, brokenId)).isTrue();
            assertThat(awaitMinutes(trainer, 120).periods().getFirst().trainingDuration()).isEqualTo(120);

            assertThat(replay(CHANGES, brokenId, correctedFile)).isZero();
            assertThat(operatorLog()).contains(operation.operationId(), operation.transactionId(), "attempt=1 result=sent");
            assertThat(isInDlq(broker, brokenId)).isFalse();
            var recovered = awaitMinutes(trainer, 165);
            assertThat(recovered.periods().getFirst().trainingHours()).isEqualByComparingTo("2.75");

            String repeatedId = quarantine(broker, intact, "{", intact.getLongProperty("trainingId"), "INVALID_JSON");
            assertThat(replay(CHANGES, repeatedId, correctedFile)).isZero();
            assertThat(isInDlq(broker, repeatedId)).isFalse();
            awaitReportsLog(reports, reportLog,
                    "operationId=" + operation.operationId() + " type=TRAINING_ADDED result=duplicate", WAIT);
            assertThat(awaitMinutes(trainer, 165).periods().getFirst().trainingDuration()).isEqualTo(165);
            assertThat(Files.readAllLines(reportLog)).anySatisfy(line ->
                    assertThat(line).contains("[tx:" + operation.transactionId() + "]",
                            "operationId=" + operation.operationId(), "result=processed"));

            long wrongTrainingId = intact.getLongProperty("trainingId") + 1000;
            String conflict = quarantine(broker, intact, corrected, wrongTrainingId, "IDENTITY_MISMATCH");
            assertThat(replay(CHANGES, conflict, correctedFile)).isEqualTo(1);
            assertThat(operatorLog()).contains("DLQ trainingId differs from the CRM outbox");
            assertThat(isInDlq(broker, conflict)).isTrue();
            assertThat(awaitMinutes(trainer, 165).periods().getFirst().trainingDuration()).isEqualTo(165);

            trainees.deleteTrainee(cancelled);
            assertThat(awaitMinutes(trainer, 120).periods().getFirst().trainingHours()).isEqualByComparingTo("2.00");
        } finally {
            stop(reports);
        }
    }

    private Outbox createTracedTraining(String trainer, String trainee) throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/v1/crm/trainings");
        request.addHeader(TransactionLoggingFilter.HEADER, "client-reference");
        var response = new MockHttpServletResponse();
        var recorded = new AtomicReference<Outbox>();
        new TransactionLoggingFilter().doFilter(request, response, (incoming, outgoing) -> {
            var saved = trainings.createTraining(trainee, trainer, "Recoverable", DATE, 45);
            assertThat(rowCount(saved.getId(), "REPORT_ADD")).isOne();
            recorded.set(outbox(saved.getId()));
            assertThat(recorded.get().transactionId()).isEqualTo(MDC.get(TransactionLoggingFilter.LOG_ID));
            assertThat(UUID.fromString(recorded.get().transactionId())).isNotNull();
        });
        assertThat(response.getHeader(TransactionLoggingFilter.HEADER)).isEqualTo("client-reference");
        assertThat(MDC.get(TransactionLoggingFilter.LOG_ID)).isNull();
        return recorded.get();
    }

    private long rowCount(long trainingId, String kind) {
        return database.queryForObject("select count(*) from workload_outbox where training_id = ? and kind = ?",
                Long.class, trainingId, kind);
    }

    private Outbox outbox(long trainingId) {
        return outbox(trainingId, "REPORT_ADD");
    }

    private Outbox outbox(long trainingId, String kind) {
        return database.queryForObject("""
                select id, operation_id, transaction_id, delivery_state, attempts
                from workload_outbox where training_id = ? and kind = ?
                """, (row, index) -> new Outbox(row.getLong("id"), row.getString("operation_id"),
                row.getString("transaction_id"), row.getString("delivery_state"), row.getInt("attempts")), trainingId, kind);
    }

    private static TextMessage takeOperation(JmsTemplate broker, String operationId) {
        var message = broker.receiveSelected(CHANGES, "operationId = '" + operationId + "'");
        assertThat(message).isInstanceOf(TextMessage.class);
        return (TextMessage) message;
    }

    private static String quarantine(JmsTemplate broker, TextMessage intact, String body,
                                     long trainingId, String reason) throws Exception {
        String operationId = intact.getStringProperty("operationId");
        broker.send(CHANGES, session -> {
            var message = session.createTextMessage(body);
            message.setStringProperty("_type", intact.getStringProperty("_type"));
            message.setStringProperty("operationId", operationId);
            message.setLongProperty("sequence", intact.getLongProperty("sequence"));
            message.setStringProperty("transactionId", intact.getStringProperty("transactionId"));
            message.setLongProperty("trainingId", trainingId);
            return message;
        });
        long deadline = System.nanoTime() + WAIT.toNanos();
        do {
            String id = broker.browseSelected(DLQ, "operationId = '" + operationId + "'", (session, browser) -> {
                var messages = browser.getEnumeration();
                if (!messages.hasMoreElements()) {
                    return null;
                }
                var message = (TextMessage) messages.nextElement();
                assertThat(message.getStringProperty("failureReason")).isEqualTo(reason);
                return message.getJMSMessageID();
            });
            if (id != null) {
                return id;
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Expected quarantine with " + reason);
    }

    private static boolean isInDlq(JmsTemplate broker, String id) {
        return Boolean.TRUE.equals(broker.browseSelected(DLQ, "JMSMessageID = '" + id + "'",
                (session, browser) -> browser.getEnumeration().hasMoreElements()));
    }

    private TrainerWorkloadResponse awaitMinutes(String trainer, long expected) throws Exception {
        return awaitMinutes(trainer, expected, null);
    }

    private TrainerWorkloadResponse awaitMinutes(String trainer, long expected, String profile) throws Exception {
        long deadline = System.nanoTime() + WAIT.toNanos();
        long seen = -1;
        do {
            try {
                var report = reader.findWorkload(trainer, 2026, 10);
                seen = report.periods().stream().mapToLong(period -> period.trainingDuration()).sum();
                if (seen == expected && (profile == null || profile.equals(report.status().name()))) {
                    return report;
                }
            } catch (com.epam.gymcrm.exception.ResourceNotFoundException
                     | com.epam.gymcrm.exception.ReportsUnavailableException pending) {
                seen = -1;
            }
            Thread.sleep(150);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Expected " + expected + " minutes, last observed " + seen);
    }

    private static void awaitReportsLog(Process reports, Path log, String content, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        String observed;
        do {
            observed = Files.readString(log);
            if (observed.contains(content)) {
                return;
            }
            assertThat(reports.isAlive()).as("Service exited before logging %s%n%s", content, observed).isTrue();
            Thread.sleep(150);
        } while (System.nanoTime() < deadline);
        assertThat(observed).contains(content);
    }

    private Process startReports(Path log) throws Exception {
        var jar = Path.of(System.getProperty("gym.reports.jar")).toAbsolutePath();
        assertThat(jar).isRegularFile();
        var process = javaProcess("-XX:ActiveProcessorCount=2", "-Xmx512m", "-jar", jar.toString(),
                "--spring.main.web-application-type=none",
                "--gym.reports.http.enabled=false");
        process.environment().put("SPRING_PROFILES_ACTIVE", "docker");
        process.environment().put("MONGODB_URI", MONGO.getReplicaSetUrl("gym_reports"));
        process.environment().put("ACTIVEMQ_BROKER_URL", ClassicBroker.url(BROKER));
        process.environment().put("ACTIVEMQ_USER", "reports");
        process.environment().put("ACTIVEMQ_PASSWORD", PASSWORD);
        return process.redirectOutput(log.toFile()).start();
    }

    private Process startReferenceWorkload(Path log) throws Exception {
        var jar = Path.of(System.getProperty("gym.workload.jar")).toAbsolutePath();
        assertThat(jar).isRegularFile();
        var process = javaProcess("-XX:ActiveProcessorCount=2", "-Xmx512m", "-jar", jar.toString(), "--server.port=0",
                "--gym.messaging.enabled=true", "--gym.workload.require-initial-snapshot=true",
                "--gym.workload.http.enabled=false");
        process.environment().put("SPRING_PROFILES_ACTIVE", "dev");
        process.environment().put("SPRING_ACTIVEMQ_BROKER_URL", ClassicBroker.url(BROKER));
        process.environment().put("SPRING_ACTIVEMQ_USER", "workload");
        process.environment().put("SPRING_ACTIVEMQ_PASSWORD", PASSWORD);
        return process.redirectOutput(log.toFile()).start();
    }

    private int replay(String source, String id, Path corrected) throws Exception {
        String cp = System.getProperty("surefire.test.class.path");
        assertThat(cp).isNotBlank();
        var arguments = Files.writeString(temporary.resolve("operator.args"),
                "--class-path\n\"" + cp.replace("\\", "\\\\") + "\"\n");
        var process = javaProcess("@" + arguments, Path.of("scripts/DeadLetterOperator.java").toAbsolutePath().toString(),
                "replay", source, id, corrected.toString());
        var env = process.environment();
        env.put("GYM_DLQ_BROKER_URL", ClassicBroker.url(BROKER));
        env.put("ACTIVEMQ_OPERATOR_PASSWORD", PASSWORD);
        env.remove("GYM_DLQ_OUTBOX_JDBC_URL");
        env.remove("GYM_DLQ_OUTBOX_USER");
        env.remove("GYM_DLQ_OUTBOX_PASSWORD");
        if (CHANGES.equals(source)) {
            env.put("GYM_DLQ_OUTBOX_JDBC_URL", outboxUrl());
            env.put("GYM_DLQ_OUTBOX_USER", OUTBOX_USER);
            env.put("GYM_DLQ_OUTBOX_PASSWORD", PASSWORD);
        }
        var child = process.redirectOutput(temporary.resolve("operator.log").toFile()).start();
        try {
            assertThat(child.waitFor(25, TimeUnit.SECONDS)).as("DLQ operator completed").isTrue();
            return child.exitValue();
        } finally {
            if (child.isAlive()) {
                stop(child);
            }
        }
    }

    private String operatorLog() throws Exception {
        return Files.readString(temporary.resolve("operator.log"));
    }

    private static ProcessBuilder javaProcess(String... arguments) {
        var command = new ArrayList<String>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(List.of(arguments));
        return new ProcessBuilder(command).redirectErrorStream(true);
    }

    private static void stop(Process process) throws InterruptedException {
        process.destroy();
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
    }

    private static String outboxUrl() {
        return "jdbc:mysql://%s:%d/%s?useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=5000"
                .formatted(MYSQL.getHost(), MYSQL.getMappedPort(3306), OUTBOX_DB);
    }

    private record Outbox(long sequence, String operationId, String transactionId, String state, int attempts) {
    }
}
