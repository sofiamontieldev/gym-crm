package com.epam.gymcrm.integration.reports;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.util.List;

public record TrainerWorkloadResponse(
        String trainerUsername,
        String firstName,
        String lastName,
        TrainerStatus status,
        String unit,
        List<WorkloadPeriodResponse> periods) {

    public record WorkloadPeriodResponse(
            int year,
            int month,
            long trainingDuration,
            @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal trainingHours) {

        public WorkloadPeriodResponse(int year, int month, long trainingDuration) {
            this(year, month, trainingDuration, null);
        }
    }
}
