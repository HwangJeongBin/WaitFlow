package com.waitflow.common.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.waitflow.common.response.ErrorResponse;
import com.waitflow.user.repository.UserRepository;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {

    private static final Pattern DEMO_USERNAME = Pattern.compile("user([1-9][0-9]*)");

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper objectMapper)
        throws Exception {
        return http
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(authorize -> authorize
                .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                .requestMatchers("/api/v1/user/**").hasRole("USER")
                .requestMatchers(HttpMethod.POST, "/api/v1/slots/*/reservations").hasRole("USER")
                .requestMatchers(HttpMethod.POST, "/api/v1/slots/*/holds").hasRole("USER")
                .requestMatchers(HttpMethod.POST, "/api/v1/slots/*/waitlists").hasRole("USER")
                .requestMatchers(HttpMethod.GET, "/api/v1/users/*/reservations").hasRole("USER")
                .requestMatchers(HttpMethod.GET, "/api/v1/users/*/waitlists").hasRole("USER")
                .requestMatchers(HttpMethod.GET, "/api/v1/users/*/holds/active").hasRole("USER")
                .requestMatchers(HttpMethod.POST, "/api/v1/holds/*/confirm").hasRole("USER")
                .requestMatchers(HttpMethod.DELETE, "/api/v1/holds/*").hasRole("USER")
                .requestMatchers(HttpMethod.DELETE, "/api/v1/reservations/*").hasRole("USER")
                .requestMatchers(HttpMethod.PATCH, "/api/v1/reservations/*/slot").hasRole("USER")
                .requestMatchers(HttpMethod.POST, "/api/v1/waitlists/conditions").hasRole("USER")
                .requestMatchers(HttpMethod.DELETE, "/api/v1/waitlists/*").hasRole("USER")
                .anyRequest().permitAll())
            .httpBasic(basic -> basic.authenticationEntryPoint(
                (request, response, exception) -> writeAuthenticationError(
                    request,
                    response,
                    objectMapper
                )
            ))
            .exceptionHandling(exceptions -> exceptions
                .authenticationEntryPoint((request, response, exception) ->
                    writeAuthenticationError(request, response, objectMapper))
                .accessDeniedHandler((request, response, exception) -> writeError(
                    response,
                    HttpServletResponse.SC_FORBIDDEN,
                    request.getRequestURI().startsWith("/api/v1/admin/")
                        ? new ErrorResponse("ADMIN_ACCESS_DENIED", "운영 권한이 없습니다.")
                        : new ErrorResponse("USER_ACCESS_DENIED", "사용자 권한이 없습니다."),
                    objectMapper
                )))
            .build();
    }

    @Bean
    UserDetailsService waitflowUserDetailsService(
        @Value("${waitflow.admin.username}") String adminUsername,
        @Value("${waitflow.admin.password}") String adminPassword,
        @Value("${waitflow.demo.user-password}") String demoUserPassword,
        UserRepository userRepository,
        PasswordEncoder passwordEncoder
    ) {
        String encodedAdminPassword = passwordEncoder.encode(adminPassword);
        String encodedDemoPassword = passwordEncoder.encode(demoUserPassword);
        return username -> {
            if (adminUsername.equals(username)) {
                return User.withUsername(adminUsername)
                    .password(encodedAdminPassword)
                    .roles("ADMIN")
                    .build();
            }
            Matcher matcher = DEMO_USERNAME.matcher(username);
            if (!matcher.matches()) {
                throw new UsernameNotFoundException("User not found");
            }
            long userId;
            try {
                userId = Long.parseLong(matcher.group(1));
            } catch (NumberFormatException exception) {
                throw new UsernameNotFoundException("User not found", exception);
            }
            return userRepository.findById(userId)
                .map(user -> new DemoUserPrincipal(
                    user.getId(),
                    user.getName(),
                    username,
                    encodedDemoPassword
                ))
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));
        };
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    private static void writeAuthenticationError(
        HttpServletRequest request,
        HttpServletResponse response,
        ObjectMapper objectMapper
    ) throws IOException {
        writeError(
            response,
            HttpServletResponse.SC_UNAUTHORIZED,
            request.getRequestURI().startsWith("/api/v1/admin/")
                ? new ErrorResponse(
                    "ADMIN_AUTHENTICATION_REQUIRED",
                    "운영자 로그인이 필요합니다."
                )
                : new ErrorResponse(
                    "USER_AUTHENTICATION_REQUIRED",
                    "사용자 로그인이 필요합니다."
                ),
            objectMapper
        );
    }

    private static void writeError(
        HttpServletResponse response,
        int status,
        ErrorResponse body,
        ObjectMapper objectMapper
    ) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), body);
    }
}
