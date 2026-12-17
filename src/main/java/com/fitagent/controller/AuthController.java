package com.fitagent.controller;

import com.fitagent.service.auth.AuthService;
import com.fitagent.model.UserResponse;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService auth;

    /** 注入注册和登录服务。 */
    public AuthController(AuthService auth) {
        this.auth = auth;
    }

    /** POST /api/auth/register，处理 App.vue 的 submit() 注册请求，成功返回 201。 */
    @PostMapping("/register")
    public ResponseEntity<UserResponse> register(@RequestBody RegisterRequest request) {
        return ResponseEntity.status(201).body(auth.register(request.username(), request.password()));
    }

    /** POST /api/auth/login，处理 App.vue 的 submit() 登录请求，成功后写入会话。 */
    @PostMapping("/login")
    public ResponseEntity<UserResponse> login(@RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        UserResponse user = auth.login(request.username(), request.password());
        if (httpRequest.getSession(false) != null) {
            httpRequest.changeSessionId();
        }
        httpRequest.getSession().setAttribute("userId", user.id());
        return ResponseEntity.ok(user);
    }

    public record RegisterRequest(String username, String password) {
        /** 从注册请求的 JSON 中提取用户名和密码。 */
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        static RegisterRequest parse(JsonNode body) {
            return new RegisterRequest(body.path("username").textValue(), body.path("password").textValue());
        }
    }

    public record LoginRequest(String username, String password) {
        /** 从登录请求的 JSON 中提取用户名和密码。 */
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        static LoginRequest parse(JsonNode body) {
            return new LoginRequest(body.path("username").textValue(), body.path("password").textValue());
        }
    }
}
