package br.com.cshub.taxify.common.time;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.ResolvableType;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A new {@code LocalDateTime} of a DTO cannot reach the screen with an unknown zone: it has to say whether it is
 * stored in UTC, in Recife or is the time of the note ({@link StoredIn}).
 */
class StoredInGuardTest {

    private static final String DTO_PACKAGE = "br.com.cshub.taxify.dto";
    private static final Set<String> AUDITING = Set.of("createdDate", "lastModifiedDate");

    @Test
    void everyLocalDateTimeOfTheDtosSaysTheZoneItIsStoredIn() throws Exception {
        List<String> unmarked = new ArrayList<>();
        for (Class<?> type : dtoClasses()) {
            for (Field field : type.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && field.getType() == LocalDateTime.class
                        && !field.isAnnotationPresent(StoredIn.class)) {
                    unmarked.add(type.getName() + "." + field.getName());
                }
            }
        }
        assertThat(unmarked).as("LocalDateTime without @StoredIn (UTC, RECIFE or SOURCE)").isEmpty();
    }

    /** Whatever the controllers answer (also outside the dto package: service records, nested types) is checked too. */
    @Test
    void everyLocalDateTimeReachableFromAControllerResponseSaysTheZone() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        Set<Class<?>> visited = new HashSet<>();
        List<String> unmarked = new ArrayList<>();
        for (BeanDefinition definition : scanner.findCandidateComponents("br.com.cshub.taxify")) {
            Class<?> controller = Class.forName(definition.getBeanClassName());
            for (Method method : controller.getDeclaredMethods()) {
                visit(ResolvableType.forMethodReturnType(method, controller), visited, unmarked);
            }
        }
        assertThat(visited).as("the walk reached the response types").hasSizeGreaterThan(50);
        assertThat(unmarked).as("LocalDateTime without @StoredIn in a controller response").isEmpty();
    }

    private static void visit(ResolvableType type, Set<Class<?>> visited, List<String> unmarked) {
        visit(type, visited, unmarked, 0);
    }

    private static void visit(ResolvableType type, Set<Class<?>> visited, List<String> unmarked, int depth) {
        if (depth > 12) {
            return;
        }
        for (ResolvableType generic : type.getGenerics()) {
            visit(generic, visited, unmarked, depth + 1);
        }
        Class<?> raw = type.resolve();
        if (raw == null) {
            return;
        }
        if (raw.isArray()) {
            visit(ResolvableType.forClass(raw.getComponentType()), visited, unmarked, depth + 1);
            return;
        }
        if (!raw.getName().startsWith("br.com.cshub.taxify.") || raw.isEnum() || !visited.add(raw)) {
            return;
        }
        for (Class<?> current = raw; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                if (field.getType() == LocalDateTime.class && !field.isAnnotationPresent(StoredIn.class)
                        && !AUDITING.contains(field.getName())) {
                    unmarked.add(current.getName() + "." + field.getName());
                }
                visit(ResolvableType.forField(field, raw), visited, unmarked, depth + 1);
            }
        }
    }

    private static List<Class<?>> dtoClasses() throws IOException, URISyntaxException, ClassNotFoundException {
        Path root = Path.of(StoredInGuardTest.class.getClassLoader().getResource(DTO_PACKAGE.replace('.', '/')).toURI());
        List<Class<?>> classes = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".class")).toList()) {
                String relative = root.relativize(file).toString().replace('\\', '/').replace('/', '.');
                classes.add(Class.forName(DTO_PACKAGE + "." + relative.substring(0, relative.length() - ".class".length()), false,
                        StoredInGuardTest.class.getClassLoader()));
            }
        }
        return classes;
    }
}
