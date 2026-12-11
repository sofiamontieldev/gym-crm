package com.epam.gymcrm.integration.reports;

import com.epam.gymcrm.model.Trainer;
import com.epam.gymcrm.model.Trainee;
import com.epam.gymcrm.model.Training;
import com.epam.gymcrm.integration.workload.WorkloadEvents;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

@Component
public class TrainerWorkloadEventEmitter {

    private final ApplicationEventPublisher eventPublisher;

    public TrainerWorkloadEventEmitter(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    public void trainerStatusChanged(Trainer trainer) {
        eventPublisher.publishEvent(new WorkloadEvents.TrainerProfileChanged(trainer));
    }

    public void agendaTrainingAdded(Training training) {
        eventPublisher.publishEvent(new WorkloadEvents.TrainingAdded(training));
    }

    public void agendaTraineeDeleted(Trainee trainee) {
        eventPublisher.publishEvent(new WorkloadEvents.TraineeDeleted(trainee));
    }
}
