package com.waitflow.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.waitflow.user.domain.User;
import com.waitflow.user.repository.UserRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

class DemoAccountInitializerTest {

    private final UserRepository userRepository = mock(UserRepository.class);
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(4);

    @Test
    void leavesAccountsUntouchedWithoutConfiguredPassword() {
        initializer(" ").run(null);

        verifyNoInteractions(userRepository);
    }

    @Test
    void assignsLoginIdAndHashToExistingAccounts() {
        String password = UUID.randomUUID().toString();
        User user = demoUser(7L);
        when(userRepository.findDemoAccounts()).thenReturn(List.of(user));

        initializer(password).run(null);

        assertThat(user.getLoginId()).isEqualTo("user7");
        assertThat(user.getPasswordHash()).isNotEqualTo(password);
        assertThat(passwordEncoder.matches(password, user.getPasswordHash())).isTrue();
    }

    @Test
    void keepsHashOnRestartAndReplacesItWhenPasswordChanges() {
        String password = UUID.randomUUID().toString();
        String changed = UUID.randomUUID().toString();
        User user = demoUser(7L);
        when(userRepository.findDemoAccounts()).thenReturn(List.of(user));
        initializer(password).run(null);
        String firstHash = user.getPasswordHash();

        initializer(password).run(null);
        assertThat(user.getPasswordHash()).isEqualTo(firstHash);

        initializer(changed).run(null);
        assertThat(passwordEncoder.matches(changed, user.getPasswordHash())).isTrue();
        assertThat(passwordEncoder.matches(password, user.getPasswordHash())).isFalse();
    }

    private DemoAccountInitializer initializer(String password) {
        return new DemoAccountInitializer(userRepository, passwordEncoder, password);
    }

    private static User demoUser(long id) {
        User user = new User("User " + id);
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }
}
