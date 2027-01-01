package com.waitflow.common.security;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;

public class UserSessionService {

    private final AuthenticationManager authenticationManager;
    private final SessionAuthenticationStrategy sessionStrategy;
    private final SecurityContextRepository contextRepository;

    UserSessionService(
        AuthenticationManager authenticationManager,
        SessionAuthenticationStrategy sessionStrategy,
        SecurityContextRepository contextRepository
    ) {
        this.authenticationManager = authenticationManager;
        this.sessionStrategy = sessionStrategy;
        this.contextRepository = contextRepository;
    }

    public UserSessionResponse login(
        String username,
        String password,
        HttpServletRequest request,
        HttpServletResponse response
    ) {
        DemoUserPrincipal principal = authenticate(username, password, request).withoutPassword();
        Authentication authentication = UsernamePasswordAuthenticationToken.authenticated(
            principal,
            null,
            principal.getAuthorities()
        );
        sessionStrategy.onAuthentication(authentication, request, response);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        contextRepository.saveContext(context, request, response);
        // 로그인하면서 버린 CSRF Token 대신 새 Token을 Cookie로 내려준다.
        ((CsrfToken) request.getAttribute(CsrfToken.class.getName())).getToken();
        return UserSessionResponse.from(principal);
    }

    private DemoUserPrincipal authenticate(
        String username,
        String password,
        HttpServletRequest request
    ) {
        UsernamePasswordAuthenticationToken token =
            UsernamePasswordAuthenticationToken.unauthenticated(username, password);
        // 로그인 시도 제한이 접속 IP를 사용한다.
        token.setDetails(new WebAuthenticationDetails(request));
        try {
            return (DemoUserPrincipal) authenticationManager.authenticate(token).getPrincipal();
        } catch (BadCredentialsException exception) {
            throw new BusinessException(ErrorCode.LOGIN_FAILED);
        }
    }
}
