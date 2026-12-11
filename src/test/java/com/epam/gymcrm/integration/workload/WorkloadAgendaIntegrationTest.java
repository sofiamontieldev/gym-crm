package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.api.TransactionLoggingFilter;
import com.epam.gymcrm.exception.WorkloadUnavailableException;
import com.epam.gymcrm.model.WorkloadOutboxEntry;
import com.epam.gymcrm.model.WorkloadOutboxEntry.Kind;
import com.epam.gymcrm.service.TraineeService;
import com.epam.gymcrm.service.TrainerService;
import com.epam.gymcrm.service.TrainingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {"eureka.client.enabled=false", "gym.workload.background-delivery=false"})
@ActiveProfiles({"test", "workload"})
class WorkloadAgendaIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-05T12:00:00Z");
    private static final LocalDate DATE = LocalDate.of(2026, 12, 10);

    @Autowired WorkloadDispatcher dispatcher;
    @Autowired TrainingService trainings;
    @Autowired TraineeService trainees;
    @Autowired TrainerService trainers;
    @Autowired PlatformTransactionManager transactions;

    @MockitoBean WorkloadJmsClient client;
    @MockitoBean Clock clock;

    @BeforeEach
    void time() {
        when(clock.instant()).thenReturn(NOW);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
    }

    @Test
    void publishesEachDeletedSessionWithItsOriginalIdentityAndDuration() {
        var trainer = trainers.registerTrainer("Ana", "Rojas", "FITNESS").username();
        var secondTrainer = trainers.registerTrainer("Lina", "Mora", "FITNESS").username();
        var deleted = trainees.registerTrainee("Luis", "Mendoza", null, null).username();
        var retained = trainees.registerTrainee("Sara", "Torres", null, null).username();
        clearInvocations(client);

        var cancelledId = trainings.createTraining(deleted, trainer, "Session", DATE, 45).getId();
        var secondCancelledId = trainings.createTraining(deleted, secondTrainer, "Other coach", DATE, 20).getId();
        var retainedId = trainings.createTraining(retained, trainer, "Session", DATE, 30).getId();
        String transactionId = UUID.randomUUID().toString();
        MDC.put(TransactionLoggingFilter.LOG_ID, transactionId);
        try {
            trainees.deleteTrainee(deleted);
        } finally {
            MDC.remove(TransactionLoggingFilter.LOG_ID);
        }
        trainees.deleteTrainee(trainees.registerTrainee("Elena", "Castillo", null, null).username());

        var entries = ArgumentCaptor.forClass(WorkloadOutboxEntry.class);
        verify(client, times(5)).deliver(entries.capture());
        var changes = entries.getAllValues();
        assertThat(changes).filteredOn(entry -> entry.kind() == Kind.ADD)
                .extracting(WorkloadOutboxEntry::trainingId)
                .containsExactly(cancelledId, secondCancelledId, retainedId);
        assertThat(changes).filteredOn(entry -> entry.kind() == Kind.DELETE)
                .allSatisfy(entry -> assertThat(entry.transactionId()).isEqualTo(transactionId))
                .extracting(WorkloadOutboxEntry::trainingId)
                .containsExactlyInAnyOrder(cancelledId, secondCancelledId);
        assertThat(changes).filteredOn(entry -> entry.kind() == Kind.DELETE)
                .extracting(WorkloadOutboxEntry::trainingDuration)
                .containsExactlyInAnyOrder(45, 20);
        assertThat(changes).filteredOn(entry -> entry.kind() == Kind.DELETE)
                .extracting(WorkloadOutboxEntry::trainerUsername)
                .containsExactlyInAnyOrder(trainer, secondTrainer);
    }

    @Test
    void retriesCommittedTrainingWithTheSameOperationId() {
        var trainer = trainers.registerTrainer("Santiago", "Mejía", "FITNESS").username();
        var trainee = trainees.registerTrainee("Ana", "Navarro", null, null).username();
        clearInvocations(client);

        doThrow(new WorkloadUnavailableException(HttpStatus.GATEWAY_TIMEOUT, true, "timeout"))
                .when(client).deliver(any());
        var training = trainings.createTraining(trainee, trainer, "Session", DATE, 45);
        assertThat(trainings.selectTraineeTrainings(trainee, null, null, null, null))
                .extracting(value -> value.getId()).contains(training.getId());

        var entries = ArgumentCaptor.forClass(WorkloadOutboxEntry.class);
        verify(client).deliver(entries.capture());
        var first = entries.getValue();
        doNothing().when(client).deliver(any());
        when(clock.instant()).thenReturn(NOW.plusSeconds(4));

        assertThat(dispatcher.deliver(first.id())).isEqualTo(WorkloadDispatcher.Result.SENT);
        assertThat(dispatcher.deliver(first.id())).isEqualTo(WorkloadDispatcher.Result.PENDING);
        verify(client, times(2)).deliver(entries.capture());
        assertThat(entries.getValue().operationId()).isEqualTo(first.operationId());
        assertThat(entries.getValue().attempts()).isEqualTo(2);
    }

    @Test
    void rollsBackAgendaAndOutboxTogether() {
        var trainer = trainers.registerTrainer("Camila", "Pardo", "FITNESS").username();
        var trainee = trainees.registerTrainee("Leo", "Gutiérrez", null, null).username();
        clearInvocations(client);

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            trainings.createTraining(trainee, trainer, "Rollback", DATE, 45);
            status.setRollbackOnly();
        });

        assertThat(trainings.selectTraineeTrainings(trainee, null, null, null, null)).isEmpty();
        verifyNoInteractions(client);
    }
}
