package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.obligation.MonthClosingDTOs;
import br.com.cshub.taxify.enumerated.ObligationStatus;
import br.com.cshub.taxify.enumerated.Permission;
import br.com.cshub.taxify.enumerated.TaxRegime;
import br.com.cshub.taxify.security.RequiresPermission;
import br.com.cshub.taxify.service.obligation.MonthClosingBoardService;
import br.com.cshub.taxify.service.obligation.MonthClosingSheetService;
import br.com.cshub.taxify.service.obligation.ObligationMarkService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The month closing (spec 2026-11-30-fechamento-mes-etapas-4-a-6, section 4.4): the board of the portfolio, the sheet of a
 * company and the marking of an obligation. Reading needs {@code TAX_ASSESSMENT_VIEW}, marking {@code TAX_ASSESSMENT_CLOSE}; a
 * blocked firm reads but cannot mark (the interceptor answers 403). Off by {@code TAXIFY_MONTH_CLOSING_ENABLED}: 404.
 */
@RequiresPermission(Permission.TAX_ASSESSMENT_VIEW)
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/fiscal/month-closing")
public class MonthClosingResource {

    private final MonthClosingBoardService boardService;
    private final MonthClosingSheetService sheetService;
    private final ObligationMarkService markService;

    public MonthClosingResource(MonthClosingBoardService boardService, MonthClosingSheetService sheetService,
                                ObligationMarkService markService) {
        this.boardService = boardService;
        this.sheetService = sheetService;
        this.markService = markService;
    }

    /** The portfolio for the competence ({@code AAAA-MM}, default the previous month), paged by company. */
    @GetMapping
    public ResponseEntity<MonthClosingDTOs.Board> board(@RequestParam(required = false) String competence,
                                                        @RequestParam(required = false) List<ObligationStatus> status,
                                                        @RequestParam(required = false) List<String> obligationCode,
                                                        @RequestParam(required = false) List<TaxRegime> regime,
                                                        @RequestParam(required = false) String search,
                                                        @RequestParam(required = false) Integer page,
                                                        @RequestParam(required = false) Integer size) {
        MonthClosingBoardService.Filter filter = new MonthClosingBoardService.Filter(set(status, ObligationStatus.class),
                obligationCode == null ? Set.of() : new LinkedHashSet<>(obligationCode), set(regime, TaxRegime.class), search);
        return ResponseEntity.ok(boardService.board(competence, filter, page, size));
    }

    @GetMapping("/{companyId}")
    public ResponseEntity<MonthClosingDTOs.Sheet> sheet(@PathVariable UUID companyId, @RequestParam(required = false) String competence) {
        return ResponseEntity.ok(sheetService.sheet(companyId, competence));
    }

    @RequiresPermission(Permission.TAX_ASSESSMENT_CLOSE)
    @PutMapping("/{companyId}/obligations/{obligationCode}")
    public ResponseEntity<MonthClosingDTOs.SheetObligation> mark(@PathVariable UUID companyId, @PathVariable String obligationCode,
                                                                 @RequestParam(required = false) String competence,
                                                                 @RequestBody MonthClosingDTOs.MarkRequest body) {
        return ResponseEntity.ok(markService.mark(companyId, obligationCode, competence, body));
    }

    private static <E extends Enum<E>> Set<E> set(List<E> values, Class<E> type) {
        return values == null || values.isEmpty() ? EnumSet.noneOf(type) : EnumSet.copyOf(values);
    }
}
