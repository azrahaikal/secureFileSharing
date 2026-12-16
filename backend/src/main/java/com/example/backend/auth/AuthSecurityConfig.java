package com.example.backend.auth;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
public class AuthSecurityConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        // Spring Security 5.8+ Argon2id defaults: saltLength=16, hashLength=32, parallelism=1, memory=16384 KiB, iterations=2
        return Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }
}