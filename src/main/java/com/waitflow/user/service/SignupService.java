package com.waitflow.user.service;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.user.domain.User;
import com.waitflow.user.dto.SignupRequest;
import com.waitflow.user.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class SignupService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final String adminLoginId;

    public SignupService(
        UserRepository userRepository,
        PasswordEncoder passwordEncoder,
        @Value("${waitflow.admin.username}") String adminUsername
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.adminLoginId = LoginIds.normalize(adminUsername);
    }

    public void signup(SignupRequest request) {
        String loginId = LoginIds.normalize(request.username());
        if (loginId.equals(adminLoginId)
            || LoginIds.isReservedForDemo(loginId)
            || userRepository.existsByLoginId(loginId)) {
            throw new BusinessException(ErrorCode.LOGIN_ID_UNAVAILABLE);
        }
        // 느린 해시 계산이 DB Connection을 점유하지 않도록 Transaction 밖에서 실행한다.
        String passwordHash = passwordEncoder.encode(request.password());
        try {
            userRepository.saveAndFlush(
                User.register(request.name().trim(), loginId, passwordHash)
            );
        } catch (DataIntegrityViolationException exception) {
            throw new BusinessException(ErrorCode.LOGIN_ID_UNAVAILABLE);
        }
    }
}
