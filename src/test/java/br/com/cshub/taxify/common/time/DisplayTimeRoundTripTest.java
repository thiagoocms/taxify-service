package br.com.cshub.taxify.common.time;

import br.com.cshub.taxify.dto.billing.BillingSyncResultDTO;
import br.com.cshub.taxify.dto.subscription.SubscriptionDTO;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.RecordComponent;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** What goes out with an offset can be read back (job results saved as JSON) and sent back by the front (PUT bodies). */
class DisplayTimeRoundTripTest {

    private static final LocalDateTime MOMENT = LocalDateTime.of(2026, 12, 7, 13, 35, 10);
    private final ObjectMapper mapper = JsonMapper.builder().addModule(new DisplayTimeModule()).build();

    @Test
    void theJobResultOfTheBillingSyncIsReadBackAsStored() throws Exception {
        String saved = mapper.writeValueAsString(instance(BillingSyncResultDTO.class));
        BillingSyncResultDTO result = mapper.readValue(saved, BillingSyncResultDTO.class);

        assertThat(saved).contains("2026-12-07T10:35:10-03:00");
        assertThat(result.startedAt()).isEqualTo(MOMENT);
    }

    @Test
    void theSubscriptionSentBackByTheFrontKeepsTheStoredMoment() {
        SubscriptionDTO withOffset = mapper.readValue("{\"lastSyncedAt\":\"2026-12-07T10:35:10-03:00\"}", SubscriptionDTO.class);
        SubscriptionDTO withoutOffset = mapper.readValue("{\"lastSyncedAt\":\"2026-12-07T13:35:10\"}", SubscriptionDTO.class);

        assertThat(withOffset.lastSyncedAt()).isEqualTo(MOMENT);
        assertThat(withoutOffset.lastSyncedAt()).isEqualTo(MOMENT);
    }

    @Test
    void aRecifeFieldReadsBackInRecifeTimeAndASourceFieldKeepsItsClock() {
        Row row = mapper.readValue("{\"at\":\"2026-12-07T13:35:10Z\",\"note\":\"2026-12-07T13:35:10-03:00\"}", Row.class);

        assertThat(row.at()).isEqualTo(LocalDateTime.of(2026, 12, 7, 10, 35, 10));
        assertThat(row.note()).isEqualTo(MOMENT);
    }

    record Row(@StoredIn(StoredZone.RECIFE) LocalDateTime at, @StoredIn(StoredZone.SOURCE) LocalDateTime note) {
    }

    @Test
    void everyMarkedDtoRecordWritesAndReadsBackTheSameMoments() throws Exception {
        int checked = 0;
        for (Class<?> type : dtoClasses()) {
            List<RecordComponent> marked = markedComponents(type);
            if (marked.isEmpty()) {
                continue;
            }
            Object back = mapper.readValue(mapper.writeValueAsString(instance(type)), type);
            for (RecordComponent component : marked) {
                assertThat(component.getAccessor().invoke(back)).as(type.getName() + "." + component.getName())
                        .isEqualTo(MOMENT);
            }
            checked++;
        }
        assertThat(checked).as("marked records checked").isGreaterThan(30);
    }

    private static List<RecordComponent> markedComponents(Class<?> type) {
        List<RecordComponent> result = new ArrayList<>();
        if (type.isRecord()) {
            for (RecordComponent component : type.getRecordComponents()) {
                StoredIn stored = component.getAnnotation(StoredIn.class);
                if (component.getType() == LocalDateTime.class && stored != null && stored.value() != StoredZone.SOURCE) {
                    result.add(component);
                }
            }
        }
        return result;
    }

    /** The stored moment in every LocalDateTime, the zero value elsewhere. */
    private static Object instance(Class<?> type) throws Exception {
        RecordComponent[] components = type.getRecordComponents();
        Class<?>[] types = new Class<?>[components.length];
        Object[] args = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            types[i] = components[i].getType();
            args[i] = types[i] == LocalDateTime.class ? MOMENT
                    : types[i].isPrimitive() ? Array.get(Array.newInstance(types[i], 1), 0) : null;
        }
        Constructor<?> constructor = type.getDeclaredConstructor(types);
        constructor.setAccessible(true);
        return constructor.newInstance(args);
    }

    private static List<Class<?>> dtoClasses() throws IOException, URISyntaxException, ClassNotFoundException {
        String base = "br.com.cshub.taxify.dto";
        Path root = Path.of(DisplayTimeRoundTripTest.class.getClassLoader().getResource(base.replace('.', '/')).toURI());
        List<Class<?>> classes = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".class")).toList()) {
                String relative = root.relativize(file).toString().replace('\\', '/').replace('/', '.');
                classes.add(Class.forName(base + "." + relative.substring(0, relative.length() - 6), false,
                        DisplayTimeRoundTripTest.class.getClassLoader()));
            }
        }
        return classes;
    }
}
