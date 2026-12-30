package br.com.cshub.taxify.service.fronteira;

import br.com.cshub.taxify.domain.fronteira.FronteiraAdjustment;
import br.com.cshub.taxify.dto.fronteira.FronteiraAdjustmentDTOs;
import br.com.cshub.taxify.dto.fronteira.FronteiraAdjustmentDTOs.Adjustment;
import br.com.cshub.taxify.dto.fronteira.FronteiraAdjustmentDTOs.AdjustmentTotals;
import br.com.cshub.taxify.dto.fronteira.FronteiraRuleDTOs.ItemCalc;
import br.com.cshub.taxify.dto.fronteira.FronteiraRuleDTOs.NoteCalc;
import br.com.cshub.taxify.dto.fronteira.FronteiraRuleDTOs;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Fronteira PE, "Ajustar ICMS" (spec 2026-12-30, AJ-RN-10, 11, 14, 20, 22): lays the fiscal's manual adjustments over the
 * calculation of a note - pure, no I/O. The calculation it receives is Taxify's own (nothing adjusted); the one it
 * returns carries the adjusted values ({@code valor = minimo = maximo}, {@code conferido} true) next to Taxify's
 * ({@code valorCalculado}), and the original memory of the items is left untouched.
 */
final class FronteiraAdjustments {

    static final int SCALE = 2;

    private FronteiraAdjustments() {
    }

    /**
     * A note with adjustments applied: its calculation, Taxify's original ICMS of the whole note ({@code original}, an item
     * without a rule counts 0), and how many items have an adjustment of their own.
     */
    record Applied(NoteCalc calc, BigDecimal original, int adjustedItems) {

        boolean calculationChanged() {
            return calc.calculoMudou();
        }
    }

    /** The calculation of the note with its adjustments; empty when none of them applies (no items, or an item that is gone). */
    static Optional<Applied> apply(NoteCalc raw, List<FronteiraAdjustment> adjustments) {
        if (raw == null || raw.itens().isEmpty() || adjustments.isEmpty()) {
            return Optional.empty();
        }
        Optional<FronteiraAdjustment> note = adjustments.stream().filter(FronteiraAdjustment::isNoteLevel).findFirst();
        return note.isPresent() ? Optional.of(applyToNote(raw, note.get())) : applyToItems(raw, adjustments);
    }

    private static Applied applyToNote(NoteCalc raw, FronteiraAdjustment adjustment) {
        BigDecimal value = money(adjustment.getAdjustedValue());
        Adjustment dto = toDto(adjustment, raw.valorCalculado());
        NoteCalc calc = new NoteCalc(value, value, value, true, false, raw.itens(), raw.valorCalculado(), dto, true, 0,
                seal(value), dto.calculoMudou());
        return new Applied(calc, orZero(raw.valorCalculado()), 0);
    }

    private static Optional<Applied> applyToItems(NoteCalc raw, List<FronteiraAdjustment> adjustments) {
        Map<Integer, FronteiraAdjustment> byItem = new HashMap<>();
        adjustments.forEach(adjustment -> byItem.put(adjustment.getItemNumber(), adjustment));
        List<ItemCalc> items = new ArrayList<>();
        BigDecimal value = BigDecimal.ZERO;
        BigDecimal min = BigDecimal.ZERO;
        BigDecimal max = BigDecimal.ZERO;
        BigDecimal original = BigDecimal.ZERO;
        boolean reviewed = true;
        boolean withoutRule = false;
        boolean changed = false;
        int adjusted = 0;
        for (ItemCalc item : raw.itens()) {
            FronteiraAdjustment adjustment = byItem.get(item.numeroItem());
            original = original.add(orZero(item.valorCalculado()));
            ItemCalc used = item;
            if (adjustment != null) {
                Adjustment dto = toDto(adjustment, item.valorCalculado());
                used = adjustItem(item, money(adjustment.getAdjustedValue()), dto);
                changed |= dto.calculoMudou();
                adjusted++;
            }
            items.add(used);
            if (used.ajuste() == null && FronteiraRuleDTOs.NO_RULE.equals(used.tratamento())) {
                withoutRule = true;
                continue;
            }
            value = value.add(used.valor());
            min = min.add(used.minimo());
            max = max.add(used.maximo());
            reviewed &= used.conferido();
        }
        if (adjusted == 0) {
            return Optional.empty();
        }
        NoteCalc calc = new NoteCalc(value, min, max, reviewed, withoutRule, List.copyOf(items), raw.valorCalculado(), null, true,
                adjusted, noteSeal(adjusted), changed);
        return Optional.of(new Applied(calc, original, adjusted));
    }

    private static ItemCalc adjustItem(ItemCalc item, BigDecimal value, Adjustment adjustment) {
        return new ItemCalc(item.numeroItem(), item.codigo(), item.descricao(), item.ncm(), item.cfop(), item.tratamento(),
                item.tratamentoLabel(), item.partida(), value, value, value, true, item.regras(), item.memoria(),
                item.semRegraMotivo(), item.variaveis(), item.cfopEfetivo(), item.cfopEntrada(), item.cfopOrigem(),
                item.cfopOrigemLabel(), item.cfopRetificado(), item.valorCalculado(), adjustment, adjustment.selo());
    }

    /** The adjustment as the screen shows it; {@code current} is Taxify's calculation of the target now (null: no rule). */
    static Adjustment toDto(FronteiraAdjustment adjustment, BigDecimal current) {
        BigDecimal adjusted = money(adjustment.getAdjustedValue());
        boolean changed = calculationChanged(adjustment.getCalculatedValue(), current);
        return new Adjustment(adjustment.getId(), adjustment.getVersion(), adjustment.level(),
                adjustment.isNoteLevel() ? null : adjustment.getItemNumber(), adjustment.getMode(), adjusted,
                adjustment.getCalculatedValue(), current == null ? null : money(current), changed, seal(adjusted), adjustment.getReason(),
                adjustment.getCreatedByName(), adjustment.getCreatedDate(), adjustment.getModifiedByName(),
                adjustment.getLastModifiedDate() != null ? adjustment.getLastModifiedDate() : adjustment.getCreatedDate());
    }

    /** AJ-RN-14: Taxify's calculation of now differs (scale 2) from the one saved with the adjustment, or is gone. */
    static boolean calculationChanged(BigDecimal saved, BigDecimal current) {
        if (current == null || saved == null) {
            return true;
        }
        return money(current).compareTo(money(saved)) != 0;
    }

    static String seal(BigDecimal adjusted) {
        return adjusted.signum() == 0 ? FronteiraAdjustmentDTOs.SEAL_ZEROED : FronteiraAdjustmentDTOs.SEAL_ADJUSTED;
    }

    /** "Ajustado manualmente · 1 item", "... · 2 itens". */
    static String noteSeal(int items) {
        return FronteiraAdjustmentDTOs.SEAL_ADJUSTED + " · " + items + (items == 1 ? " item" : " itens");
    }

    static BigDecimal money(BigDecimal value) {
        return value.setScale(SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal orZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    // ---------------------------------------------------------------- totals (AJ-RN-22)

    /** Sums the adjusted notes of one group (the lines of the extract, or the entries without a charge). */
    static final class Totals {
        private int notes;
        private int items;
        private int changed;
        private BigDecimal original = BigDecimal.ZERO;
        private BigDecimal adjusted = BigDecimal.ZERO;

        void add(Applied applied) {
            notes++;
            items += applied.adjustedItems();
            changed += applied.calculationChanged() ? 1 : 0;
            original = original.add(applied.original());
            adjusted = adjusted.add(applied.calc().valor());
        }

        AdjustmentTotals build() {
            return new AdjustmentTotals(notes, items, money(original), money(adjusted), money(adjusted.subtract(original)), changed);
        }
    }
}
