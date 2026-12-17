package com.fitagent.controller;

import com.fitagent.service.auth.AuthService;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = AuthController.class)
class AuthExceptionHandler {
    public record ErrorResponse(String code, String message) {}

    /** 将请求体解析或参数校验失败转换为 HTTP 400。 */
    @ExceptionHandler({AuthService.InvalidRequest.class, HttpMessageNotReadableException.class,
            HttpMediaTypeNotSupportedException.class})
    ResponseEntity<ErrorResponse> invalidRequest() {
        return ResponseEntity.badRequest().body(new ErrorResponse("INVALID_REQUEST", "请求格式或用户名、密码不符合要求"));
    }

    /** 用户名冲突时返回 HTTP 409。 */
    @ExceptionHandler(AuthService.UsernameExists.class)
    ResponseEntity<ErrorResponse> duplicate() {
        return ResponseEntity.status(409).body(new ErrorResponse("USERNAME_EXISTS", "用户名已存在"));
    }

    /** 登录凭据无效时返回 HTTP 401。 */
    @ExceptionHandler(AuthService.InvalidCredentials.class)
    ResponseEntity<ErrorResponse> unauthorized() {
        return ResponseEntity.status(401).body(new ErrorResponse("INVALID_CREDENTIALS", "用户名或密码错误"));
    }

    /** 为未预期的认证异常返回统一错误信息。 */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorResponse> internalError() {
        return ResponseEntity.internalServerError().body(new ErrorResponse("INTERNAL_ERROR", "服务异常，请稍后重试"));
    }
}
