package com.fitagent.auth;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService auth;

    public AuthController(AuthService auth) {
        this.auth = auth;
    }

    @PostMapping("/register")
    public ResponseEntity<UserResponse> register(@RequestBody RegisterRequest request) {
        return ResponseEntity.status(201).body(auth.register(request.username(), request.password()));
    }

    @PostMapping("/login")
    public ResponseEntity<UserResponse> login(@RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        UserResponse user = auth.login(request.username(), request.password());
        if (httpRequest.getSession(false) != null) {
            httpRequest.changeSessionId();
        }
        httpRequest.getSession().setAttribute("userId", user.id());
        return ResponseEntity.ok(user);
    }

    public record UserResponse(Long id, String username) {}

    public record RegisterRequest(String username, String password) {
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        static RegisterRequest parse(JsonNode body) {
            return new RegisterRequest(body.path("username").textValue(), body.path("password").textValue());
        }
    }

    public record LoginRequest(String username, String password) {
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        static LoginRequest parse(JsonNode body) {
            return new LoginRequest(body.path("username").textValue(), body.path("password").textValue());
        }
    }
}
