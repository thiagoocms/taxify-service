package br.com.cshub.taxify.domain.fiscaldocument;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** FR-UF-01, 02 (spec 2026-12-30). */
class UfFilterTest {

    @Test
    void normalizesSortsAndDropsDuplicates() {
        assertThat(UfFilter.of(List.of("rn", "MG", " mg ", "RN")).values()).containsExactly("MG", "RN");
    }

    @Test
    void emptyOrNullIsNoFilterAndMatchesAnything() {
        assertThat(UfFilter.of(null).isEmpty()).isTrue();
        assertThat(UfFilter.of(List.of()).matches(null)).isTrue();
        assertThat(UfFilter.none().matches("BA")).isTrue();
    }

    @Test
    void aValueThatIsNotOneOfThe27IsInvalid() {
        assertThatThrownBy(() -> UfFilter.of(List.of("MG", "XX"))).isInstanceOfSatisfying(UfFilter.Invalid.class,
                e -> assertThat(e.invalidValues()).containsExactly("XX"));
        assertThatThrownBy(() -> UfFilter.of(List.of("EX"))).isInstanceOf(UfFilter.Invalid.class);
        assertThatThrownBy(() -> UfFilter.of(Arrays.asList("MG", null))).isInstanceOf(UfFilter.Invalid.class);
        assertThatThrownBy(() -> UfFilter.of(List.of(" "))).isInstanceOf(UfFilter.Invalid.class);
    }

    @Test
    void all27AreValidAndSortedAlphabetically() {
        assertThat(UfFilter.VALID).hasSize(27);
        List<String> values = UfFilter.of(UfFilter.VALID).values();
        assertThat(values).hasSize(27).isSorted();
    }

    /** FR-UF-02. */
    @Test
    void aNoteWithoutUfNeverMatchesAFilledFilter() {
        UfFilter filter = UfFilter.of(List.of("MG"));
        assertThat(filter.matches("mg")).isTrue();
        assertThat(filter.matches(" MG ")).isTrue();
        assertThat(filter.matches("BA")).isFalse();
        assertThat(filter.matches(null)).isFalse();
        assertThat(filter.matches("")).isFalse();
    }
}
