package com.tomato.live.common.error;

import java.util.UUID;

public record ApiErrorResponse(ErrorDetail error) {

    public record ErrorDetail(String code, String message, String request_id) {
    }

    public static ApiErrorResponse of(String code, String message, String requestId) {
        String effectiveId = (requestId == null || requestId.isBlank())
                ? UUID.randomUUID().toString()
                : requestId;
        return new ApiErrorResponse(new ErrorDetail(code, message, effectiveId));
    }
}
