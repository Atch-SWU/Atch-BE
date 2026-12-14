package com.swu.atch.reward.admin;

import com.swu.atch.common.exception.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.List;

@Order(0)
@RestControllerAdvice(assignableTypes = AdminItemController.class)
public class AdminItemExceptionHandler {
    @ExceptionHandler(AdminItemException.class)
    ResponseEntity<ErrorResponse> handle(AdminItemException exception, HttpServletRequest request) {
        return ResponseEntity.status(exception.status()).body(ErrorResponse.of(exception.code(),
                exception.getMessage(), request.getRequestURI(), List.of()));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ErrorResponse> conflict(DataIntegrityViolationException exception, HttpServletRequest request) {
        return handle(new AdminItemException(org.springframework.http.HttpStatus.CONFLICT, "ITEM_UPDATE_CONFLICT",
                "아이템에 연결된 기록이 변경되어 요청을 완료하지 못했습니다. 목록을 새로고침해주세요."), request);
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ErrorResponse> unavailable(RuntimeException exception, HttpServletRequest request) {
        return handle(new AdminItemException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "ITEM_MANAGEMENT_UNAVAILABLE",
                "아이템 변경 결과를 확인하지 못했습니다. 목록을 새로고침한 뒤 다시 시도해주세요."), request);
    }
}
