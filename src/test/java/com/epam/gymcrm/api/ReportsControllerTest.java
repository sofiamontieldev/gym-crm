package com.epam.gymcrm.api;

import com.epam.gymcrm.integration.workload.WorkloadReader;
import com.epam.gymcrm.integration.reports.TrainerStatus;
import com.epam.gymcrm.integration.reports.TrainerWorkloadResponse;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ReportsControllerTest {

    @Test
    void describesAnaReportFilterErrorsByField() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new ReportsController(mock(WorkloadReader.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        String path = "/api/v1/reports/trainers/ana.rojas/workload";

        mvc.perform(get(path).param("year", "2026").param("month", "13"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Choose a month between 1 and 12."))
                .andExpect(jsonPath("$.errors[0].field").value("month"))
                .andExpect(jsonPath("$.errors[0].code").value("Max"))
                .andExpect(jsonPath("$.errors[0].message").value("month exceeds the allowed maximum."));
        mvc.perform(get(path).param("month", "10"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Provide a year when filtering by month."))
                .andExpect(jsonPath("$.errors[0].field").value("year"))
                .andExpect(jsonPath("$.errors[0].code").value("RequiredWithMonth"))
                .andExpect(jsonPath("$.errors[0].message").value("year is required when month is present."));
        mvc.perform(get(path).param("year", "private.fixture.value"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("year"))
                .andExpect(jsonPath("$.errors[0].code").value("TypeMismatch"))
                .andExpect(jsonPath("$.errors[0].message").value("year could not be converted to its declared type."))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private.fixture.value"))));
    }

    @Test
    void delegatesValidFiltersAndRejectsMonthWithoutYear() {
        WorkloadReader client = mock(WorkloadReader.class);
        ReportsController controller = new ReportsController(client);
        TrainerWorkloadResponse expected = new TrainerWorkloadResponse(
                "Andres.Gomez",
                "Andres",
                "Gomez",
                TrainerStatus.ACTIVE,
                "MINUTES",
                List.of(new TrainerWorkloadResponse.WorkloadPeriodResponse(2026, 10, 60)));
        when(client.findWorkload("Andres.Gomez", 2026, 10)).thenReturn(expected);

        assertEquals(expected, controller.findWorkload("Andres.Gomez", 2026, 10));
        verify(client).findWorkload("Andres.Gomez", 2026, 10);
        assertThrows(
                IllegalArgumentException.class,
                () -> controller.findWorkload("Andres.Gomez", null, 10));
    }
}
