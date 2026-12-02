package br.com.cshub.taxify.service.xmlexport;

import br.com.cshub.taxify.common.MessageService;
import org.springframework.context.NoSuchMessageException;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * The filters of an export in text (the lines of {@code _filtros.txt}) and the names, never the values, of the active
 * ones (the log - EXZ-RN-20). Labels and enum values come from {@code messages_*} ({@code export.xml.filter.*},
 * {@code export.xml.value.*}).
 */
public final class FilterLines {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final MessageService messages;
    private final List<String> lines = new ArrayList<>();
    private final List<String> names = new ArrayList<>();

    public FilterLines(MessageService messages) {
        this.messages = messages;
    }

    /** A free text filter (number, participant, search...). Blank = not applied. */
    public FilterLines text(String name, String value) {
        if (value != null && !value.isBlank()) {
            add(name, value.strip());
        }
        return this;
    }

    /** An enum-like filter shown by its translated value; unknown values are shown as they are. */
    public FilterLines code(String name, String value) {
        if (value != null && !value.isBlank()) {
            add(name, valueLabel(value.strip()));
        }
        return this;
    }

    public FilterLines codes(String name, Collection<String> values) {
        if (values != null && !values.isEmpty()) {
            add(name, String.join(", ", values.stream().map(this::valueLabel).toList()));
        }
        return this;
    }

    /** A list of plain values (CFOPs), as they are. */
    public FilterLines values(String name, Collection<String> values) {
        if (values != null && !values.isEmpty()) {
            add(name, String.join(", ", values));
        }
        return this;
    }

    public FilterLines flag(String name, boolean on) {
        if (on) {
            add(name, messages.getMessage("export.xml.value.yes"));
        }
        return this;
    }

    public List<String> lines() {
        return List.copyOf(lines);
    }

    public List<String> names() {
        return List.copyOf(names);
    }

    public static String period(MessageService messages, LocalDate from, LocalDate to) {
        if (from == null && to == null) {
            return messages.getMessage("export.xml.period.all");
        }
        if (to == null) {
            return messages.getMessage("export.xml.period.since", DAY.format(from));
        }
        if (from == null) {
            return messages.getMessage("export.xml.period.until", DAY.format(to));
        }
        return DAY.format(from) + " - " + DAY.format(to);
    }

    private void add(String name, String shown) {
        names.add(name);
        lines.add(messages.getMessage("export.xml.filter." + name) + ": " + shown);
    }

    private String valueLabel(String value) {
        try {
            return messages.getMessage("export.xml.value." + value);
        } catch (NoSuchMessageException unknown) {
            return value;
        }
    }
}
