package com.waitflow.common.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.common.metrics.WaitflowMetrics;
import com.waitflow.common.response.ErrorResponse;
import com.waitflow.user.repository.UserRepository;
import com.waitflow.user.service.LoginIds;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.session.CompositeSessionAuthenticationStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 운영자·내부 API와 Actuator는 요청마다 인증하는 무상태 Chain, 사용자 API는 서버 Session Chain으로 나눈다.
 * 두 Chain은 인증 수단을 공유하지 않아 한쪽의 로그인 정보가 다른 쪽에서 받아들여지지 않는다.
 */
@Configuration
@EnableConfigurationProperties(LoginLimitProperties.class)
public class SecurityConfig {

    @Bean
    @Order(1)
    SecurityFilterChain operatorSecurityFilterChain(
        HttpSecurity http,
        ObjectMapper objectMapper,
        PasswordEncoder passwordEncoder,
        LoginAttemptLimiter loginAttemptLimiter,
        WaitflowMetrics metrics,
        @Value("${waitflow.admin.username}") String adminUsername,
        @Value("${waitflow.admin.password}") String adminPassword
    ) throws Exception {
        AuthenticationEntryPoint entryPoint = authenticationEntryPoint(
            objectMapper,
            new ErrorResponse("ADMIN_AUTHENTICATION_REQUIRED", "운영자 로그인이 필요합니다.")
        );
        return http
            .securityMatcher("/api/v1/admin/**", "/api/v1/internal/**", "/actuator/**")
            // Cookie로 인증하지 않으므로 다른 사이트가 인증된 요청을 대신 보낼 수 없다.
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authenticationManager(new RateLimitedAuthenticationManager(
                new ProviderManager(passwordProvider(
                    adminDetailsService(
                        adminUsername,
                        passwordEncoder.encode(adminPassword)
                    ),
                    passwordEncoder
                )),
                loginAttemptLimiter,
                LoginScope.ADMIN,
                metrics
            ))
            .authorizeHttpRequests(authorize -> authorize
                .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                // 내부 Webhook은 Controller가 Bearer Token을 직접 검증하고, Actuator 접근은 배포망에서 제한한다.
                .anyRequest().permitAll())
            .httpBasic(basic -> basic.authenticationEntryPoint(entryPoint))
            .exceptionHandling(exceptions -> exceptions
                .authenticationEntryPoint(entryPoint)
                .accessDeniedHandler(accessDeniedHandler(
                    objectMapper,
                    new ErrorResponse("ADMIN_ACCESS_DENIED", "운영 권한이 없습니다.")
                )))
            .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain userSecurityFilterChain(
        HttpSecurity http,
        ObjectMapper objectMapper,
        CsrfTokenRepository csrfTokenRepository,
        SecurityContextRepository securityContextRepository,
        @Value("${server.servlet.session.cookie.name}") String sessionCookieName
    ) throws Exception {
        return http
            .csrf(csrf -> csrf
                .csrfTokenRepository(csrfTokenRepository)
                .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
            .securityContext(context ->
                context.securityContextRepository(securityContextRepository))
            // 로그인하지 않은 요청이 Session을 만들지 않게 한다.
            .requestCache(AbstractHttpConfigurer::disable)
            .httpBasic(AbstractHttpConfigurer::disable)
            .formLogin(AbstractHttpConfigurer::disable)
            .logout(logout -> logout
                .logoutUrl("/api/v1/auth/logout")
                .deleteCookies(sessionCookieName)
                .logoutSuccessHandler(
                    new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)
                ))
            .authorizeHttpRequests(authorize -> authorize
                .requestMatchers("/api/v1/user/**", "/api/v1/me/**").hasRole("USER")
                .requestMatchers(HttpMethod.POST, "/api/v1/slots/*/reservations").hasRole("USER")
                .requestMatchers(HttpMethod.POST, "/api/v1/slots/*/holds").hasRole("USER")
                .requestMatchers(HttpMethod.POST, "/api/v1/slots/*/waitlists").hasRole("USER")
                .requestMatchers(HttpMethod.POST, "/api/v1/holds/*/confirm").hasRole("USER")
                .requestMatchers(HttpMethod.DELETE, "/api/v1/holds/*").hasRole("USER")
                .requestMatchers(HttpMethod.DELETE, "/api/v1/reservations/*").hasRole("USER")
                .requestMatchers(HttpMethod.PATCH, "/api/v1/reservations/*/slot").hasRole("USER")
                .requestMatchers(HttpMethod.POST, "/api/v1/waitlists/conditions").hasRole("USER")
                .requestMatchers(HttpMethod.DELETE, "/api/v1/waitlists/*").hasRole("USER")
                .anyRequest().permitAll())
            .exceptionHandling(exceptions -> exceptions
                .authenticationEntryPoint(authenticationEntryPoint(
                    objectMapper,
                    new ErrorResponse("USER_AUTHENTICATION_REQUIRED", "사용자 로그인이 필요합니다.")
                ))
                .accessDeniedHandler(accessDeniedHandler(
                    objectMapper,
                    new ErrorResponse("USER_ACCESS_DENIED", "사용자 권한이 없습니다.")
                )))
            .build();
    }

    @Bean
    UserSessionService userSessionService(
        UserRepository userRepository,
        PasswordEncoder passwordEncoder,
        CsrfTokenRepository csrfTokenRepository,
        SecurityContextRepository securityContextRepository,
        LoginAttemptLimiter loginAttemptLimiter,
        WaitflowMetrics metrics
    ) {
        CsrfAuthenticationStrategy csrfStrategy =
            new CsrfAuthenticationStrategy(csrfTokenRepository);
        csrfStrategy.setRequestHandler(new CsrfTokenRequestAttributeHandler());
        return new UserSessionService(
            new RateLimitedAuthenticationManager(
                new ProviderManager(
                    passwordProvider(userDetailsService(userRepository), passwordEncoder)
                ),
                loginAttemptLimiter,
                LoginScope.USER,
                metrics
            ),
            new CompositeSessionAuthenticationStrategy(
                List.of(new ChangeSessionIdAuthenticationStrategy(), csrfStrategy)
            ),
            securityContextRepository
        );
    }

    @Bean
    LoginAttemptLimiter loginAttemptLimiter(
        LoginLimitProperties properties,
        JdbcClient jdbcClient,
        PlatformTransactionManager transactionManager
    ) {
        return new LoginAttemptLimiter(properties, jdbcClient, transactionManager);
    }

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    /** 화면 Script가 Cookie의 Token을 읽어 Header로 되돌려 보내야 하므로 HttpOnly를 쓰지 않는다. */
    @Bean
    CsrfTokenRepository csrfTokenRepository() {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookiePath("/");
        repository.setCookieCustomizer(cookie -> cookie.sameSite("Lax"));
        return repository;
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    /** 계정이 없을 때도 같은 비용의 해시 비교를 수행하고 같은 예외로 응답한다. */
    private static DaoAuthenticationProvider passwordProvider(
        UserDetailsService userDetailsService,
        PasswordEncoder passwordEncoder
    ) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder);
        return provider;
    }

    private static UserDetailsService adminDetailsService(
        String adminUsername,
        String encodedPassword
    ) {
        return username -> {
            if (!adminUsername.equals(username)) {
                throw new UsernameNotFoundException("User not found");
            }
            return User.withUsername(adminUsername)
                .password(encodedPassword)
                .roles("ADMIN")
                .build();
        };
    }

    private static UserDetailsService userDetailsService(UserRepository userRepository) {
        return username -> userRepository.findByLoginId(LoginIds.normalize(username))
            .map(user -> new DemoUserPrincipal(
                user.getId(),
                user.getName(),
                user.getLoginId(),
                user.getPasswordHash()
            ))
            .orElseThrow(() -> new UsernameNotFoundException("User not found"));
    }

    private static AuthenticationEntryPoint authenticationEntryPoint(
        ObjectMapper objectMapper,
        ErrorResponse body
    ) {
        return (request, response, exception) -> {
            if (exception instanceof TooManyLoginAttemptsException limited) {
                response.setHeader(
                    HttpHeaders.RETRY_AFTER,
                    Long.toString(limited.getRetryAfterSeconds())
                );
                writeError(
                    response,
                    HttpStatus.TOO_MANY_REQUESTS.value(),
                    ErrorResponse.from(ErrorCode.TOO_MANY_LOGIN_ATTEMPTS),
                    objectMapper
                );
                return;
            }
            writeError(response, HttpServletResponse.SC_UNAUTHORIZED, body, objectMapper);
        };
    }

    private static AccessDeniedHandler accessDeniedHandler(
        ObjectMapper objectMapper,
        ErrorResponse body
    ) {
        return (request, response, exception) -> writeError(
            response,
            HttpServletResponse.SC_FORBIDDEN,
            exception instanceof CsrfException
                ? new ErrorResponse("CSRF_TOKEN_INVALID", "보안 토큰이 없거나 만료되었습니다.")
                : body,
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
