package com.waitflow.user.service;

import com.waitflow.user.domain.User;
import com.waitflow.user.repository.UserRepository;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 로그인 정보가 없는 기존 데모 사용자에게 로컬 환경 값으로 만든 비밀번호를 부여한다.
 * 환경 값이 비어 있으면 아무것도 바꾸지 않으며, 직접 가입한 계정은 대상이 아니다.
 */
@Component
public class DemoAccountInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoAccountInitializer.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final String demoPassword;

    public DemoAccountInitializer(
        UserRepository userRepository,
        PasswordEncoder passwordEncoder,
        @Value("${waitflow.demo.user-password}") String demoPassword
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.demoPassword = demoPassword;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments arguments) {
        if (demoPassword.isBlank()) {
            log.info("데모 비밀번호가 설정되지 않아 데모 계정 로그인을 준비하지 않습니다.");
            return;
        }
        List<User> accounts = userRepository.findDemoAccounts();
        // 데모 계정은 같은 환경 값을 쓰므로 해시를 한 번만 계산해 함께 사용한다.
        String reusableHash = accounts.stream()
            .map(User::getPasswordHash)
            .filter(hash -> hash != null)
            .findFirst()
            .filter(hash -> passwordEncoder.matches(demoPassword, hash))
            .orElseGet(() -> passwordEncoder.encode(demoPassword));
        accounts.stream()
            .filter(user -> !reusableHash.equals(user.getPasswordHash()))
            .forEach(user -> user.assignCredentials(
                LoginIds.demoAccount(user.getId()),
                reusableHash
            ));
    }
}
