package com.epam.gymcrm.integration.reports;

import com.epam.gymcrm.integration.workload.WorkloadEvents;
import com.epam.gymcrm.model.Trainee;
import com.epam.gymcrm.model.Trainer;
import com.epam.gymcrm.model.Training;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class TrainerWorkloadEventEmitterTest {

    @Test
    void publishesAgendaAndProfileEventsForTheOutbox() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        TrainerWorkloadEventEmitter emitter = new TrainerWorkloadEventEmitter(publisher);
        var training = mock(Training.class);
        var trainee = mock(Trainee.class);
        var trainer = mock(Trainer.class);
        emitter.agendaTrainingAdded(training);
        emitter.agendaTraineeDeleted(trainee);
        emitter.trainerStatusChanged(trainer);

        verify(publisher).publishEvent(new WorkloadEvents.TrainingAdded(training));
        verify(publisher).publishEvent(new WorkloadEvents.TraineeDeleted(trainee));
        verify(publisher).publishEvent(new WorkloadEvents.TrainerProfileChanged(trainer));
    }
}
