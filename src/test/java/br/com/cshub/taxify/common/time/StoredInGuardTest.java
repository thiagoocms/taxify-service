package br.com.cshub.taxify.common.time;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A new {@code LocalDateTime} of a DTO cannot reach the screen with an unknown zone: it has to say whether it is
 * stored in UTC, in Recife or is the time of the note ({@link StoredIn}).
 */
class StoredInGuardTest {

    private static final String DTO_PACKAGE = "br.com.cshub.taxify.dto";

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
