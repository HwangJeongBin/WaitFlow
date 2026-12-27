package com.waitflow.incident;

import static org.assertj.core.api.Assertions.assertThat;

import com.waitflow.incident.change.ChangeCollector;
import com.waitflow.incident.change.DeploymentRecorder;
import com.waitflow.incident.config.IncidentDatabaseConfiguration;
import com.waitflow.incident.exception.ExceptionIncidentMonitor;
import com.waitflow.incident.external.GitHubChangeClient;
import com.waitflow.incident.external.GitHubIssueClient;
import com.waitflow.incident.external.IncidentNotifier;
import com.waitflow.incident.ingest.AlertmanagerWebhookController;
import com.waitflow.incident.ingest.IncidentIntake;
import com.waitflow.incident.task.IncidentTaskRunner;
import com.waitflow.incident.task.IncidentTaskWorker;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IncidentDisabledByDefaultIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private ApplicationContext context;
    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void createsNeitherTheEndpointNorTheWorker() {
        for (Class<?> type : new Class<?>[] {
            AlertmanagerWebhookController.class,
            IncidentIntake.class,
            ExceptionIncidentMonitor.class,
            IncidentTaskWorker.class,
            IncidentTaskRunner.class,
            IncidentNotifier.class,
            GitHubIssueClient.class,
            GitHubChangeClient.class,
            DeploymentRecorder.class,
            ChangeCollector.class,
            IncidentDatabaseConfiguration.class
        }) {
            assertThat(context.getBeanNamesForType(type)).as(type.getSimpleName()).isEmpty();
        }
    }

    @Test
    void doesNotAcceptAlerts() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth("any-token-of-sufficient-length");

        var response = rest.postForEntity(
            "/api/v1/internal/incidents/alertmanager",
            new HttpEntity<>("{\"alerts\":[]}", headers),
            String.class
        );

        assertThat(response.getStatusCode().is2xxSuccessful()).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM incidents", Integer.class)).isZero();
    }
}
