package br.com.cshub.taxify.exception;

import java.util.Map;

/** 413 - a body above the limit of its route (the bulk certificate import, CI-RN-03). */
public class PayloadTooLargeException extends BusinessException {

    public static final String DEFAULT_CODE = "error.generic.payload.too.large";

    public PayloadTooLargeException(String code, String message, Map<String, Object> extras) {
        super(code, message, null, extras);
    }
}
