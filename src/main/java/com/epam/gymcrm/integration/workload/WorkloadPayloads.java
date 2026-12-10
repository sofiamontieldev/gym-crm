package com.epam.gymcrm.integration.workload;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

final class WorkloadPayloads {

    private WorkloadPayloads() {
    }

    record Command(UUID operationId, long sequence, Change change, String trainerUsername, Profile profile) {
    }

    record Query(String trainerUsername, Integer year, Integer month) {
    }

    record Rebuild(UUID rebuildId, long cutoff, Snapshot snapshot) {
    }

    record Acknowledgement(UUID rebuildId, Long cutoff) {
    }

    record Change(Long trainingId, String trainerUsername, String trainerFirstName, String trainerLastName,
                  boolean isActive, LocalDate trainingDate, Integer trainingDuration, String actionType) {
    }

    record Profile(String trainerFirstName, String trainerLastName, boolean isActive, long revision) {
    }

    record SnapshotTrainer(String trainerUsername, Profile profile) {
    }

    record SnapshotTraining(Long trainingId, String trainerUsername, LocalDate trainingDate, int trainingDuration) {
    }

    record Snapshot(List<SnapshotTrainer> trainers, List<SnapshotTraining> trainings) {
    }
}
