package br.com.cshub.taxify.integration.fiscalxml;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PES-RN-06: the zip-bomb guard of the state portal import. A synthetic bomb (zeros that compress ~1000:1) hidden in one
 * oversize entry, or in an entry that is not XML, still counts every uncompressed byte in the request's total and stops
 * the package; the many-tiny-entries package stops at the entry limit.
 */
class FiscalXmlPackageBombTest {

    private static final int MB = 1024 * 1024;
    private final FiscalXmlPackageExtractor extractor = new FiscalXmlPackageExtractor();

    @Test
    void anOversizeXmlEntryIsCountedToTheEndAndStopsThePackage() throws IOException {
        byte[] bomb = zip(List.of(new Entry("a.xml", "<ok/>".getBytes(StandardCharsets.UTF_8)), new Entry("bomb.xml", zeros(64 * MB)),
                new Entry("c.xml", "<late/>".getBytes(StandardCharsets.UTF_8))));
        assertThat(bomb.length).as("a real bomb: tiny on the wire").isLessThan(MB);
        List<String> seen = new ArrayList<>();

        assertThatThrownBy(() -> extractor.forEachNamedXml(new ByteArrayInputStream(bomb),
                new FiscalXmlPackageExtractor.Limits(100, 20L * MB), (name, xml) -> seen.add(name)))
                .isInstanceOf(FiscalXmlPackageExtractor.LimitExceededException.class);
        assertThat(seen).containsExactly("a.xml");
    }

    @Test
    void aBombInAnEntryThatIsNotXmlIsCountedToo() {
        byte[] bomb = zip(List.of(new Entry("payload.bin", zeros(64 * MB))));

        assertThatThrownBy(() -> extractor.forEachNamedXml(new ByteArrayInputStream(bomb),
                new FiscalXmlPackageExtractor.Limits(100, 20L * MB), (name, xml) -> { }))
                .isInstanceOf(FiscalXmlPackageExtractor.LimitExceededException.class);
    }

    @Test
    void anOversizeEntryUnderTheTotalIsOnlyRefused() throws IOException {
        byte[] zip = zip(List.of(new Entry("big.xml", zeros(30 * MB)), new Entry("ok.xml", "<ok/>".getBytes(StandardCharsets.UTF_8))));
        List<String> refused = new ArrayList<>();
        List<String> read = new ArrayList<>();

        int count = extractor.forEachNamedXml(new ByteArrayInputStream(zip), new FiscalXmlPackageExtractor.Limits(100, 64L * MB),
                (name, xml) -> (xml == null ? refused : read).add(name));

        assertThat(count).isEqualTo(2);
        assertThat(refused).containsExactly("big.xml");
        assertThat(read).containsExactly("ok.xml");
    }

    @Test
    void tooManyEntriesOfAnyKindStop() {
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            entries.add(new Entry("f" + i + ".txt", new byte[]{1}));
        }

        assertThatThrownBy(() -> extractor.forEachNamedXml(new ByteArrayInputStream(zip(entries)),
                new FiscalXmlPackageExtractor.Limits(10, 64L * MB), (name, xml) -> { }))
                .isInstanceOf(FiscalXmlPackageExtractor.LimitExceededException.class);
    }

    private record Entry(String name, byte[] content) {
    }

    private static byte[] zeros(int size) {
        return new byte[size];
    }

    private static byte[] zip(List<Entry> entries) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            for (Entry entry : entries) {
                zip.putNextEntry(new ZipEntry(entry.name()));
                zip.write(entry.content());
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return buffer.toByteArray();
    }
}
