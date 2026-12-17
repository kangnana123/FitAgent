package com.fitagent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;

@SpringBootApplication
public class FitAgentApplication {
    /** 启动 FitAgent 后端并扫描三层组件。 */
    public static void main(String[] args) {
        SpringApplication.run(FitAgentApplication.class, args);
    }

    /** 创建注册和登录共用的 PBKDF2 密码编码器。 */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new Pbkdf2PasswordEncoder("", 16, 600000,
                Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);
    }
}
