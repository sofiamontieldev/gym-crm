
package com.epam.gymcrm.api;

import com.epam.gymcrm.api.dto.ApiDtos;
import com.epam.gymcrm.exception.AuthenticationException;
import com.epam.gymcrm.exception.ForbiddenException;
import com.epam.gymcrm.exception.ReportsUnavailableException;
import com.epam.gymcrm.exception.ResourceNotFoundException;
import com.epam.gymcrm.exception.WorkloadUnavailableException;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.context.request.ServletWebRequest;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ApiDiagnosticsTest {

    private final GlobalExceptionHandler errors = new GlobalExceptionHandler();
    private final MockHttpServletRequest request = new MockHttpServletRequest(
            "GET", "/api/v1/reports/trainers/ana.rojas/workload");

    @Test
    void mapsProcessingAndValidationFailuresToPublicProblems() {
        assertThat(errors.badRequest(new IllegalArgumentException("Filter required"), request).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(errors.invalidParameters(request).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(errors.unauthorized(new AuthenticationException("Sign in"), request).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(errors.forbidden(new ForbiddenException("Forbidden"), request).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(errors.notFound(new ResourceNotFoundException("Missing report"), request).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(errors.conflict(new IllegalStateException("Conflict"), request).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(errors.serviceUnavailable(new ReportsUnavailableException("Reports unavailable", null), request)
                .getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(errors.workloadUnavailable(new WorkloadUnavailableException(
                HttpStatus.GATEWAY_TIMEOUT, true, "Workload timed out"), request).getStatusCode())
                .isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
        assertThat(errors.unexpected(new RuntimeException("private info"), request).getBody().getDetail())
                .isEqualTo("An unexpected error occurred");
    }

    @Test
    void correlatesAnaRequestAndValidationResponseAndClearsMdc() throws Exception {
        var filter = new TransactionLoggingFilter();
        var response = new MockHttpServletResponse();
        String id = UUID.randomUUID().toString();
        request.addHeader(TransactionLoggingFilter.HEADER, id);
        filter.doFilter(request, response, (incoming, outgoing) -> {
            assertThat(MDC.get(TransactionLoggingFilter.TRANSACTION_ID)).isEqualTo(id);
            var fields = new BeanPropertyBindingResult(new ApiDtos.LoginRequest("", ""), "login");
            fields.addError(new FieldError("login", "username", "Enter a username."));
            try {
                var parameter = new MethodParameter(AuthController.class.getMethod("login", ApiDtos.LoginRequest.class), 0);
                var exception = new MethodArgumentNotValidException(parameter, fields);
                var problem = (ProblemDetail) errors.handleMethodArgumentNotValid(exception, new HttpHeaders(),
                        HttpStatus.BAD_REQUEST, new ServletWebRequest(request, response)).getBody();
                assertThat(problem.getProperties()).containsEntry("transactionId", id);
                assertThat(problem.getDetail()).isEqualTo("Enter a username.");
                assertThat(problem.getProperties()).containsKey("errors");
                response.setStatus(problem.getStatus());
            } catch (NoSuchMethodException reflectionFailure) {
                throw new AssertionError(reflectionFailure);
            }
        });
        assertThat(response.getHeader(TransactionLoggingFilter.HEADER)).isEqualTo(id);
        assertThat(MDC.get(TransactionLoggingFilter.TRANSACTION_ID)).isNull();

        var invalid = new MockHttpServletRequest("GET", "/");
        invalid.addHeader(TransactionLoggingFilter.HEADER, "ana.rojas");
        var accepted = new MockHttpServletResponse();
        filter.doFilter(invalid, accepted, (incoming, outgoing) -> {
            assertThat(UUID.fromString(MDC.get("logTransactionId"))).isNotNull();
            accepted.setStatus(200);
        });
        assertThat(accepted.getHeader(TransactionLoggingFilter.HEADER)).isEqualTo("ana.rojas");
        assertThat(UUID.fromString(TransactionLoggingFilter.resolveTransactionId("invalid id"))).isNotNull();
        assertThat(MDC.get("logTransactionId")).isNull();
    }
}
