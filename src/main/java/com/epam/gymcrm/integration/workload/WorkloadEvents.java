package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.model.Trainee;
import com.epam.gymcrm.model.Trainer;
import com.epam.gymcrm.model.Training;

public final class WorkloadEvents {

    private WorkloadEvents() {
    }

    public record TrainingAdded(Training training) {
    }

    public record TraineeDeleted(Trainee trainee) {
    }

    public record TrainerProfileChanged(Trainer trainer) {
    }
}
