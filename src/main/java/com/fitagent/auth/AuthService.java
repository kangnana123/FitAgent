package com.fitagent.auth;

import com.fitagent.auth.AuthController.UserResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
class AuthService {
    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final String dummyHash;

    AuthService(JdbcTemplate jdbc, PasswordEncoder encoder) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.dummyHash = encoder.encode("missing-account");
    }

    UserResponse register(String username, String password) {
        String name = validate(username, password);
        return jdbc.query("""
                INSERT INTO app_user (username, password_hash) VALUES (?, ?)
                ON CONFLICT (username) DO NOTHING RETURNING id, username
                """, (rs, row) -> new UserResponse(rs.getLong("id"), rs.getString("username")),
                name, encoder.encode(password)).stream().findFirst().orElseThrow(UsernameExists::new);
    }

    UserResponse login(String username, String password) {
        String name = validate(username, password);
        Account account = jdbc.query("SELECT id, password_hash FROM app_user WHERE username = ?",
                (rs, row) -> new Account(rs.getLong("id"), rs.getString("password_hash")), name)
                .stream().findFirst().orElse(null);
        if (!encoder.matches(password, account == null ? dummyHash : account.hash()) || account == null) {
            throw new InvalidCredentials();
        }
        return new UserResponse(account.id(), name);
    }

    private String validate(String username, String password) {
        String name = username == null ? "" : username.replaceAll("(?U)^\\s+|\\s+\\z", "");
        int length = password == null ? 0 : password.codePointCount(0, password.length());
        if (name.isEmpty() || name.codePointCount(0, name.length()) > 64 || name.indexOf(0) >= 0
                || length < 8 || length > 128 || password.matches("(?U)\\s+")) {
            throw new InvalidRequest();
        }
        return name;
    }

    private record Account(long id, String hash) {}
    static class InvalidRequest extends RuntimeException {}
    static class UsernameExists extends RuntimeException {}
    static class InvalidCredentials extends RuntimeException {}
}
