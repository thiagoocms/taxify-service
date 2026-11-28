package br.com.cshub.taxify.support;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.platform.commons.support.AnnotationSupport;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.util.ClassUtils;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Keeps {@code ./mvnw test -Pfast} honest: every test class that starts Spring or needs the database carries the
 * {@value IntegrationTest#TAG} tag (through {@link IntegrationTest} or {@link TaxifySpringBootTest}). Without the tag
 * such a class would slip into the fast run, start a context or, worse, try the database of
 * {@code application-default.yaml}.
 *
 * <p>"Needs the database" = {@code @SpringBootTest} (direct or composed) or an {@code @EnabledIfEnvironmentVariable}
 * on {@code DB_HOST}, {@code DB_NAME} or {@code QA_PERF}.
 */
class TestTaggingGuardTest {

    private static final List<String> BASE_PACKAGES = List.of("br.com.cshub.taxify", "db.migration", "legacy");
    private static final Set<String> DATABASE_VARIABLES = Set.of("DB_HOST", "DB_NAME", "QA_PERF");

    @Test
    void everySpringOrDatabaseTestIsTaggedIntegration() {
        List<Class<?>> needingDatabase = scanTestClasses().filter(TestTaggingGuardTest::needsDatabase).toList();

        // sanity: the scan does find the integration tests (the suite has dozens of them)
        assertThat(needingDatabase).hasSizeGreaterThan(20);
        assertThat(needingDatabase.stream().filter(type -> !taggedIntegration(type)).map(Class::getName))
                .as("annotate with @IntegrationTest (database without Spring) or @TaxifySpringBootTest (Spring)")
                .isEmpty();
    }

    @Test
    void theSharedAnnotationsCarryTheTagAndTheLocalDatabaseCondition() {
        assertThat(taggedIntegration(Annotated.class)).isTrue();
        assertThat(AnnotationSupport.findRepeatableAnnotations(Annotated.class, EnabledIfEnvironmentVariable.class))
                .singleElement()
                .satisfies(condition -> {
                    assertThat(condition.named()).isEqualTo("DB_HOST");
                    assertThat(condition.matches()).isEqualTo("localhost|127\\.0\\.0\\.1");
                });
        assertThat(AnnotationSupport.isAnnotated(Annotated.class, SpringBootTest.class)).isTrue();
    }

    @TaxifySpringBootTest
    private static final class Annotated {
    }

    private static Stream<Class<?>> scanTestClasses() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter((reader, factory) -> mayNeedDatabase(reader.getAnnotationMetadata()));
        return BASE_PACKAGES.stream()
                .flatMap(base -> scanner.findCandidateComponents(base).stream())
                .<Class<?>>map(definition -> ClassUtils.resolveClassName(definition.getBeanClassName(),
                        TestTaggingGuardTest.class.getClassLoader()))
                .distinct();
    }

    private static boolean mayNeedDatabase(AnnotationMetadata metadata) {
        MergedAnnotations annotations = metadata.getAnnotations();
        return annotations.isPresent(SpringBootTest.class) || annotations.isPresent(EnabledIfEnvironmentVariable.class)
                || annotations.isPresent("org.junit.jupiter.api.condition.EnabledIfEnvironmentVariables");
    }

    private static boolean needsDatabase(Class<?> type) {
        return AnnotationSupport.isAnnotated(type, SpringBootTest.class)
                || AnnotationSupport.findRepeatableAnnotations(type, EnabledIfEnvironmentVariable.class).stream()
                .anyMatch(condition -> DATABASE_VARIABLES.contains(condition.named()));
    }

    private static boolean taggedIntegration(Class<?> type) {
        return AnnotationSupport.findRepeatableAnnotations(type, Tag.class).stream()
                .anyMatch(tag -> IntegrationTest.TAG.equals(tag.value()));
    }
}
