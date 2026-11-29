package br.com.cshub.taxify.common;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class InListChunksTest {

    @Test
    void upToTheSizeIsOneQueryWithEveryId() {
        List<List<Integer>> calls = new ArrayList<>();
        List<Integer> ids = IntStream.range(0, InListChunks.SIZE).boxed().toList();

        List<Integer> rows = InListChunks.query(ids, chunk -> {
            calls.add(chunk);
            return chunk;
        });

        assertThat(calls).containsExactly(ids);
        assertThat(rows).isEqualTo(ids);
    }

    @Test
    void moreIdsAreSlicesOfAtMostTheSizeAndTheRowsAreConcatenated() {
        List<Integer> sizes = new ArrayList<>();
        LinkedHashSet<Integer> ids = new LinkedHashSet<>(IntStream.range(0, 2 * InListChunks.SIZE + 6).boxed().toList());

        List<String> rows = InListChunks.query(ids, chunk -> {
            sizes.add(chunk.size());
            return chunk.stream().map(id -> "row" + id).toList();
        });

        assertThat(sizes).containsExactly(InListChunks.SIZE, InListChunks.SIZE, 6);
        assertThat(rows).hasSize(ids.size()).startsWith("row0").endsWith("row" + (ids.size() - 1));
    }

    @Test
    void theSliceStaysBelowTheDefaultDiveLimitOfMysql() {
        assertThat(InListChunks.SIZE).isLessThan(200);
    }
}
