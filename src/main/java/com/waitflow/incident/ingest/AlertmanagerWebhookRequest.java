package com.waitflow.incident.ingest;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.waitflow.incident.domain.IncidentSignal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AlertmanagerWebhookRequest(
    @NotNull @Size(max = 100) List<@Valid @NotNull Alert> alerts
) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Alert(
        @NotNull @Pattern(regexp = "firing|resolved") String status,
        @NotNull Map<String, String> labels,
        Map<String, String> annotations,
        @NotNull OffsetDateTime startsAt,
        OffsetDateTime endsAt,
        @NotBlank @Size(max = 100) String fingerprint
    ) {

        IncidentSignal toSignal() {
            Map<String, String> notes = annotations == null ? Map.of() : annotations;
            return new IncidentSignal(
                "firing".equals(status),
                fingerprint,
                text(labels, "alertname", 200),
                text(labels, "severity", 50),
                text(labels, "component", 100),
                text(notes, "summary", 500),
                text(notes, "description", 2000),
                toDatabasePrecision(startsAt),
                endsAt == null ? null : toDatabasePrecision(endsAt)
            );
        }

        private static String text(Map<String, String> values, String key, int maxLength) {
            String value = values.get(key);
            if (value == null || value.isBlank()) {
                return "unknown";
            }
            return value.length() <= maxLength ? value : value.substring(0, maxLength);
        }

        /** Alertmanager는 나노초, PostgreSQL은 마이크로초라서 비교 전에 맞춘다. */
        private static OffsetDateTime toDatabasePrecision(OffsetDateTime value) {
            return value.withOffsetSameInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        }
    }
}
