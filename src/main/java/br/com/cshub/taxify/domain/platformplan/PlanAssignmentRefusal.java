package br.com.cshub.taxify.domain.platformplan;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Why a plan assignment was refused (VP-RN-03, 04, 06, 07, 10): the error code, whether it is a 400 (or a 409), the
 * extra fields at the top of the error body and the arguments of its message. Becomes the HTTP error in
 * {@code PlatformFirmPlanValidation}.
 */
public final class PlanAssignmentRefusal extends RuntimeException {

    private final String code;
    private final boolean badRequest;
    private final Map<String, Object> extras;
    private final List<String> args;

    private PlanAssignmentRefusal(String code, boolean badRequest, Map<String, Object> extras, List<String> args) {
        super(code, null, false, false);
        this.code = code;
        this.badRequest = badRequest;
        this.extras = extras == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(extras));
        this.args = args == null ? List.of() : List.copyOf(args);
    }

    public static PlanAssignmentRefusal badRequest(String code) {
        return new PlanAssignmentRefusal(code, true, null, null);
    }

    public static PlanAssignmentRefusal badRequest(String code, Map<String, Object> extras, List<String> args) {
        return new PlanAssignmentRefusal(code, true, extras, args);
    }

    public static PlanAssignmentRefusal conflict(String code) {
        return new PlanAssignmentRefusal(code, false, null, null);
    }

    public static PlanAssignmentRefusal conflict(String code, Map<String, Object> extras, List<String> args) {
        return new PlanAssignmentRefusal(code, false, extras, args);
    }

    public String code() {
        return code;
    }

    public boolean isBadRequest() {
        return badRequest;
    }

    public Map<String, Object> extras() {
        return extras;
    }

    public List<String> args() {
        return args;
    }
}
