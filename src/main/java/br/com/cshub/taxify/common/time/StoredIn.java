package br.com.cshub.taxify.common.time;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares the zone a {@code LocalDateTime} of a DTO (or entity) is stored in. The JSON serializer reads it: {@link
 * StoredZone#UTC} and {@link StoredZone#RECIFE} go out as an offset date-time in Recife ({@code -03:00}), {@link
 * StoredZone#SOURCE} goes out as it is. Every {@code LocalDateTime} of a DTO must carry it (guard test
 * {@code StoredInGuardTest}), so a new field cannot reach the screen with an unknown zone.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
public @interface StoredIn {

    StoredZone value();
}
