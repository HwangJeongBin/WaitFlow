package com.waitflow.common.exception;

import org.springframework.http.HttpStatus;

public enum ErrorCode {
    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "요청 값이 올바르지 않습니다."),
    LOGIN_FAILED(HttpStatus.UNAUTHORIZED, "아이디 또는 비밀번호가 올바르지 않습니다."),
    TOO_MANY_LOGIN_ATTEMPTS(
        HttpStatus.TOO_MANY_REQUESTS,
        "로그인 시도가 너무 많습니다. 잠시 후 다시 시도해 주세요."
    ),
    LOGIN_ID_UNAVAILABLE(HttpStatus.CONFLICT, "사용할 수 없는 아이디입니다."),
    USER_CONTEXT_REQUIRED(HttpStatus.UNAUTHORIZED, "사용자 컨텍스트가 필요합니다."),
    USER_CONTEXT_MISMATCH(HttpStatus.FORBIDDEN, "다른 사용자의 요청을 처리할 수 없습니다."),
    USER_NOT_FOUND(HttpStatus.NOT_FOUND, "사용자를 찾을 수 없습니다."),
    SLOT_NOT_FOUND(HttpStatus.NOT_FOUND, "예약 슬롯을 찾을 수 없습니다."),
    SLOT_ALREADY_EXISTS(HttpStatus.CONFLICT, "같은 서비스와 시작 시간의 일정이 이미 있습니다."),
    SLOT_CLOSED(HttpStatus.CONFLICT, "운영자가 마감한 예약 시간입니다."),
    SLOT_CAPACITY_BELOW_RESERVED(
        HttpStatus.CONFLICT,
        "정원을 현재 예약 인원보다 작게 변경할 수 없습니다."
    ),
    SLOT_FULL(HttpStatus.CONFLICT, "이미 예약이 완료된 시간입니다."),
    ALREADY_RESERVED(HttpStatus.CONFLICT, "이미 예약한 시간입니다."),
    INVALID_IDEMPOTENCY_KEY(HttpStatus.BAD_REQUEST, "Idempotency-Key가 올바르지 않습니다."),
    IDEMPOTENCY_KEY_REUSED(
        HttpStatus.CONFLICT,
        "Idempotency-Key가 다른 예약 요청에 이미 사용되었습니다."
    ),
    ALREADY_HELD(HttpStatus.CONFLICT, "이미 진행 중인 예약 Hold를 보유하고 있습니다."),
    HOLD_UNAVAILABLE(HttpStatus.CONFLICT, "현재 생성 가능한 예약 Hold가 없습니다."),
    HOLD_NOT_FOUND_OR_EXPIRED(HttpStatus.GONE, "예약 Hold가 없거나 만료되었습니다."),
    HOLD_SERVICE_UNAVAILABLE(
        HttpStatus.SERVICE_UNAVAILABLE,
        "예약 Hold 서비스를 일시적으로 사용할 수 없습니다."
    ),
    RESERVATION_NOT_FOUND(HttpStatus.NOT_FOUND, "예약을 찾을 수 없습니다."),
    RESERVATION_SAME_SLOT(HttpStatus.CONFLICT, "현재 예약과 같은 시간입니다."),
    ALREADY_CANCELED(HttpStatus.CONFLICT, "이미 취소된 예약입니다."),
    WAITLIST_NOT_FOUND(HttpStatus.NOT_FOUND, "대기 등록을 찾을 수 없습니다."),
    WAITLIST_NOT_NOTIFIED(HttpStatus.CONFLICT, "알림된 대기 등록만 예약에 사용할 수 있습니다."),
    WAITLIST_RESERVATION_MISMATCH(
        HttpStatus.CONFLICT,
        "대기 등록이 예약 사용자 또는 슬롯과 일치하지 않습니다."
    ),
    ALREADY_WAITING(HttpStatus.CONFLICT, "이미 대기 중인 시간입니다."),
    SLOT_AVAILABLE(HttpStatus.CONFLICT, "현재 예약 가능한 시간입니다.");

    private final HttpStatus status;
    private final String message;

    ErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getMessage() {
        return message;
    }
}

