package br.com.cshub.taxify.repository;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** Incident of 04/12: the companies go in groups of at most 40 (40 x 4 types = 160 ranges, below the dive limit of 200). */
class FiscalDocumentReadsTest {

    @Test
    void threeHundredSevenCompaniesGoInEightGroupsOfAtMostForty() {
        List<Integer> companies = IntStream.range(0, 307).boxed().toList();
        List<List<Integer>> batches = FiscalDocumentReads.batches(companies);
        assertThat(batches).hasSize(8).allSatisfy(batch -> assertThat(batch).hasSizeLessThanOrEqualTo(40));
        assertThat(batches.stream().flatMap(List::stream).toList()).isEqualTo(companies);
        assertThat(FiscalDocumentReads.COMPANY_BATCH * 4).isLessThan(200);
        assertThat(FiscalDocumentReads.batches(List.of())).isEmpty();
    }
}
