package com.ticketing.adapter.web;

import com.ticketing.core.domain.Reply;
import com.ticketing.core.port.QueuePort;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiErrors {
    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    ResponseEntity<?> status(org.springframework.web.server.ResponseStatusException failure) {
        int status = failure.getStatusCode().value();
        return SalesController.response(Reply.error(status, "HTTP_" + status,
            failure.getReason() == null ? "요청을 처리할 수 없습니다." : failure.getReason()));
    }
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<?> invalid() { return SalesController.response(Reply.invalid()); }

    @ExceptionHandler(QueuePort.Unavailable.class)
    ResponseEntity<?> queueUnavailable() { return SalesController.response(Reply.unavailable()); }

    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    ResponseEntity<?> missing() { return SalesController.response(Reply.missing()); }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<?> unexpected(RuntimeException failure) {
        LoggerFactory.getLogger(ApiErrors.class).error("Sales request failed", failure);
        return SalesController.response(Reply.error(500, "INTERNAL_ERROR", "요청 처리 중 오류가 발생했습니다."));
    }
}
