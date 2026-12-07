package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.api.TransactionLoggingFilter;
import com.epam.gymcrm.exception.WorkloadUnavailableException;
import com.epam.gymcrm.model.WorkloadOutboxEntry.DeliveryState;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.concurrent.ThreadLocalRandom;

@Component
@Profile("task2")
class WorkloadDispatcher {

    enum Result { SENT, PENDING, REJECTED }

    private static final Logger log = LoggerFactory.getLogger(WorkloadDispatcher.class);
    private final WorkloadOutboxStore outbox;
    private final WorkloadRestClient client;
    private final WorkloadMaintenance maintenance;
    private final MeterRegistry meters;
    private final Clock clock;
    private final boolean backgroundDelivery;

    WorkloadDispatcher(WorkloadOutboxStore outbox, WorkloadRestClient client, WorkloadMaintenance maintenance,
                       MeterRegistry meters, Clock clock,
                       @Value("${gym.workload.background-delivery:true}") boolean backgroundDelivery) {
        this.outbox = outbox;
        this.client = client;
        this.maintenance = maintenance;
        this.meters = meters;
        this.clock = clock;
        this.backgroundDelivery = backgroundDelivery;
    }

    @Scheduled(fixedDelayString = "${gym.workload.retry-interval:2s}")
    void retryPending() {
        if (backgroundDelivery) {
            for (long id : outbox.due(clock.instant(), 10)) {
                deliver(id);
            }
        }
    }

    Result deliver(long id) {
        try {
            return maintenance.duringDelivery(() -> outbox.claim(id, clock.instant())
                    .map(this::deliverClaim).orElse(Result.PENDING), Result.PENDING);
        } catch (RuntimeException exception) {
            // Agenda is already committed. A failed claim or acknowledgement is recovered after the lease expires.
            log.error("Workload delivery infrastructure error id={} type={}",
                    id, exception.getClass().getSimpleName());
            return Result.PENDING;
        }
    }

    private Result deliverClaim(WorkloadOutboxStore.Lease lease) {
        var entry = lease.entry();
        String previousId = MDC.get(TransactionLoggingFilter.TRANSACTION_ID);
        MDC.put(TransactionLoggingFilter.TRANSACTION_ID, entry.transactionId());
        try {
            client.deliver(entry);
            outbox.finish(lease, DeliveryState.SENT, clock.instant());
            meters.counter("gym.workload.delivery", "result", "sent").increment();
            log.info("Workload action={} operationId={} result=sent", entry.kind(), entry.operationId());
            return Result.SENT;
        } catch (WorkloadUnavailableException exception) {
            if (exception.retryable()) {
                long seconds = Math.min(60, 1L << Math.min(6, entry.attempts()));
                outbox.finish(lease, DeliveryState.PENDING, clock.instant().plusSeconds(seconds)
                        .plusMillis(ThreadLocalRandom.current().nextLong(500)));
                meters.counter("gym.workload.delivery", "result", "pending").increment();
                log.warn("Workload action={} operationId={} attempt={} status={} result=pending",
                        entry.kind(), entry.operationId(), entry.attempts(), exception.status().value());
                return Result.PENDING;
            }
            outbox.finish(lease, DeliveryState.REJECTED, clock.instant());
            meters.counter("gym.workload.delivery", "result", "rejected").increment();
            log.error("Workload action={} operationId={} status={} result=rejected",
                    entry.kind(), entry.operationId(), exception.status().value());
            return Result.REJECTED;
        } finally {
            if (previousId == null) {
                MDC.remove(TransactionLoggingFilter.TRANSACTION_ID);
            } else {
                MDC.put(TransactionLoggingFilter.TRANSACTION_ID, previousId);
            }
        }
    }
}
