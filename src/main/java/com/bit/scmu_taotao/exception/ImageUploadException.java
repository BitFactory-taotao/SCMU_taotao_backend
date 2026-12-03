package com.bit.scmu_taotao.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
public class ImageUploadException extends RuntimeException {

    private final Reason reason;

    public ImageUploadException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    @Getter
    @RequiredArgsConstructor
    public enum Reason {
        INVALID_UPLOAD_REQUEST(400),
        INVALID_IMAGE(400),
        UPLOAD_ID_CONFLICT(409),
        UPLOAD_RESULT_UNKNOWN(503),
        UPLOAD_UNAVAILABLE(503);

        private final int code;
    }
}
