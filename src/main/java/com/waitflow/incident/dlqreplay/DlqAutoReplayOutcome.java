package com.waitflow.incident.dlqreplay;

enum DlqAutoReplayOutcome {
    /** 브로커나 DB가 비정상이거나 정상 유지 시간을 채우지 못했다. */
    NOT_HEALTHY,
    EMPTY,
    /** 다른 실행이 진행 중이다. */
    BUSY,
    /** 대상만 기록했다. */
    RECORDED,
    COMPLETED,
    /** 꺼져 있어 실행하지 않았거나 도중에 멈췄다. */
    STOPPED,
    /** 더 재처리하면 안 되는 메시지를 만나 스스로 멈추고 알렸다. */
    BLOCKED,
    /** 브로커나 DB가 끊겨 도중에 멈췄다. */
    INTERRUPTED
}
