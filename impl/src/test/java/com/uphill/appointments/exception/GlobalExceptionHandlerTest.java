package com.uphill.appointments.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.uphill.appointments.api.dto.error.ApiErrorResponse;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.annotation.Validated;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

class GlobalExceptionHandlerTest {

    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"), ZoneOffset.UTC);

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler(FIXED_CLOCK);

    @Test
    void handlesConstraintViolationAndBadRequestExceptions() throws Exception {

        @SuppressWarnings("unchecked")
        ConstraintViolation<Object> violation = mock(ConstraintViolation.class);
        Path path = mock(Path.class);
        when(path.toString()).thenReturn("size");
        when(violation.getPropertyPath()).thenReturn(path);
        when(violation.getMessage()).thenReturn("must be <= 100");

        ResponseEntity<ApiErrorResponse> cvResp = handler.handleConstraintViolation(
                new ConstraintViolationException(Set.of(violation)));
        assertThat(cvResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(cvResp.getBody().getDetail()).contains("size: must be <= 100");

        MethodParameter param = new MethodParameter(SampleController.class.getDeclaredMethod("handle", String.class), 0);
        ResponseEntity<ApiErrorResponse> headerResp = handler.handleBadRequest(
                new MissingRequestHeaderException("Idempotency-Key", param));
        assertThat(headerResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<ApiErrorResponse> notReadable = handler.handleBadRequest(
                new HttpMessageNotReadableException("bad json", mock(HttpInputMessage.class)));
        assertThat(notReadable.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<ApiErrorResponse> mismatch = handler.handleBadRequest(
                new MethodArgumentTypeMismatchException("abc", Integer.class, "page", param, new NumberFormatException()));
        assertThat(mismatch.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void handlesHandlerMethodValidationWithAndWithoutErrors() {

        HandlerMethodValidationException emptyEx = mock(HandlerMethodValidationException.class);
        when(emptyEx.getParameterValidationResults()).thenReturn(List.of());
        ResponseEntity<ApiErrorResponse> emptyResp = handler.handleMethodValidation(emptyEx);
        assertThat(emptyResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(emptyResp.getBody().getDetail()).isEqualTo("Invalid request parameter");

        HandlerMethodValidationException withErr = mock(HandlerMethodValidationException.class);
        ParameterValidationResult pvr = mock(ParameterValidationResult.class);
        org.springframework.context.MessageSourceResolvable resolvable =
                mock(org.springframework.context.MessageSourceResolvable.class);
        when(resolvable.getDefaultMessage()).thenReturn("must be positive");
        when(pvr.getResolvableErrors()).thenReturn(List.of(resolvable));
        when(withErr.getParameterValidationResults()).thenReturn(List.of(pvr));
        ResponseEntity<ApiErrorResponse> resp = handler.handleMethodValidation(withErr);
        assertThat(resp.getBody().getDetail()).isEqualTo("must be positive");
    }

    @Test
    void handlesResponseStatusAndUnexpectedExceptions() {

        ResponseEntity<ApiErrorResponse> withReason = handler.handleResponseStatus(
                new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "upstream timeout"));
        assertThat(withReason.getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
        assertThat(withReason.getBody().getDetail()).isEqualTo("upstream timeout");

        ResponseEntity<ApiErrorResponse> withoutReason = handler.handleResponseStatus(
                new ResponseStatusException(HttpStatus.BAD_GATEWAY));
        assertThat(withoutReason.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(withoutReason.getBody().getDetail()).isEqualTo("Bad Gateway");

        ResponseEntity<ApiErrorResponse> unknownStatus = handler.handleResponseStatus(
                new ResponseStatusException(org.springframework.http.HttpStatusCode.valueOf(599), null));
        assertThat(unknownStatus.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);

        ResponseEntity<ApiErrorResponse> unexpected = handler.handleUnexpected(new RuntimeException("boom"));
        assertThat(unexpected.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(unexpected.getBody().getCode()).isEqualTo("INTERNAL_ERROR");
    }

    @Validated
    static class SampleController {
        @SuppressWarnings("unused")
        void handle(String key) {
        }
    }
}
