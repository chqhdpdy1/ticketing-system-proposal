package com.ticketing.core.domain;

import java.util.Map;

public record Reply(int status, Map<String, Object> body) {
    public static Reply of(int status, Map<String, Object> body) { return new Reply(status, body); }
    public static Reply error(int status, String code, String message) {
        return of(status, Map.of("code", code, "message", message));
    }
    public static Reply missing() { return error(404, "NOT_FOUND", "대상을 찾을 수 없습니다."); }
    public static Reply conflict(String code) { return error(409, code, "현재 상태에서 요청을 처리할 수 없습니다."); }
    public static Reply invalid() { return error(400, "INVALID_INPUT", "요청 입력을 확인하세요."); }
    public static Reply unavailable() { return error(503, "QUEUE_UNAVAILABLE", "대기열을 일시적으로 사용할 수 없습니다."); }
}
