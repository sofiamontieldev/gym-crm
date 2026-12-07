package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.model.WorkloadOutboxEntry;
import com.epam.gymcrm.model.WorkloadOutboxEntry.DeliveryState;
import org.hibernate.SessionFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Profile("task2")
class WorkloadOutboxStore {

    private static final String DUE = """
            deliveryState = :pending and availableAt <= :now
            and (leaseUntil is null or leaseUntil < :now)
            """;

    private final SessionFactory sessions;

    WorkloadOutboxStore(SessionFactory sessions) {
        this.sessions = sessions;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    List<Long> append(List<WorkloadOutboxEntry> entries) {
        var session = sessions.getCurrentSession();
        entries.forEach(session::persist);
        return entries.stream().map(WorkloadOutboxEntry::id).toList();
    }

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    List<Long> due(Instant now, int limit) {
        return sessions.getCurrentSession().createSelectionQuery(
                        "select id from WorkloadOutboxEntry where " + DUE + " order by id", Long.class)
                .setParameter("pending", DeliveryState.PENDING)
                .setParameter("now", now)
                .setMaxResults(limit)
                .getResultList();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    Optional<Lease> claim(long id, Instant now) {
        var session = sessions.getCurrentSession();
        String lease = UUID.randomUUID().toString();
        int updated = session.createMutationQuery("""
                update WorkloadOutboxEntry set leaseUntil = :until, leaseId = :lease, attempts = attempts + 1
                where id = :id and
                """ + DUE)
                .setParameter("id", id)
                .setParameter("lease", lease)
                .setParameter("until", now.plusSeconds(30))
                .setParameter("pending", DeliveryState.PENDING)
                .setParameter("now", now)
                .executeUpdate();
        return updated == 0 ? Optional.empty() : Optional.of(new Lease(
                session.find(WorkloadOutboxEntry.class, id), lease));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void finish(Lease lease, DeliveryState state, Instant availableAt) {
        sessions.getCurrentSession().createMutationQuery("""
                update WorkloadOutboxEntry
                set deliveryState = :state, availableAt = :availableAt, leaseId = null, leaseUntil = null
                where id = :id and leaseId = :lease
                """)
                .setParameter("id", lease.entry().id())
                .setParameter("lease", lease.id())
                .setParameter("state", state)
                .setParameter("availableAt", availableAt)
                .executeUpdate();
    }

    @Transactional(readOnly = true)
    Long latestId() {
        return sessions.getCurrentSession()
                .createSelectionQuery("select max(id) from WorkloadOutboxEntry", Long.class).getSingleResult();
    }

    @Transactional
    void markSnapshotApplied(long cutoff) {
        sessions.getCurrentSession().createMutationQuery("""
                update WorkloadOutboxEntry set deliveryState = :sent, leaseId = null, leaseUntil = null
                where id <= :cutoff and deliveryState <> :sent
                """)
                .setParameter("sent", DeliveryState.SENT)
                .setParameter("cutoff", cutoff)
                .executeUpdate();
    }

    record Lease(WorkloadOutboxEntry entry, String id) {
    }
}
