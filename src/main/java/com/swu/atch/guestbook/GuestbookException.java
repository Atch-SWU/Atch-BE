package com.swu.atch.guestbook;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
class GuestbookException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    GuestbookException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    static GuestbookException unavailable() {
        return new GuestbookException(HttpStatus.SERVICE_UNAVAILABLE, "GUESTBOOK_UNAVAILABLE",
                "방명록에 연결할 수 없어요. 잠시 후 다시 시도해 주세요.");
    }
}
