package com.waitflow.incident.change;

/** {@code gitSha}가 null이면 버전을 알 수 없는 배포다. */
public record Deployment(long id, String gitSha) {
}
