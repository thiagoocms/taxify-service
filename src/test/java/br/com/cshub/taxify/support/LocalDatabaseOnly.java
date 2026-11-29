package br.com.cshub.taxify.support;

import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.Map;

/**
 * Guard of every integration test class ({@link IntegrationTest}): before anything of the class runs - no
 * {@code @BeforeAll}, {@code @BeforeEach} nor, above all, the {@code @AfterEach}/{@code @AfterAll} that DELETE rows -
 * the JDBC URL of each DataSource of the Spring context must be a local MySQL ({@code localhost}/{@code 127.0.0.1}).
 * {@code DB_HOST=localhost} alone is not enough: a configuration that ignores it (the {@code application-default.yaml}
 * points to production) would connect elsewhere, and an {@code assume} in {@code @BeforeEach} does not stop the
 * {@code @AfterEach} in JUnit 5. A class that would connect anywhere else is disabled as a whole.
 */
public class LocalDatabaseOnly implements ExecutionCondition {

    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
        if (context.getTestMethod().isPresent() || context.getTestClass().isEmpty()) {
            return ConditionEvaluationResult.enabled("checked on the class");
        }
        // first DB_HOST, whatever the order of the conditions: without it, no Spring context is ever loaded here
        // (loading it would run Flyway against whatever the configuration points to)
        String host = System.getenv("DB_HOST");
        if (host == null || !(host.equals("localhost") || host.equals("127.0.0.1"))) {
            return ConditionEvaluationResult.disabled("integration test: only against a local MySQL (DB_HOST=localhost)");
        }
        Class<?> testClass = context.getTestClass().get();
        if (!AnnotatedElementUtils.hasAnnotation(testClass, SpringBootTest.class)) {
            // without Spring the class builds its JDBC URL from DB_HOST, already required to be local by @IntegrationTest
            return ConditionEvaluationResult.enabled("no Spring context");
        }
        ApplicationContext spring = SpringExtension.getApplicationContext(context);
        for (Map.Entry<String, DataSource> dataSource : spring.getBeansOfType(DataSource.class).entrySet()) {
            String url = new JdbcTemplate(dataSource.getValue()).execute((Connection c) -> c.getMetaData().getURL());
            if (!isLocal(url)) {
                return ConditionEvaluationResult.disabled("integration test disabled: DataSource " + dataSource.getKey()
                        + " is not a local MySQL");
            }
        }
        return ConditionEvaluationResult.enabled("local MySQL");
    }

    public static boolean isLocal(String url) {
        return url != null && (url.startsWith("jdbc:mysql://localhost:") || url.startsWith("jdbc:mysql://127.0.0.1:")
                || url.startsWith("jdbc:mysql://localhost/") || url.startsWith("jdbc:mysql://127.0.0.1/"));
    }

    /** For a cleanup that deletes rows: refuses (throws) when the connection is not a local MySQL. */
    public static void requireLocal(JdbcTemplate jdbc) {
        String url = jdbc.execute((Connection c) -> c.getMetaData().getURL());
        if (!isLocal(url)) {
            throw new IllegalStateException("refusing to clean a database that is not a local MySQL");
        }
    }
}
