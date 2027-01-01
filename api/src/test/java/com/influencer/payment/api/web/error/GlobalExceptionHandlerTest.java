package com.influencer.payment.api.web.error;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;

/** ResponseStatusException giữ status + reason của nó (trước đây mọi status đều thành 404). */
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void notFoundKeepsLegacyCode() {
        ResponseEntity<ErrorResponse> res = handler.handleStatus(new ResponseStatusException(HttpStatus.NOT_FOUND));
        assertThat(res.getStatusCode().value()).isEqualTo(404);
        assertThat(res.getBody().code()).isEqualTo("NOT_FOUND");
        assertThat(res.getBody().message()).isEqualTo("Not found");
    }

    @Test
    void badRequestKeepsReason() {
        ResponseEntity<ErrorResponse> res = handler.handleStatus(
                new ResponseStatusException(HttpStatus.BAD_REQUEST, "thiếu taskId"));
        assertThat(res.getStatusCode().value()).isEqualTo(400);
        assertThat(res.getBody().code()).isEqualTo("REQ_003");
        assertThat(res.getBody().message()).isEqualTo("thiếu taskId");
    }

    @Test
    void forbiddenMapsToAuthCode() {
        ResponseEntity<ErrorResponse> res = handler.handleStatus(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertThat(res.getStatusCode().value()).isEqualTo(403);
        assertThat(res.getBody().code()).isEqualTo("AUTH_001");
    }

    @Test
    void unknownStatusIsPassedThrough() {
        ResponseEntity<ErrorResponse> res = handler.handleStatus(
                new ResponseStatusException(HttpStatus.CONFLICT, "đã chốt"));
        assertThat(res.getStatusCode().value()).isEqualTo(409);
        assertThat(res.getBody().status()).isEqualTo(409);
        assertThat(res.getBody().code()).isEqualTo("HTTP_409");
        assertThat(res.getBody().message()).isEqualTo("đã chốt");
    }

    @Test
    void customStatusCodeWithoutReasonPhrase() {
        ResponseEntity<ErrorResponse> res = handler.handleStatus(
                new ResponseStatusException(org.springframework.http.HttpStatusCode.valueOf(499)));
        assertThat(res.getStatusCode().value()).isEqualTo(499);
        assertThat(res.getBody().error()).isEqualTo("499");
    }
}
