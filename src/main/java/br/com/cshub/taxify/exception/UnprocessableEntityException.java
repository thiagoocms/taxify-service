package br.com.cshub.taxify.exception;

/** 422: the request is well formed but its content was refused (e.g. an API key the provider rejects). */
public class UnprocessableEntityException extends BusinessException {

    public UnprocessableEntityException(String code, String message) {
        super(code, message, null, null);
    }
}
