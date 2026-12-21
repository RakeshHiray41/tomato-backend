package com.tomato.tomato_backend.exception;

import java.util.Map;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public class ApiErrors extends ResponseEntityExceptionHandler {

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
                                                             HttpStatusCode status, WebRequest request) {
        String message = ex instanceof ResponseStatusException r ? r.getReason() : "Invalid request";
        String code = HttpStatus.valueOf(status.value()).name();
        return new ResponseEntity<>(
                Map.of("error", Map.of("code", code, "message", String.valueOf(message))), headers, status);
    }
}