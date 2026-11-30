package br.com.cshub.taxify.common;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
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

    @Test
    void fetchInOrderReadsTheKeysInSlicesAndGivesTheRowsInTheOrderOfTheKeys() {
        List<Integer> sizes = new ArrayList<>();
        List<Integer> ids = new ArrayList<>(IntStream.range(0, InListChunks.KEY_SIZE + 7).boxed().toList());
        Collections.reverse(ids);
        ids.add(3); // repeated key: one row

        List<String> rows = InListChunks.fetchInOrder(ids, chunk -> {
            sizes.add(chunk.size());
            // the database answers in its own order and without the keys that have no row (the multiples of 100)
            return chunk.stream().sorted().filter(id -> id % 100 != 0).map(id -> "row" + id).toList();
        }, row -> Integer.parseInt(row.substring(3)));

        assertThat(sizes).containsExactly(InListChunks.KEY_SIZE, 7);
        assertThat(rows).hasSize(InListChunks.KEY_SIZE + 7 - 6).doesNotHaveDuplicates()
                .startsWith("row" + (InListChunks.KEY_SIZE + 6), "row" + (InListChunks.KEY_SIZE + 5))
                .endsWith("row2", "row1").doesNotContain("row0", "row100");
    }

    @Test
    void fetchInOrderWithoutKeysDoesNotQuery() {
        assertThat(InListChunks.fetchInOrder(List.<Integer>of(), chunk -> {
            throw new AssertionError("no query without keys");
        }, (Integer row) -> row)).isEmpty();
    }
}
