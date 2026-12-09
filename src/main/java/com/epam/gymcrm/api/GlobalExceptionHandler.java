package com.epam.gymcrm.api;

import com.epam.gymcrm.exception.AuthenticationException;
import com.epam.gymcrm.exception.ForbiddenException;
import com.epam.gymcrm.exception.InvalidRequestFieldException;
import com.epam.gymcrm.exception.ReportsUnavailableException;
import com.epam.gymcrm.exception.ResourceNotFoundException;
import com.epam.gymcrm.exception.WorkloadUnavailableException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.TypeMismatchException;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.net.URI;
import java.util.Comparator;
import java.util.List;

@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException exception,
                                                                  HttpHeaders headers,
                                                                  HttpStatusCode status,
                                                                  WebRequest request) {
        var errors = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> validationIssue(error.getField(), error))
                .toList();
        ProblemDetail body = exception.getBody();
        describeValidation(body, errors);
        return handleExceptionInternal(exception, body, headers, status, request);
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException exception,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (exception.isForReturnValue()) {
            return super.handleHandlerMethodValidationException(exception, headers, status, request);
        }
        var errors = exception.getParameterValidationResults().stream()
                .flatMap(parameter -> parameter.getResolvableErrors().stream()
                        .map(error -> validationIssue(parameter.getMethodParameter().getParameterName(), error)))
                .toList();
        ProblemDetail body = exception.getBody();
        describeValidation(body, errors);
        return handleExceptionInternal(exception, body, headers, status, request);
    }

    @Override
    protected ResponseEntity<Object> handleTypeMismatch(TypeMismatchException exception,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (exception instanceof MethodArgumentTypeMismatchException mismatch) {
            ProblemDetail body = ProblemDetail.forStatusAndDetail(status, "Check the format of the request parameter.");
            var issue = new ValidationIssue(mismatch.getName(), "TypeMismatch",
                    "Check the format of the request parameter.");
            body.setProperty("errors", List.of(issue.toError()));
            return handleExceptionInternal(exception, body, headers, status, request);
        }
        return super.handleTypeMismatch(exception, headers, status, request);
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException exception,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, "Send a valid JSON body with the expected fields.");
        return handleExceptionInternal(exception, body, headers, status, request);
    }

    @ExceptionHandler(InvalidRequestFieldException.class)
    ResponseEntity<ProblemDetail> invalidField(InvalidRequestFieldException exception, HttpServletRequest request) {
        var response = problem(HttpStatus.BAD_REQUEST, exception.getMessage(), request);
        var issue = new ValidationIssue(exception.field(), exception.code(), exception.getMessage());
        response.getBody().setProperty("errors", List.of(issue.toError()));
        return response;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> badRequest(IllegalArgumentException exception,
                                             HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, exception.getMessage(), request);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ResponseEntity<ProblemDetail> invalidParameters(HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, "Check the request parameters and try again.", request);
    }

    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<ProblemDetail> unauthorized(AuthenticationException exception,
                                               HttpServletRequest request) {
        return problem(HttpStatus.UNAUTHORIZED, exception.getMessage(), request);
    }

    @ExceptionHandler(ForbiddenException.class)
    ResponseEntity<ProblemDetail> forbidden(ForbiddenException exception,
                                            HttpServletRequest request) {
        return problem(HttpStatus.FORBIDDEN, exception.getMessage(), request);
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    ResponseEntity<ProblemDetail> notFound(ResourceNotFoundException exception,
                                           HttpServletRequest request) {
        return problem(HttpStatus.NOT_FOUND, exception.getMessage(), request);
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<ProblemDetail> conflict(RuntimeException exception,
                                           HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, exception.getMessage(), request);
    }

    @ExceptionHandler(ReportsUnavailableException.class)
    ResponseEntity<ProblemDetail> serviceUnavailable(ReportsUnavailableException exception,
                                                      HttpServletRequest request) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, exception.getMessage(), request);
    }

    @ExceptionHandler(WorkloadUnavailableException.class)
    ResponseEntity<ProblemDetail> workloadUnavailable(WorkloadUnavailableException exception,
                                                      HttpServletRequest request) {
        return problem(exception.status(), exception.getMessage(), request);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> unexpected(Exception exception, HttpServletRequest request) {
        log.error("Unexpected request failure type={}", exception.getClass().getSimpleName());
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred", request);
    }

    @Override
    protected ResponseEntity<Object> createResponseEntity(@Nullable Object body, HttpHeaders headers,
                                                         HttpStatusCode status, WebRequest request) {
        if (body instanceof ProblemDetail problem) {
            addTransactionId(problem);
        }
        return super.createResponseEntity(body, headers, status, request);
    }

    private static ResponseEntity<ProblemDetail> problem(
            HttpStatus status,
            String detail,
            HttpServletRequest request) {

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(status.getReasonPhrase());
        problem.setType(URI.create("about:blank"));
        problem.setInstance(URI.create(request.getRequestURI()));
        addTransactionId(problem);
        return ResponseEntity.status(status).body(problem);
    }

    private static ValidationIssue validationIssue(@Nullable String field, MessageSourceResolvable error) {
        if (error instanceof FieldError fieldError) {
            if (fieldError.isBindingFailure()) {
                return new ValidationIssue(fieldError.getField(), "TypeMismatch", "Check the format of this field.");
            }
            field = fieldError.getField();
        }
        String[] codes = error.getCodes();
        String code = codes == null || codes.length == 0 ? "Invalid" : codes[codes.length - 1];
        String message = error.getDefaultMessage();
        return new ValidationIssue(field, code, message != null ? message : "Check the value of this field.");
    }

    private static void describeValidation(ProblemDetail body, List<ValidationIssue> errors) {
        if (errors.isEmpty()) {
            body.setDetail("Check the request and try again.");
            return;
        }
        body.setDetail(errors.size() == 1 ? errors.getFirst().detail() : "Correct the listed fields and try again.");
        body.setProperty("errors", errors.stream()
                .sorted(Comparator.comparing(ValidationIssue::field, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(ValidationIssue::code))
                .map(ValidationIssue::toError)
                .toList());
    }

    private record ValidationIssue(@Nullable String field, String code, String detail) {
        ValidationError toError() {
            String requirement = switch (code) {
                case "NotBlank" -> "must contain a non-whitespace character.";
                case "NotNull" -> "must be present and non-null.";
                case "Positive" -> "must be greater than 0.";
                case "Size" -> "length is outside the allowed bounds.";
                case "Min" -> "is below the allowed minimum.";
                case "Max" -> "exceeds the allowed maximum.";
                case "TypeMismatch" -> "could not be converted to its declared type.";
                case "RequiredWithMonth" -> "is required when month is present.";
                case "InvalidDateRange" -> "must be on or before toDate.";
                case "UnsupportedValue" -> "does not match an entry in the training type catalog.";
                case "UnknownTrainer" -> "references a trainer that does not exist.";
                case "InactiveTrainer" -> "references an inactive trainer.";
                default -> "failed validation.";
            };
            return new ValidationError(field, code, (field != null ? field : "Request field") + " " + requirement);
        }
    }

    private record ValidationError(@Nullable String field, String code, String message) {
    }

    private static void addTransactionId(ProblemDetail problem) {
        String transactionId = MDC.get(TransactionLoggingFilter.TRANSACTION_ID);
        if (transactionId != null) {
            problem.setProperty("transactionId", transactionId);
        }
    }
}
