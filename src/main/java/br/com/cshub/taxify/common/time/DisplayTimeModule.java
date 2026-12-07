package br.com.cshub.taxify.common.time;

import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.StdSerializer;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Set;

/**
 * Jackson module that sends every moment to the front with an explicit offset in Recife ({@code -03:00}):
 * <ul>
 *   <li>{@code OffsetDateTime}: the same instant, with the offset of Recife;</li>
 *   <li>{@code LocalDateTime} marked {@link StoredIn} UTC or RECIFE: converted from the stored zone and sent as an
 *       offset date-time; marked SOURCE (or without mark, except the auditing columns): sent as it is.</li>
 * </ul>
 * Only the serialization changes; the way values are stored and read does not.
 */
public class DisplayTimeModule extends SimpleModule {

    /** The JPA auditing columns are always written by the JVM clock (UTC), even when a DTO forgets the mark. */
    private static final Set<String> AUDITING_PROPERTIES = Set.of("createdDate", "lastModifiedDate");

    public DisplayTimeModule() {
        super("DisplayTimeModule");
        addSerializer(OffsetDateTime.class, new OffsetSerializer());
        addSerializer(LocalDateTime.class, new LocalSerializer(StoredZone.SOURCE));
    }

    static final class OffsetSerializer extends StdSerializer<OffsetDateTime> {

        OffsetSerializer() {
            super(OffsetDateTime.class);
        }

        @Override
        public void serialize(OffsetDateTime value, JsonGenerator generator, SerializationContext context) {
            generator.writeString(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(DisplayTime.toRecifeOffset(value)));
        }
    }

    static final class LocalSerializer extends StdSerializer<LocalDateTime> {

        private final StoredZone zone;

        LocalSerializer(StoredZone zone) {
            super(LocalDateTime.class);
            this.zone = zone;
        }

        @Override
        public ValueSerializer<?> createContextual(SerializationContext context, BeanProperty property) {
            return new LocalSerializer(zoneOf(property));
        }

        private static StoredZone zoneOf(BeanProperty property) {
            if (property == null) {
                return StoredZone.SOURCE;
            }
            StoredIn stored = property.getAnnotation(StoredIn.class);
            if (stored != null) {
                return stored.value();
            }
            return AUDITING_PROPERTIES.contains(property.getName()) ? StoredZone.UTC : StoredZone.SOURCE;
        }

        @Override
        public void serialize(LocalDateTime value, JsonGenerator generator, SerializationContext context) {
            if (zone == StoredZone.SOURCE) {
                generator.writeString(DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(value));
                return;
            }
            generator.writeString(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(DisplayTime.toRecifeOffset(value, zone)));
        }
    }
}
