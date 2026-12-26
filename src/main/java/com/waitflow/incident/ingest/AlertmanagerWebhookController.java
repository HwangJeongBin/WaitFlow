package com.waitflow.incident.ingest;

import com.waitflow.common.response.ErrorResponse;
import com.waitflow.incident.config.ConditionalOnIncidentEnabled;
import com.waitflow.incident.config.IncidentProperties;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnIncidentEnabled
public class AlertmanagerWebhookController {

    private final IncidentIngestService ingestService;
    private final byte[] expectedAuthorization;

    public AlertmanagerWebhookController(
        IncidentIngestService ingestService,
        IncidentProperties properties
    ) {
        this.ingestService = ingestService;
        this.expectedAuthorization = ("Bearer " + properties.webhookToken())
            .getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping("/api/v1/internal/incidents/alertmanager")
    public ResponseEntity<ErrorResponse> receive(
        @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
        @Valid @RequestBody AlertmanagerWebhookRequest request
    ) {
        if (!isAuthorized(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(new ErrorResponse(
                "INCIDENT_WEBHOOK_UNAUTHORIZED",
                "경보 수신 인증에 실패했습니다."
            ));
        }
        request.alerts().forEach(alert -> ingestService.ingest(alert.toSignal()));
        return ResponseEntity.accepted().build();
    }

    private boolean isAuthorized(String authorization) {
        return authorization != null && MessageDigest.isEqual(
            expectedAuthorization,
            authorization.getBytes(StandardCharsets.UTF_8)
        );
    }
}
