package com.fitagent.mapper;

import com.fitagent.model.UserResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class AuthMapper {
    private final JdbcTemplate jdbc;

    /** 注入账号表使用的 JDBC 模板。 */
    public AuthMapper(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 插入账号和密码摘要，用户名冲突时返回空值。 */
    public Optional<UserResponse> insert(String name, String hash) {
        return jdbc.query("""
                INSERT INTO app_user (username, password_hash) VALUES (?, ?)
                ON CONFLICT (username) DO NOTHING RETURNING id, username
                """, (rs, row) -> new UserResponse(rs.getLong("id"), rs.getString("username")),
                name, hash).stream().findFirst();
    }

    /** 按用户名查找登录校验所需的账号编号和密码摘要。 */
    public Optional<Account> findByUsername(String name) {
        return jdbc.query("SELECT id, password_hash FROM app_user WHERE username = ?",
                (rs, row) -> new Account(rs.getLong("id"), rs.getString("password_hash")), name)
                .stream().findFirst();
    }

    public record Account(long id, String hash) {}
}
