package com.quant.backend.auth;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.http.HttpMethod;


@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, JwtService jwtService, UserJpaRepository users, ImportQuota importQuota) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .httpBasic(h -> h.disable())
                .formLogin(f -> f.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(e -> e.authenticationEntryPoint((request, response, authException) -> {
                    JsonErrorWriter.write(response, 401, "unauthorized", "Missing or invalid authentication");
                }))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/debug/**", "/api/debug/**", "/h2-console/**").denyAll()
                        .requestMatchers(HttpMethod.GET, "/api/health").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login", "/api/auth/register").permitAll()
                        .anyRequest().authenticated()
                )

                .addFilterBefore(
                        new JwtAuthFilter(jwtService, users),
                        org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter.class
                ).addFilterAfter(new ImportRequestFilter(importQuota),
                        org.springframework.security.web.access.intercept.AuthorizationFilter.class);

        return http.build();
    }
}
