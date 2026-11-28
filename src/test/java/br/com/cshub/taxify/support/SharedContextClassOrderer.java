package br.com.cshub.taxify.support;

import org.junit.jupiter.api.ClassDescriptor;
import org.junit.jupiter.api.ClassOrderer;
import org.junit.jupiter.api.ClassOrdererContext;
import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.MergedAnnotation;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.core.annotation.MergedAnnotations.SearchStrategy;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Class order of the suite ({@code junit-platform.properties}): the tests without database first (quick feedback), then
 * the {@link IntegrationTest integration} ones with the classes that share a Spring context next to each other.
 *
 * <p>Spring keeps at most {@code spring.test.context.cache.maxSize} contexts (see {@code spring.properties}; each one
 * holds a connection pool). In plain alphabetical order the classes of the shared {@link TaxifySpringBootTest} context
 * are spread among a dozen classes with a context of their own, so the shared one is evicted and started again; side by
 * side it starts once. Only the position of whole classes changes: the order is stable (the original order is kept
 * inside each group) and the methods of each class are untouched. Nested classes keep their order.
 */
public class SharedContextClassOrderer implements ClassOrderer {

    private static final Set<String> BEAN_OVERRIDES = Set.of(
            "org.springframework.test.context.bean.override.mockito.MockitoBean",
            "org.springframework.test.context.bean.override.mockito.MockitoSpyBean",
            "org.springframework.test.context.bean.override.convention.TestBean");

    @Override
    public void orderClasses(ClassOrdererContext context) {
        List<? extends ClassDescriptor> classes = context.getClassDescriptors();
        if (classes.stream().anyMatch(descriptor -> descriptor.getTestClass().getEnclosingClass() != null)) {
            return; // @Nested classes: declaration order, as before
        }
        Map<String, Integer> firstPosition = new HashMap<>();
        for (int i = 0; i < classes.size(); i++) {
            firstPosition.putIfAbsent(contextGroup(classes.get(i).getTestClass()), i);
        }
        context.getClassDescriptors().sort(Comparator
                .comparing((ClassDescriptor descriptor) -> isIntegration(descriptor.getTestClass()))
                .thenComparing(descriptor -> firstPosition.get(contextGroup(descriptor.getTestClass()))));
    }

    /**
     * Classes with the same group get the same Spring context: only {@link TaxifySpringBootTest} and nothing that
     * changes the context (own properties, beans, bean overrides, {@code @DirtiesContext}). Any other class is a group
     * of its own.
     */
    static String contextGroup(Class<?> type) {
        MergedAnnotations annotations = MergedAnnotations.from(type, SearchStrategy.TYPE_HIERARCHY);
        MergedAnnotation<SpringBootTest> springBootTest = annotations.get(SpringBootTest.class);
        if (!annotations.isPresent(TaxifySpringBootTest.class) || annotations.isPresent(TestPropertySource.class)
                || annotations.isPresent(DirtiesContext.class) || annotations.isPresent(ContextConfiguration.class)
                || hasOwnBeans(type)) {
            return type.getName();
        }
        return "shared:" + springBootTest.getEnum("webEnvironment", SpringBootTest.WebEnvironment.class);
    }

    private static boolean hasOwnBeans(Class<?> type) {
        boolean nestedConfiguration = Arrays.stream(type.getDeclaredClasses())
                .anyMatch(nested -> nested.isAnnotationPresent(TestConfiguration.class)
                        || nested.isAnnotationPresent(Configuration.class));
        return nestedConfiguration || fieldsUpTheHierarchy(type).stream()
                .flatMap(field -> Arrays.stream(field.getAnnotations()))
                .map(Annotation::annotationType)
                .anyMatch(annotation -> BEAN_OVERRIDES.contains(annotation.getName()));
    }

    private static List<Field> fieldsUpTheHierarchy(Class<?> type) {
        return type == null || type == Object.class ? List.of() : Stream.concat(
                Arrays.stream(type.getDeclaredFields()), fieldsUpTheHierarchy(type.getSuperclass()).stream()).toList();
    }

    private static boolean isIntegration(Class<?> type) {
        return MergedAnnotations.from(type, SearchStrategy.TYPE_HIERARCHY).stream(Tag.class)
                .anyMatch(tag -> IntegrationTest.TAG.equals(tag.getString("value")));
    }
}
