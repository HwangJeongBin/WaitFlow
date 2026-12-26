package com.waitflow.incident.task;

import com.waitflow.incident.domain.Incident;
import com.waitflow.incident.domain.IncidentSignal;
import com.waitflow.incident.domain.IncidentTaskType;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/** 알림과 Issue에 쓰는 문구를 만든다. */
public final class IncidentText {

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter TIME =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'KST'");

    private IncidentText() {
    }

    static String notification(IncidentTaskType type, Incident incident) {
        String title = switch (type) {
            case NOTIFY_REOPENED -> "장애 재발";
            case NOTIFY_RESOLVED -> "장애 복구";
            default -> "장애 발생";
        };
        String text = "[%s] %s (%s)\n%s\n시작: %s".formatted(
            title, incident.alertName(), incident.severity(), incident.summary(),
            time(incident.startedAt())
        );
        if (type == IncidentTaskType.NOTIFY_RESOLVED && incident.resolvedAt() != null) {
            text += "\n복구: " + time(incident.resolvedAt());
        }
        if (incident.issueUrl() != null) {
            text += "\n" + incident.issueUrl();
        }
        return text;
    }

    /** Database에 기록하기 전에 보내는 최초 알림. */
    public static String directNotification(IncidentSignal signal) {
        return ("""
            [장애 발생] %s (%s)
            %s
            시작: %s
            데이터베이스에 기록하지 못해 먼저 알립니다. Issue와 원인 분석은 기록된 뒤에 만듭니다."""
        ).formatted(
            signal.alertName(), signal.severity(), signal.summary(), time(signal.startedAt())
        );
    }

    static String issueTitle(Incident incident) {
        return "[장애] " + incident.alertName() + " (" + incident.severity() + ")";
    }

    static String issueBody(Incident incident) {
        return """
            ## 감지된 장애

            | 항목 | 내용 |
            | --- | --- |
            | 경보 | %s |
            | 심각도 | %s |
            | 구성 요소 | %s |
            | 시작 | %s |
            | 실행 버전 | %s |

            **요약**: %s

            **설명**: %s

            원인 분석은 준비되면 댓글로 추가됩니다. 롤백, 차단, 재시작은 자동으로 실행하지 않습니다.
            복구가 확인되어도 Issue는 자동으로 닫지 않습니다.
            """.formatted(
            cell(incident.alertName()),
            cell(incident.severity()),
            cell(incident.component()),
            time(incident.startedAt()),
            version(incident.gitSha()),
            plain(incident.summary()),
            plain(incident.description())
        );
    }

    static String reopened(Incident incident) {
        String text = "같은 경보가 다시 발생했습니다. (누적 %d회, 최근 발생 %s)".formatted(
            incident.occurrence(), time(incident.startedAt())
        );
        if (!Objects.equals(incident.gitSha(), incident.lastGitSha())) {
            text += "\n\n처음 발생했을 때와 실행 버전이 다릅니다. (처음 %s, 이번 %s)"
                .formatted(version(incident.gitSha()), version(incident.lastGitSha()))
                + " 위의 원인 분석은 처음 버전을 기준으로 합니다.";
        }
        return text;
    }

    static String resolved(Incident incident) {
        return incident.resolvedAt() == null
            ? "경보가 해제되었다가 다시 발생했습니다."
            : "경보가 해제되었습니다. (복구 %s)".formatted(time(incident.resolvedAt()));
    }

    /** 외부에서 온 문자열이 멘션, HTML 주석이나 새 Markdown 블록으로 해석되지 않게 한다. */
    public static String plain(String value) {
        return value == null ? "" : value
            .replaceAll("\\s+", " ")
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("@", "@\u200B")
            .replace("[", "\\[")
            .replace("]", "\\]")
            .strip();
    }

    private static String version(String gitSha) {
        return gitSha == null ? "알 수 없음" : gitSha;
    }

    private static String cell(String value) {
        return plain(value).replace("|", "\\|");
    }

    private static String time(OffsetDateTime value) {
        return TIME.format(value.atZoneSameInstant(ZONE));
    }
}
