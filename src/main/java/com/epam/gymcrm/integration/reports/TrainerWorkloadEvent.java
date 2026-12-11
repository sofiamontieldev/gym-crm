package com.epam.gymcrm.integration.reports;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDate;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record TrainerWorkloadEvent(
        UUID eventId,
        EventType eventType,
        long sequence,
        UUID transactionId,
        String trainerUsername,
        String trainerFirstName,
        String trainerLastName,
        TrainerStatus trainerStatus,
        Long trainingId,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "uuuu-MM-dd") LocalDate trainingDate,
        Integer trainingDuration,
        Long profileRevision) {

    public static final String JMS_TYPE = "trainer-workload-v2";
}
