
package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.dao.TrainerDAO;
import com.epam.gymcrm.dao.TrainingDAO;
import com.epam.gymcrm.exception.ForbiddenException;
import com.epam.gymcrm.api.TransactionLoggingFilter;
import com.epam.gymcrm.model.Trainee;
import com.epam.gymcrm.model.Trainer;
import com.epam.gymcrm.model.Training;
import com.epam.gymcrm.model.WorkloadOutboxEntry;
import com.epam.gymcrm.model.WorkloadOutboxEntry.DeliveryState;
import com.epam.gymcrm.model.WorkloadOutboxEntry.Kind;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.query.MutationQuery;
import org.hibernate.query.SelectionQuery;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkloadOutboxTest {

    private static final Instant NOW = Instant.parse("2026-10-20T10:00:00Z");
    private static final LocalDate DATE = LocalDate.of(2026, 10, 20);
    private static final String TRAINER_USERNAME = "ana.rojas";
    private static final String TRANSACTION = UUID.randomUUID().toString();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final WorkloadOutboxStore outbox = mock(WorkloadOutboxStore.class);
    private final WorkloadJmsClient client = mock(WorkloadJmsClient.class);
    private final WorkloadMaintenance maintenance = new WorkloadMaintenance();

    @Test
    void schedulesOnlyTheActiveRouteAndRetriesWithTheSameAnaOperation() {
        var entry = WorkloadOutboxEntry.training(Kind.REPORT_ADD, training(), TRANSACTION, NOW);
        var lease = new WorkloadOutboxStore.Lease(entry, "lease");
        Set<Kind> kinds = Set.of(Kind.REPORT_ADD, Kind.REPORT_DELETE, Kind.REPORT_PROFILE);
        when(outbox.due(NOW, 10, kinds)).thenReturn(List.of(12L));
        when(outbox.claim(12L, NOW, kinds)).thenReturn(Optional.of(lease), Optional.of(lease), Optional.empty());
        var metrics = new SimpleMeterRegistry();
        var reports = new WorkloadDispatcher(outbox, client, maintenance, metrics, clock, true, false);
        doThrow(new IllegalStateException("broker down")).doAnswer(call -> {
            assertThat(MDC.get(TransactionLoggingFilter.LOG_ID)).isEqualTo(TRANSACTION);
            return null;
        }).when(client).deliver(entry);

        reports.retryPending();
        verify(outbox).finish(eq(lease), eq(DeliveryState.PENDING), argThat(time -> time.isAfter(NOW)));
        assertThat(reports.deliver(12)).isEqualTo(WorkloadDispatcher.Result.SENT);
        assertThat(MDC.get(TransactionLoggingFilter.LOG_ID)).isNull();
        verify(outbox).finish(lease, DeliveryState.SENT, NOW);
        assertThat(reports.deliver(12)).isEqualTo(WorkloadDispatcher.Result.PENDING);
        assertThat(metrics.counter("gym.workload.delivery", "result", "pending").count()).isEqualTo(1);
    }

    @Test
    void retainsLegacyReportAddAsRejectedWhenTheClassIdentityIsMissing() {
        var entry = mock(WorkloadOutboxEntry.class);
        when(entry.kind()).thenReturn(Kind.REPORT_ADD);
        when(entry.trainingId()).thenReturn(null);
        when(entry.transactionId()).thenReturn(TRANSACTION);
        var lease = new WorkloadOutboxStore.Lease(entry, "legacy");
        Set<Kind> kinds = Set.of(Kind.REPORT_ADD, Kind.REPORT_DELETE, Kind.REPORT_PROFILE);
        when(outbox.claim(12L, NOW, kinds)).thenReturn(Optional.of(lease));
        var reports = new WorkloadDispatcher(outbox, client, maintenance, new SimpleMeterRegistry(), clock, false, false);

        assertThat(reports.deliver(12)).isEqualTo(WorkloadDispatcher.Result.REJECTED);
        verify(outbox).finish(lease, DeliveryState.REJECTED, NOW);
        verify(client, never()).deliver(any());
    }

    @Test
    void recordsCommittedWorkloadAndSignalsPendingToTheCaller() {
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        WorkloadDispatcher dispatcher = mock(WorkloadDispatcher.class);
        WorkloadMaintenance transaction = mock(WorkloadMaintenance.class);
        var listener = new WorkloadAgendaListener(outbox, dispatcher, transaction, events, clock, true);
        var training = training();
        var trainee = mock(Trainee.class);
        when(trainee.getTrainings()).thenReturn(java.util.Set.of(training));
        when(outbox.append(any())).thenReturn(List.of(12L));

        listener.trainingAdded(new WorkloadEvents.TrainingAdded(training));
        listener.traineeDeleted(new WorkloadEvents.TraineeDeleted(trainee));
        listener.profileChanged(new WorkloadEvents.TrainerProfileChanged(trainer()));
        var entries = org.mockito.ArgumentCaptor.<List<WorkloadOutboxEntry>>captor();
        verify(outbox, org.mockito.Mockito.times(3)).append(entries.capture());
        assertThat(entries.getAllValues()).extracting(values -> values.getFirst().kind())
                .containsExactly(Kind.ADD, Kind.DELETE, Kind.PROFILE);
        assertThat(entries.getAllValues().get(1).getFirst().trainingDuration()).isEqualTo(45);

        var response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest(), response));
        when(dispatcher.deliver(12)).thenReturn(WorkloadDispatcher.Result.SENT);
        try {
            listener.sendAfterCommit(new WorkloadAgendaListener.StoredChanges(List.of(12L)));
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
        assertThat(response.getHeader("X-Workload-Sync")).isEqualTo("pending");
    }

    @Test
    void storesReportsEventInTheAgendaTransactionWithItsOriginalId() {
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        var listener = new WorkloadAgendaListener(outbox, mock(WorkloadDispatcher.class),
                mock(WorkloadMaintenance.class), events, clock, false);
        var training = training();
        var trainee = mock(Trainee.class);
        when(trainee.getTrainings()).thenReturn(Set.of(training));
        listener.trainingAdded(new WorkloadEvents.TrainingAdded(training));
        listener.traineeDeleted(new WorkloadEvents.TraineeDeleted(trainee));
        listener.profileChanged(new WorkloadEvents.TrainerProfileChanged(training.getTrainer()));
        listener.traineeDeleted(new WorkloadEvents.TraineeDeleted(mock(Trainee.class)));

        var captured = ArgumentCaptor.<List<WorkloadOutboxEntry>>captor();
        verify(outbox, org.mockito.Mockito.times(3)).append(captured.capture());
        var entries = captured.getAllValues().stream().map(List::getFirst).toList();
        assertThat(entries).extracting(WorkloadOutboxEntry::kind)
                .containsExactly(Kind.REPORT_ADD, Kind.REPORT_DELETE, Kind.REPORT_PROFILE);
        assertThat(entries).extracting(WorkloadOutboxEntry::trainingId).containsExactly(7L, 7L, null);
        assertThat(entries).extracting(WorkloadOutboxEntry::operationId).doesNotHaveDuplicates();
    }

    @Test
    void protectsRebuildAndMarksOnlyTheAcknowledgedCut() {
        TrainerDAO trainers = mock(TrainerDAO.class);
        TrainingDAO trainings = mock(TrainingDAO.class);
        var identity = trainer();
        var session = training();
        when(trainers.findAll()).thenReturn(List.of(identity));
        when(trainings.findAll()).thenReturn(List.of(session));
        when(outbox.latestId()).thenReturn(17L);
        String key = "a".repeat(32);
        var controller = new WorkloadRebuildController(new WorkloadSnapshotSource(trainers, trainings, outbox),
                client, outbox, maintenance, key, true);

        assertThatThrownBy(() -> controller.rebuild("invalid")).isInstanceOf(ForbiddenException.class);
        doThrow(new IllegalStateException("lost ack")).doNothing().when(client).replaceProjection(any());
        assertThatThrownBy(() -> controller.rebuild(key)).hasMessage("lost ack");
        verify(outbox, never()).markSnapshotApplied(17, Set.of(Kind.ADD, Kind.DELETE, Kind.PROFILE));
        assertThat(controller.rebuild(key)).containsEntry("trainers", 1).containsEntry("trainings", 1);
        verify(outbox).markSnapshotApplied(17, Set.of(Kind.ADD, Kind.DELETE, Kind.PROFILE));
        var payloads = ArgumentCaptor.forClass(WorkloadPayloads.Rebuild.class);
        verify(client, org.mockito.Mockito.times(2)).replaceProjection(payloads.capture());
        assertThat(payloads.getAllValues().get(0)).isEqualTo(payloads.getAllValues().get(1));
        assertThat(payloads.getValue().snapshot().trainings().getFirst().trainingDuration()).isEqualTo(45);
    }

    @Test
    void releasesAgendaLockAtTransactionCompletion() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            maintenance.holdAgendaUntilCommit();
            TransactionSynchronizationManager.getSynchronizations().forEach(
                    sync -> sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        assertThat(maintenance.rebuild(() -> 1)).isEqualTo(1);
        assertThatThrownBy(maintenance::holdAgendaUntilCommit).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void persistsClaimsAndCompletionWithStableAnaOperation() {
        SessionFactory factory = mock(SessionFactory.class);
        Session session = mock(Session.class);
        SelectionQuery<Long> query = mock(SelectionQuery.class, RETURNS_SELF);
        MutationQuery update = mock(MutationQuery.class, RETURNS_SELF);
        when(factory.getCurrentSession()).thenReturn(session);
        when(session.createSelectionQuery(anyString(), eq(Long.class))).thenReturn(query);
        when(session.createMutationQuery(anyString())).thenReturn(update);
        when(query.getResultList()).thenReturn(List.of(12L));
        when(query.getSingleResult()).thenReturn(12L);
        var entry = mock(WorkloadOutboxEntry.class);
        when(entry.id()).thenReturn(12L);
        when(session.find(WorkloadOutboxEntry.class, 12L)).thenReturn(entry);
        when(update.executeUpdate()).thenReturn(1, 1, 1, 0);

        var store = new WorkloadOutboxStore(factory);
        var kinds = Set.of(Kind.ADD, Kind.DELETE, Kind.PROFILE);
        assertThat(store.append(List.of(entry))).containsExactly(12L);
        verify(session).persist(entry);
        assertThat(store.due(NOW, 10, kinds)).containsExactly(12L);
        assertThat(store.latestId()).isEqualTo(12);
        var lease = store.claim(12, NOW, kinds).orElseThrow();
        assertThat(lease.entry()).isSameAs(entry);
        store.finish(lease, DeliveryState.SENT, NOW);
        store.markSnapshotApplied(12, kinds);
        assertThat(store.claim(12, NOW, kinds)).isEmpty();
        verify(update, org.mockito.Mockito.times(2)).setParameter("lease", lease.id());
        verify(update).setParameter("cutoff", 12L);
    }

    private static Trainer trainer() {
        Trainer trainer = mock(Trainer.class);
        when(trainer.getUsername()).thenReturn(TRAINER_USERNAME);
        when(trainer.getFirstName()).thenReturn("Ana");
        when(trainer.getLastName()).thenReturn("Rojas");
        when(trainer.isActive()).thenReturn(true);
        return trainer;
    }

    private static Training training() {
        var training = mock(Training.class);
        when(training.getId()).thenReturn(7L);
        var assigned = trainer();
        when(training.getTrainer()).thenReturn(assigned);
        when(training.getTrainingDate()).thenReturn(DATE);
        when(training.getTrainingDuration()).thenReturn(45);
        return training;
    }
}
