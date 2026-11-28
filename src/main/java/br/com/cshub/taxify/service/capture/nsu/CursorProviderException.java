package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.enumerated.CaptureStreamCode;

/** A cursor provider call that failed, classified by the closed list (NSU-RN-21). The message is fixed, never the provider's. */
public class CursorProviderException extends RuntimeException {

    private final CaptureStreamCode code;
    private final Integer status;

    public CursorProviderException(CaptureStreamCode code, Integer status) {
        super("cursor provider call failed: " + code + (status == null ? "" : " (HTTP " + status + ")"));
        this.code = code;
        this.status = status;
    }

    public CaptureStreamCode code() {
        return code;
    }

    public Integer status() {
        return status;
    }

    public boolean rateLimited() {
        return code == CaptureStreamCode.RATE_LIMITED;
    }
}
