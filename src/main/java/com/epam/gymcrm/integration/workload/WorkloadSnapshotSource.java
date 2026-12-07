package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.dao.TrainerDAO;
import com.epam.gymcrm.dao.TrainingDAO;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Component
@Profile("task2")
class WorkloadSnapshotSource {

    private final TrainerDAO trainers;
    private final TrainingDAO trainings;
    private final WorkloadOutboxStore outbox;

    WorkloadSnapshotSource(TrainerDAO trainers, TrainingDAO trainings, WorkloadOutboxStore outbox) {
        this.trainers = trainers;
        this.trainings = trainings;
        this.outbox = outbox;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Cut capture() {
        Long latest = outbox.latestId();
        long cutoff = latest == null ? 0 : latest;
        var identities = trainers.findAll().stream().map(trainer -> new WorkloadPayloads.SnapshotTrainer(
                trainer.getUsername(), new WorkloadPayloads.Profile(trainer.getFirstName(), trainer.getLastName(),
                trainer.isActive(), cutoff))).toList();
        var sessions = trainings.findAll().stream().map(training -> new WorkloadPayloads.SnapshotTraining(
                training.getId(), training.getTrainer().getUsername(), training.getTrainingDate(),
                training.getTrainingDuration())).toList();
        return new Cut(cutoff, new WorkloadPayloads.Snapshot(identities, sessions));
    }

    record Cut(long cutoff, WorkloadPayloads.Snapshot snapshot) {
    }
}
