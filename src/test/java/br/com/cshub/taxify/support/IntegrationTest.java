package br.com.cshub.taxify.support;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Test that needs a real MySQL: tagged {@value #TAG} (so {@code ./mvnw test -Pfast} leaves it out and
 * {@code ./mvnw test -Pintegration} runs only these) and enabled only with {@code DB_HOST=localhost} or
 * {@code 127.0.0.1}, so it never reaches the EC2 database of {@code application-default.yaml}.
 *
 * <p>Every class with {@code @SpringBootTest} or a {@code DB_HOST} condition must carry the {@value #TAG} tag, through
 * this annotation or {@link TaxifySpringBootTest}; {@code TestTaggingGuardTest} fails otherwise.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@Tag(IntegrationTest.TAG)
// the JDBC URL of the Spring context must be local too: otherwise nothing of the class runs, its cleanups included
@ExtendWith(LocalDatabaseOnly.class)
@EnabledIfEnvironmentVariable(named = "DB_HOST", matches = "localhost|127\\.0\\.0\\.1",
        disabledReason = "integration test: only against a local MySQL (DB_HOST=localhost)")
public @interface IntegrationTest {

    /** JUnit tag of the tests that need the database (surefire {@code groups} / {@code excludedGroups}). */
    String TAG = "integration";
}
