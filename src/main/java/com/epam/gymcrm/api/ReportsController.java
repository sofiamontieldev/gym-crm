package com.epam.gymcrm.api;

import com.epam.gymcrm.integration.reports.TrainerWorkloadResponse;
import com.epam.gymcrm.integration.workload.WorkloadReader;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/reports")
@Validated
@SecurityRequirement(name = "bearerAuth")
@ConditionalOnExpression("'${gym.integrations.reports.enabled:false}' == 'true' || '" +
        "${gym.integrations.workload.enabled:false}' == 'true'")
public class ReportsController {

    private final WorkloadReader reportsClient;

    public ReportsController(WorkloadReader reportsClient) {
        this.reportsClient = reportsClient;
    }

    @GetMapping("/trainers/{trainerUsername}/workload")
    public TrainerWorkloadResponse findWorkload(
            @PathVariable String trainerUsername,
            @RequestParam(required = false) @Min(1) @Max(9999) Integer year,
            @RequestParam(required = false) @Min(1) @Max(12) Integer month) {

        if (month != null && year == null) {
            throw new IllegalArgumentException("year is required when month is provided");
        }
        return reportsClient.findWorkload(trainerUsername, year, month);
    }
}
