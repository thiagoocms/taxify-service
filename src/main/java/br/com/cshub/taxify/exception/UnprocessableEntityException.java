package br.com.cshub.taxify.exception;

/** 422: the request is well formed but its content was refused (e.g. an API key the provider rejects). */
public class UnprocessableEntityException extends BusinessException {

    public UnprocessableEntityException(String code, String message) {
        super(code, message, null, null);
    }

    /** With extra fields at the top of the error body (e.g. the export refusals: total, limit, withoutXml). */
    public UnprocessableEntityException(String code, String message, java.util.Map<String, Object> extras) {
        super(code, message, null, extras);
    }
}
