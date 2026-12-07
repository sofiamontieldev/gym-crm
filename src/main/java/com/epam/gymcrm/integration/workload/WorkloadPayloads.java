package com.epam.gymcrm.integration.workload;

import java.time.LocalDate;
import java.util.List;

final class WorkloadPayloads {

    private WorkloadPayloads() {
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
