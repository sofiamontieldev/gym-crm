package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.integration.reports.TrainerWorkloadResponse;

public interface WorkloadReader {

    TrainerWorkloadResponse findWorkload(String trainerUsername, Integer year, Integer month);
}
