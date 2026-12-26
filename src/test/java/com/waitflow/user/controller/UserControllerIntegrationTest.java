package com.waitflow.user.controller;

import static com.waitflow.support.UserApiTestRequest.userEntity;
import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.user.domain.User;
import com.waitflow.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UserControllerIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private UserRepository userRepository;

    /** 가입자 목록과 ID는 누구에게도 공개하지 않는다. */
    @Test
    void doesNotExposeUserList() {
        userRepository.saveAndFlush(new User("User 11"));

        ResponseEntity<String> anonymous = restTemplate.getForEntity(
            "/api/v1/users",
            String.class
        );
        ResponseEntity<String> signedIn = restTemplate.exchange(
            "/api/v1/users",
            HttpMethod.GET,
            userEntity(1L),
            String.class
        );

        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(signedIn.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(anonymous.getBody()).doesNotContain("User 1");
        assertThat(signedIn.getBody()).doesNotContain("User 1");
    }
}
