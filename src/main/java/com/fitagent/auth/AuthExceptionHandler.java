package com.fitagent.auth;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = AuthController.class)
class AuthExceptionHandler {
    public record ErrorResponse(String code, String message) {}

    @ExceptionHandler({AuthService.InvalidRequest.class, HttpMessageNotReadableException.class,
            HttpMediaTypeNotSupportedException.class})
    ResponseEntity<ErrorResponse> invalidRequest() {
        return ResponseEntity.badRequest().body(new ErrorResponse("INVALID_REQUEST", "请求格式或用户名、密码不符合要求"));
    }

    @ExceptionHandler(AuthService.UsernameExists.class)
    ResponseEntity<ErrorResponse> duplicate() {
        return ResponseEntity.status(409).body(new ErrorResponse("USERNAME_EXISTS", "用户名已存在"));
    }

    @ExceptionHandler(AuthService.InvalidCredentials.class)
    ResponseEntity<ErrorResponse> unauthorized() {
        return ResponseEntity.status(401).body(new ErrorResponse("INVALID_CREDENTIALS", "用户名或密码错误"));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorResponse> internalError() {
        return ResponseEntity.internalServerError().body(new ErrorResponse("INTERNAL_ERROR", "服务异常，请稍后重试"));
    }
}
