package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.common.CsvCells;
import br.com.cshub.taxify.domain.dominioexport.AccumulatorTable;
import br.com.cshub.taxify.domain.dominioexport.CfopResolution;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.Block;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.BlockMemory;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.Grouping;
import br.com.cshub.taxify.domain.dominioexport.EntryBlocks.ResolvedItem;
import br.com.cshub.taxify.domain.dominioexport.ExclusionReason;
import br.com.cshub.taxify.domain.dominioexport.ItemAmounts;
import br.com.cshub.taxify.service.dominioexport.NoteEvaluator.EvaluatedItem;
import br.com.cshub.taxify.service.dominioexport.NoteEvaluator.EvaluatedNote;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The text files of the ZIP besides the TXT (DOM-RN-20): the CFOP memory per item, the accounting-value memory per
 * {@code 1000}, the notes left out and the read-me. The CSVs are UTF-8 with BOM, separator {@code ;}, dates
 * {@code dd/MM/aaaa} and values with a comma. Pure.
 */
final class DominioFiles {

    private static final char SEP = ';';
    private static final String EOL = "\r\n";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final ZoneId RECIFE = ZoneId.of("America/Recife");

    // row, withBom and day are shared with DominioXmlFiles (same CSV conventions)
    /** A note that went to the file with how its blocks were built. */
    record ExportedNote(EvaluatedNote evaluated, Grouping grouping) {
    }

    private DominioFiles() {
    }

    static byte[] cfopMemory(List<ExportedNote> notes, AccumulatorTable accumulators) {
        StringBuilder csv = new StringBuilder();
        row(csv, "numero", "serie", "chave", "emissao", "item", "codigo_produto", "cfop_fornecedor", "idDest", "tipo_regra",
                "id_regra", "cfop_regra", "regra_alterada_em", "cfop_entrada", "acumulador", "escopo_acumulador", "vProd", "vDesc",
                "vFrete", "vSeg", "vOutro", "vIPI", "vST", "vFCPST", "valor_contabil_item");
        for (ExportedNote exported : notes) {
            var note = exported.evaluated().note();
            for (Block block : exported.grouping().blocks()) {
                var accumulator = accumulators.find(block.cfop());
                for (ResolvedItem item : block.items()) {
                    CfopResolution rule = item.resolution();
                    ItemAmounts amounts = item.xml().amounts();
                    row(csv, note.number(), note.series(), note.accessKey(), day(note.issueDate()),
                            String.valueOf(item.itemNumber()), productCode(exported, item.itemNumber()), rule.supplierCfop(),
                            rule.idDest(), String.valueOf(rule.ruleType()), rule.ruleId(), rule.ruleCfop(), moment(rule.ruleModifiedAt()),
                            rule.entryCfop(), accumulator.map(AccumulatorTable.Accumulator::code).orElse(""),
                            accumulator.map(found -> found.scope().name()).orElse(""), money(amounts.products()),
                            money(amounts.discount()), money(amounts.freight()), money(amounts.insurance()),
                            money(amounts.otherExpenses()), money(amounts.ipi()), money(amounts.icmsSt()), money(amounts.fcpSt()),
                            money(amounts.accountingValue()));
                }
            }
        }
        return withBom(csv);
    }

    static byte[] accountingValueMemory(List<ExportedNote> notes) {
        StringBuilder csv = new StringBuilder();
        row(csv, "numero", "serie", "chave", "cfop_entrada", "metodo", "itens", "valor_contabil", "soma_pela_formula", "vNF",
                "diferenca_da_nota", "aviso");
        for (ExportedNote exported : notes) {
            var note = exported.evaluated().note();
            for (BlockMemory memory : exported.grouping().memories()) {
                row(csv, note.number(), note.series(), note.accessKey(), memory.cfop(), memory.method(),
                        String.valueOf(memory.items()), money(memory.accountingValue()), money(memory.formulaValue()),
                        money(memory.noteTotal()), money(memory.difference()), memory.warning());
            }
        }
        return withBom(csv);
    }

    /** One line per note left out - the preview's reasons plus the XMLs found unreadable at export time. */
    static byte[] leftOut(List<EvaluatedNote> notes) {
        StringBuilder csv = new StringBuilder();
        row(csv, "numero", "serie", "emissao", "chave", "motivo", "produtos");
        for (EvaluatedNote evaluated : notes) {
            var note = evaluated.note();
            row(csv, note.number(), note.series(), day(note.issueDate()), note.accessKey(), evaluated.reason().name(),
                    evaluated.reason() == ExclusionReason.SEM_REGRA || evaluated.reason() == ExclusionReason.REGRA_INVALIDA
                            ? failedProducts(evaluated) : "");
        }
        return withBom(csv);
    }

    private static String failedProducts(EvaluatedNote evaluated) {
        return evaluated.items().stream().filter(item -> !item.resolution().resolved()).map(item -> item.item().productCode())
                .distinct().collect(Collectors.joining(" "));
    }

    private static String productCode(ExportedNote exported, int itemNumber) {
        return exported.evaluated().items().stream().map(EvaluatedItem::item)
                .filter(item -> item.itemNumber() != null && item.itemNumber() == itemNumber)
                .map(ItemRow::productCode).findFirst().orElse("");
    }

    static byte[] readMe(List<String> lines) {
        return String.join(EOL, lines).concat(EOL).getBytes(StandardCharsets.UTF_8);
    }

    static byte[] withBom(StringBuilder csv) {
        return ("﻿" + csv).getBytes(StandardCharsets.UTF_8);
    }

    static void row(StringBuilder csv, String... cells) {
        for (int index = 0; index < cells.length; index++) {
            if (index > 0) {
                csv.append(SEP);
            }
            csv.append(CsvCells.cell(cells[index], SEP));
        }
        csv.append(EOL);
    }

    static String day(LocalDateTime moment) {
        return moment == null ? "" : DAY.format(moment);
    }

    /** The rule's date is stored in UTC (auditing); shown in Recife. */
    private static String moment(LocalDateTime utc) {
        return utc == null ? "" : MOMENT.format(utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(RECIFE));
    }

    private static String money(BigDecimal value) {
        return value == null ? "" : value.setScale(2, RoundingMode.HALF_UP).toPlainString().replace('.', ',');
    }
}
