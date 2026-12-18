package com.swu.atch.guestbook;

import com.swu.atch.common.exception.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import software.amazon.awssdk.core.exception.SdkException;

import java.util.List;

@Order(0)
@RestControllerAdvice(basePackageClasses = GuestbookErrors.class)
class GuestbookErrors {
    @ExceptionHandler(GuestbookUploadLimit.Exceeded.class)
    ResponseEntity<ErrorResponse> limited(GuestbookUploadLimit.Exceeded ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(ex.retryAfter))
                .body(ErrorResponse.of("GUESTBOOK_RATE_LIMITED", ex.getMessage(), request.getRequestURI(), List.of()));
    }

    @ExceptionHandler(GuestbookException.class)
    ResponseEntity<ErrorResponse> handle(GuestbookException ex, HttpServletRequest request) {
        return ResponseEntity.status(ex.getStatus()).body(ErrorResponse.of(
                ex.getCode(), ex.getMessage(), request.getRequestURI(), List.of()));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class, SdkException.class})
    ResponseEntity<ErrorResponse> unavailable(HttpServletRequest request) {
        return handle(GuestbookException.unavailable(), request);
    }
}
