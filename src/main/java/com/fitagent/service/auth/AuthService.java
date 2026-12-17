package com.fitagent.service.auth;

import com.fitagent.model.UserResponse;
import com.fitagent.mapper.AuthMapper;
import com.fitagent.mapper.AuthMapper.Account;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class AuthService {
    private final AuthMapper authMapper;
    private final PasswordEncoder encoder;
    private final String dummyHash;

    /** 注入账号 Mapper 和密码编码器，预生成账号不存在时使用的比对摘要。 */
    AuthService(AuthMapper authMapper, PasswordEncoder encoder) {
        this.authMapper = authMapper;
        this.encoder = encoder;
        this.dummyHash = encoder.encode("missing-account");
    }

    /** 校验注册信息，生成密码摘要并处理重名冲突。 */
    public UserResponse register(String username, String password) {
        String name = validate(username, password);
        return authMapper.insert(name, encoder.encode(password)).orElseThrow(UsernameExists::new);
    }

    /** 校验登录凭据并返回账号公开信息。 */
    public UserResponse login(String username, String password) {
        String name = validate(username, password);
        Account account = authMapper.findByUsername(name).orElse(null);
        if (!encoder.matches(password, account == null ? dummyHash : account.hash()) || account == null) {
            throw new InvalidCredentials();
        }
        return new UserResponse(account.id(), name);
    }

    /** 规范化用户名并校验用户名和密码的长度及内容。 */
    private String validate(String username, String password) {
        String name = username == null ? "" : username.replaceAll("(?U)^\\s+|\\s+\\z", "");
        int length = password == null ? 0 : password.codePointCount(0, password.length());
        if (name.isEmpty() || name.codePointCount(0, name.length()) > 64 || name.indexOf(0) >= 0
                || length < 8 || length > 128 || password.matches("(?U)\\s+")) {
            throw new InvalidRequest();
        }
        return name;
    }

    public static class InvalidRequest extends RuntimeException {}
    public static class UsernameExists extends RuntimeException {}
    public static class InvalidCredentials extends RuntimeException {}
}
