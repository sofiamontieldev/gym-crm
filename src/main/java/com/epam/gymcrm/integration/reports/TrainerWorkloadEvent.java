package com.epam.gymcrm.integration.reports;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDate;
import java.util.UUID;

public record TrainerWorkloadEvent(
        UUID eventId,
        EventType eventType,
        String trainerUsername,
        String trainerFirstName,
        String trainerLastName,
        TrainerStatus trainerStatus,
        LocalDate trainingDate,
        Integer trainingDuration,
        @JsonInclude(JsonInclude.Include.NON_NULL) Long profileRevision) {

    public TrainerWorkloadEvent(UUID eventId, EventType eventType, String trainerUsername,
                                String trainerFirstName, String trainerLastName, TrainerStatus trainerStatus,
                                LocalDate trainingDate, Integer trainingDuration) {
        this(eventId, eventType, trainerUsername, trainerFirstName, trainerLastName,
                trainerStatus, trainingDate, trainingDuration, null);
    }
}
