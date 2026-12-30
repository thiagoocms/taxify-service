package br.com.cshub.taxify.exception;

/** 404 - also what another tenant's record answers (never 403). */
public class ResourceNotFoundException extends BusinessException {

    public static final String DEFAULT_CODE = "error.entity.not.found";

    public ResourceNotFoundException() {
        this("Resource Not Found");
    }

    public ResourceNotFoundException(String msg) {
        this(DEFAULT_CODE, msg);
    }

    public ResourceNotFoundException(String code, String message) {
        super(code, message, null, null);
    }

    /** With extra fields at the top of the error body (e.g. the {@code numeroItem} of an item not found). */
    public ResourceNotFoundException(String code, String message, java.util.Map<String, Object> extras) {
        super(code, message, null, extras);
    }
}
