
package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.api.TransactionLoggingFilter;
import com.epam.gymcrm.model.WorkloadOutboxEntry.DeliveryState;
import com.epam.gymcrm.model.WorkloadOutboxEntry.Kind;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

@Component
@ConditionalOnExpression("${gym.integrations.reports.enabled:false} || ${gym.integrations.workload.enabled:false}")
class WorkloadDispatcher {

    enum Result { SENT, PENDING, REJECTED }

    private static final Logger log = LoggerFactory.getLogger(WorkloadDispatcher.class);
    private final WorkloadOutboxStore outbox;
    private final WorkloadJmsClient client;
    private final WorkloadMaintenance maintenance;
    private final MeterRegistry meters;
    private final Clock clock;
    private final boolean backgroundDelivery;
    private final boolean workloadMode;
    private final Set<Kind> kinds;

    WorkloadDispatcher(WorkloadOutboxStore outbox, WorkloadJmsClient client, WorkloadMaintenance maintenance,
                       MeterRegistry meters, Clock clock,
                       @Value("${gym.workload.background-delivery:true}") boolean backgroundDelivery,
                       @Value("${gym.integrations.workload.enabled:false}") boolean workloadMode) {
        this.outbox = outbox;
        this.client = client;
        this.maintenance = maintenance;
        this.meters = meters;
        this.clock = clock;
        this.backgroundDelivery = backgroundDelivery;
        this.workloadMode = workloadMode;
        this.kinds = workloadMode ? Set.of(Kind.ADD, Kind.DELETE, Kind.PROFILE)
                : Set.of(Kind.REPORT_ADD, Kind.REPORT_DELETE, Kind.REPORT_PROFILE);
    }

    @Scheduled(fixedDelayString = "${gym.workload.retry-interval:2s}")
    void retryPending() {
        if (backgroundDelivery) {
            for (long id : outbox.due(clock.instant(), 10, kinds)) {
                deliver(id);
            }
        }
    }

    Result deliver(long id) {
        try {
            return maintenance.duringDelivery(() -> outbox.claim(id, clock.instant(), kinds)
                    .map(this::deliverClaim).orElse(Result.PENDING), Result.PENDING);
        } catch (RuntimeException exception) {
            log.error("Outbox id={} result=pending reason=INFRASTRUCTURE_FAILURE", id);
            return Result.PENDING;
        }
    }

    private Result deliverClaim(WorkloadOutboxStore.Lease lease) {
        var entry = lease.entry();
        String previous = MDC.get(TransactionLoggingFilter.LOG_ID);
        boolean canonicalId = canonicalUuid(entry.transactionId());
        setLogId(canonicalId ? entry.transactionId() : null);
        try {
            if (!workloadMode && (!canonicalId || (entry.kind() == Kind.REPORT_ADD && entry.trainingId() == null))) {
                outbox.finish(lease, DeliveryState.REJECTED, clock.instant());
                meters.counter("gym.workload.delivery", "result", "rejected").increment();
                log.warn("Outbox action={} operationId={} attempt={} result=rejected reason=INVALID_V2_IDENTITY",
                        entry.kind(), entry.operationId(), entry.attempts());
                return Result.REJECTED;
            }
            return publish(lease);
        } finally {
            setLogId(previous);
        }
    }

    private Result publish(WorkloadOutboxStore.Lease lease) {
        var entry = lease.entry();
        try {
            client.deliver(entry);
        } catch (RuntimeException exception) {
            long seconds = Math.min(60, 1L << Math.min(6, entry.attempts()));
            outbox.finish(lease, DeliveryState.PENDING, clock.instant().plusSeconds(seconds)
                    .plusMillis(ThreadLocalRandom.current().nextLong(500)));
            meters.counter("gym.workload.delivery", "result", "pending").increment();
            log.warn("Outbox action={} operationId={} attempt={} result=pending reason=PUBLISH_FAILURE",
                    entry.kind(), entry.operationId(), entry.attempts());
            return Result.PENDING;
        }
        outbox.finish(lease, DeliveryState.SENT, clock.instant());
        meters.counter("gym.workload.delivery", "result", "sent").increment();
        log.info("Outbox action={} operationId={} attempt={} result=sent",
                entry.kind(), entry.operationId(), entry.attempts());
        return Result.SENT;
    }

    private static boolean canonicalUuid(String value) {
        try {
            return value != null && UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static void setLogId(String value) {
        if (value == null) {
            MDC.remove(TransactionLoggingFilter.LOG_ID);
        } else {
            MDC.put(TransactionLoggingFilter.LOG_ID, value);
        }
    }
}
