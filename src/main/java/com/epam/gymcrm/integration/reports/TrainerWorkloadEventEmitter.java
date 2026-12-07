package com.epam.gymcrm.integration.reports;

import com.epam.gymcrm.model.Trainer;
import com.epam.gymcrm.model.Trainee;
import com.epam.gymcrm.model.Training;
import com.epam.gymcrm.integration.workload.WorkloadEvents;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.UUID;

@Component
public class TrainerWorkloadEventEmitter {

    private final ApplicationEventPublisher eventPublisher;

    public TrainerWorkloadEventEmitter(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    public void trainingAdded(Trainer trainer, LocalDate trainingDate, int trainingDuration) {
        eventPublisher.publishEvent(event(
                EventType.TRAINING_ADDED,
                trainer,
                trainingDate,
                trainingDuration));
    }

    public void trainerStatusChanged(Trainer trainer) {
        eventPublisher.publishEvent(event(
                EventType.TRAINER_STATUS_CHANGED,
                trainer,
                null,
                null));
    }

    public void agendaTrainingAdded(Training training) {
        eventPublisher.publishEvent(new WorkloadEvents.TrainingAdded(training));
    }

    public void agendaTraineeDeleted(Trainee trainee) {
        eventPublisher.publishEvent(new WorkloadEvents.TraineeDeleted(trainee));
    }

    private static TrainerWorkloadEvent event(
            EventType eventType,
            Trainer trainer,
            LocalDate trainingDate,
            Integer trainingDuration) {

        return new TrainerWorkloadEvent(
                UUID.randomUUID(),
                eventType,
                trainer.getUsername(),
                trainer.getFirstName(),
                trainer.getLastName(),
                trainer.isActive() ? TrainerStatus.ACTIVE : TrainerStatus.INACTIVE,
                trainingDate,
                trainingDuration);
    }
}
