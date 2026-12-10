package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.api.TransactionLoggingFilter;
import com.epam.gymcrm.integration.reports.EventType;
import com.epam.gymcrm.integration.reports.TrainerStatus;
import com.epam.gymcrm.integration.reports.TrainerWorkloadEvent;
import com.epam.gymcrm.model.WorkloadOutboxEntry;
import com.epam.gymcrm.model.WorkloadOutboxEntry.Kind;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Component
@ConditionalOnExpression("${gym.integrations.reports.enabled:false} || ${gym.integrations.workload.enabled:false}")
class WorkloadAgendaListener {

    private final WorkloadOutboxStore outbox;
    private final WorkloadDispatcher dispatcher;
    private final WorkloadMaintenance maintenance;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final boolean workloadMode;

    WorkloadAgendaListener(WorkloadOutboxStore outbox, WorkloadDispatcher dispatcher,
                           WorkloadMaintenance maintenance, ApplicationEventPublisher events, Clock clock,
                           @Value("${gym.integrations.workload.enabled:false}") boolean workloadMode) {
        this.outbox = outbox;
        this.dispatcher = dispatcher;
        this.maintenance = maintenance;
        this.events = events;
        this.clock = clock;
        this.workloadMode = workloadMode;
    }

    @EventListener
    public void trainingAdded(WorkloadEvents.TrainingAdded event) {
        if (workloadMode) {
            append(List.of(WorkloadOutboxEntry.training(Kind.ADD, event.training(), transactionId(), clock.instant())));
        }
    }

    @EventListener
    public void traineeDeleted(WorkloadEvents.TraineeDeleted event) {
        if (!workloadMode) {
            return;
        }
        String transactionId = transactionId();
        var now = clock.instant();
        var cancellations = event.trainee().getTrainings().stream()
                .map(training -> WorkloadOutboxEntry.training(Kind.DELETE, training, transactionId, now))
                .toList();
        if (!cancellations.isEmpty()) {
            append(cancellations);
        }
    }

    @EventListener
    public void reportEvent(TrainerWorkloadEvent event) {
        if (!workloadMode) {
            append(List.of(WorkloadOutboxEntry.report(event, transactionId(), clock.instant())));
        } else if (event.eventType() == EventType.TRAINER_STATUS_CHANGED) {
            append(List.of(WorkloadOutboxEntry.profile(event.trainerUsername(), event.trainerFirstName(),
                    event.trainerLastName(), event.trainerStatus() == TrainerStatus.ACTIVE,
                    transactionId(), clock.instant())));
        }
    }

    private void append(List<WorkloadOutboxEntry> entries) {
        maintenance.holdAgendaUntilCommit();
        events.publishEvent(new StoredChanges(outbox.append(entries)));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void sendAfterCommit(StoredChanges changes) {
        long start = System.nanoTime();

        for (long id : changes.ids()) {
            if (System.nanoTime() - start >= Duration.ofMillis(1800).toNanos()) {
                break;
            }
            WorkloadDispatcher.Result result = dispatcher.deliver(id);
            if (result == WorkloadDispatcher.Result.PENDING) {
                break;
            }
        }
        if (workloadMode && RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                && attributes.getResponse() != null) {
            attributes.getResponse().setHeader("X-Workload-Sync", "pending");
        }
    }

    private static String transactionId() {
        String value = MDC.get(TransactionLoggingFilter.TRANSACTION_ID);
        return value == null ? UUID.randomUUID().toString() : value;
    }

    record StoredChanges(List<Long> ids) {
    }
}
