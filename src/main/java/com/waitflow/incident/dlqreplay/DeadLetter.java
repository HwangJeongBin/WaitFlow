package com.waitflow.incident.dlqreplay;

/**
 * @param key eventId. 읽을 수 없으면 본문 해시를 쓴다.
 * @param readable eventId를 읽었는지 여부
 */
record DeadLetter(String key, boolean readable) {
}
