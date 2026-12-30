package br.com.cshub.taxify.service.fronteira;

import br.com.cshub.taxify.common.CurrentUserService;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.domain.fronteira.FronteiraAdjustment;
import br.com.cshub.taxify.domain.fronteira.FronteiraAdjustmentEvent;
import br.com.cshub.taxify.domain.user.User;
import br.com.cshub.taxify.dto.fronteira.FronteiraAdjustmentDTOs.Adjustment;
import br.com.cshub.taxify.dto.fronteira.FronteiraAdjustmentDTOs.AdjustmentEvent;
import br.com.cshub.taxify.dto.fronteira.FronteiraAdjustmentDTOs.AdjustmentInput;
import br.com.cshub.taxify.dto.fronteira.FronteiraRuleDTOs;
import br.com.cshub.taxify.enumerated.FronteiraAdjustmentAction;
import br.com.cshub.taxify.enumerated.FronteiraAdjustmentLevel;
import br.com.cshub.taxify.exception.BadRequestException;
import br.com.cshub.taxify.exception.ConflictException;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import br.com.cshub.taxify.repository.FronteiraAdjustmentEventRepository;
import br.com.cshub.taxify.repository.FronteiraAdjustmentRepository;
import br.com.cshub.taxify.repository.GoodsInvoiceRepository;
import br.com.cshub.taxify.validation.FronteiraAdjustmentValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Fronteira PE, "Ajustar ICMS" (spec 2026-12-30, AJ-RN-01 to 09, 15 to 17): the fiscal sets the ICMS of a note or of one item by
 * hand, with the reason - it never creates a rule and never touches another note. Every write takes the lock of the note
 * ({@code SELECT ... FOR UPDATE}) first, so two users, on one instance or two, go one after the other and the second one
 * sees the first one's version (409 with {@code versaoAtual}); the unique key of the target is the second barrier.
 * The trail is written in the same transaction. Logs carry ids only - never value, reason or number of the note.
 */
@Service
public class FronteiraAdjustmentService {

    private static final Logger log = LoggerFactory.getLogger(FronteiraAdjustmentService.class);

    static final String NOTE_NOT_FOUND = "error.fronteira.adjustment.note.not.found";
    static final String ITEM_NOT_FOUND = "error.fronteira.adjustment.item.not.found";
    static final String NOT_FOUND = "error.fronteira.adjustment.not.found";
    static final String NOT_ALLOWED = "error.fronteira.adjustment.not.allowed";
    static final String SAME_VALUE = "error.fronteira.adjustment.same.value";
    static final String LEVEL_CONFLICT = "error.fronteira.adjustment.level.conflict";
    static final String VERSION_CONFLICT = "error.fronteira.adjustment.version.conflict";
    static final String BAD_REQUEST = "error.generic.bad.request";
    private static final int HISTORY_LIMIT = 200;
    private static final int NAME_LIMIT = 150;

    private final FronteiraService fronteira;
    private final FronteiraAdjustmentValidation validation;
    private final FronteiraAdjustmentRepository adjustments;
    private final FronteiraAdjustmentEventRepository events;
    private final GoodsInvoiceRepository documents;
    private final CurrentUserService currentUser;
    private final MessageService messages;
    private final Clock clock;
    private final TransactionTemplate freshTransaction;

    public FronteiraAdjustmentService(FronteiraService fronteira, FronteiraAdjustmentValidation validation,
                                      FronteiraAdjustmentRepository adjustments, FronteiraAdjustmentEventRepository events,
                                      GoodsInvoiceRepository documents, CurrentUserService currentUser, MessageService messages,
                                      Clock clock, PlatformTransactionManager transactionManager) {
        this.fronteira = fronteira;
        this.validation = validation;
        this.adjustments = adjustments;
        this.events = events;
        this.documents = documents;
        this.currentUser = currentUser;
        this.messages = messages;
        this.clock = clock;
        this.freshTransaction = new TransactionTemplate(transactionManager);
        this.freshTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.freshTransaction.setReadOnly(true);
    }

    // ---------------------------------------------------------------- create / change

    /** Creates the adjustment ({@code versao} null) or changes the active one of the same target. */
    @Transactional
    public Adjustment save(AdjustmentInput input) {
        Company company = fronteira.company(required(input.companyId()));
        YearMonth month = validation.period(input.periodo());
        UUID documentId = validation.id(input.documentId());
        int itemNumber = itemNumber(input.numeroItem());
        BigDecimal value = validation.value(input.modo(), input.valor());
        String reason = validation.reason(input.motivo());

        GoodsInvoice document = documents.findForUpdate(documentId, company.getId()).orElseThrow(() -> notFound(NOTE_NOT_FOUND));
        FronteiraService.ReportedNote reported = fronteira.reportedNote(company, month, document)
                .orElseThrow(() -> notFound(NOTE_NOT_FOUND));
        List<FronteiraAdjustment> existing = adjustments.findOfDocumentForUpdate(company.getId(), month.toString(), documentId);
        FronteiraAdjustment current = existing.stream().filter(found -> found.getItemNumber() == itemNumber).findFirst().orElse(null);
        // an adjustment that already exists may be changed or confirmed after its target lost the rule (calculated null)
        BigDecimal calculated = calculatedOf(reported, itemNumber, current != null);
        checkLevel(existing, itemNumber, company.getId(), documentId);
        checkVersion(current, input.versao(), company.getId(), documentId);

        User user = currentUser.getCurrentUser().orElse(null);
        String userName = userName(user);
        FronteiraAdjustment adjustment = current != null ? current : new FronteiraAdjustment();
        BigDecimal previous = current == null ? null : current.getAdjustedValue();
        if (current == null) {
            if (calculated.compareTo(value) == 0) {
                throw new BadRequestException(SAME_VALUE, messages.getMessage(SAME_VALUE));
            }
            adjustment.setCompany(company);
            adjustment.setPeriod(month.toString());
            adjustment.setDocumentId(documentId);
            adjustment.setItemNumber(itemNumber);
            adjustment.setCreatedByName(userName);
        } else {
            adjustment.nextVersion();
        }
        adjustment.setMode(input.modo());
        adjustment.setAdjustedValue(value);
        adjustment.setCalculatedValue(calculated);
        adjustment.setReason(reason);
        adjustment.setModifiedByName(userName);
        FronteiraAdjustment saved = flush(adjustment, company.getId(), month, documentId, itemNumber);

        FronteiraAdjustmentAction action = current == null ? FronteiraAdjustmentAction.CRIADO : FronteiraAdjustmentAction.ALTERADO;
        events.save(event(action, saved, value, previous, user, userName));
        log.info("fronteira.adjustment action={} company={} period={} document={} item={} adjustment={} version={}", action,
                company.getId(), month, documentId, item(itemNumber), saved.getId(), saved.getVersion());
        return FronteiraAdjustments.toDto(saved, calculated);
    }

    // ---------------------------------------------------------------- undo

    /** Removes the active adjustment ({@code versao} must be the stored one): the target goes back to Taxify's calculation. */
    @Transactional
    public void undo(String companyId, String adjustmentId, Long versao) {
        Company company = fronteira.company(required(companyId));
        UUID id = validation.id(adjustmentId);
        if (versao == null) {
            throw new BadRequestException(BAD_REQUEST, messages.getMessage(BAD_REQUEST));
        }
        UUID documentId = adjustments.findDocumentIdOfCompany(id, company.getId()).orElseThrow(() -> notFound(NOT_FOUND));
        documents.findForUpdate(documentId, company.getId());
        FronteiraAdjustment adjustment = adjustments.findOfCompanyForUpdate(id, company.getId())
                .orElseThrow(() -> versionConflict(null, company.getId(), documentId));
        if (adjustment.getVersion() != versao) {
            throw versionConflict(adjustment.getVersion(), company.getId(), documentId);
        }
        User user = currentUser.getCurrentUser().orElse(null);
        events.save(event(FronteiraAdjustmentAction.DESFEITO, adjustment, null, adjustment.getAdjustedValue(), user, userName(user)));
        adjustments.delete(adjustment);
        adjustments.flush();
        log.info("fronteira.adjustment action={} company={} period={} document={} item={} adjustment={} version={}",
                FronteiraAdjustmentAction.DESFEITO, company.getId(), adjustment.getPeriod(), documentId,
                item(adjustment.getItemNumber()), adjustment.getId(), adjustment.getVersion());
    }

    // ---------------------------------------------------------------- history

    /** AJ-RN-17: the trail of a note in a period, newest first (up to 200 rows). */
    @Transactional(readOnly = true)
    public List<AdjustmentEvent> history(String companyId, String period, String documentId) {
        Company company = fronteira.company(required(companyId));
        YearMonth month = validation.period(period);
        UUID id = validation.id(documentId);
        return events.findOfDocument(company.getId(), month.toString(), id, PageRequest.of(0, HISTORY_LIMIT)).stream()
                .map(FronteiraAdjustmentService::toDto).toList();
    }

    private static AdjustmentEvent toDto(FronteiraAdjustmentEvent event) {
        boolean note = event.getItemNumber() == FronteiraAdjustment.NOTE_LEVEL;
        return new AdjustmentEvent(event.getId(), event.getAdjustmentId(), event.getAction(),
                note ? FronteiraAdjustmentLevel.NOTA : FronteiraAdjustmentLevel.ITEM, note ? null : event.getItemNumber(),
                event.getMode(), event.getCalculatedValue(), event.getAdjustedValue(), event.getPreviousAdjustedValue(),
                event.getReason(), event.getUserName(), event.getCreatedAt());
    }

    // ---------------------------------------------------------------- rules of the target

    /** AJ-RN-04: Taxify's calculation of the target now; a canceled note, one without calculation or without a rule can't be adjusted. */
    private BigDecimal calculatedOf(FronteiraService.ReportedNote reported, int itemNumber, boolean keepsAdjustment) {
        FronteiraRuleDTOs.NoteCalc calc = reported.calc();
        if (calc == null) {
            throw notAllowed("NOTA_CANCELADA");
        }
        if (calc.itens().isEmpty()) {
            throw notAllowed("SEM_CALCULO");
        }
        if (itemNumber == FronteiraAdjustment.NOTE_LEVEL) {
            if (calc.semRegra()) {
                if (keepsAdjustment) {
                    return null;
                }
                throw notAllowed("SEM_REGRA");
            }
            return FronteiraAdjustments.money(calc.valor());
        }
        FronteiraRuleDTOs.ItemCalc item = calc.itens().stream().filter(found -> found.numeroItem() == itemNumber).findFirst()
                .orElseThrow(() -> notFound(ITEM_NOT_FOUND));
        if (FronteiraRuleDTOs.NO_RULE.equals(item.tratamento())) {
            if (keepsAdjustment) {
                return null;
            }
            throw notAllowed("SEM_REGRA");
        }
        return FronteiraAdjustments.money(item.valor());
    }

    /** AJ-RN-06: a note has an adjustment of the whole note or adjustments of items, never both. */
    private void checkLevel(List<FronteiraAdjustment> existing, int itemNumber, UUID companyId, UUID documentId) {
        boolean asksNote = itemNumber == FronteiraAdjustment.NOTE_LEVEL;
        boolean otherLevel = existing.stream().anyMatch(found -> found.isNoteLevel() != asksNote);
        if (otherLevel) {
            log.info("fronteira.adjustment.conflict code=level company={} document={}", companyId, documentId);
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("nivelExistente", asksNote ? FronteiraAdjustmentLevel.ITEM : FronteiraAdjustmentLevel.NOTA);
            throw new ConflictException(LEVEL_CONFLICT, messages.getMessage(LEVEL_CONFLICT), extras);
        }
    }

    /** AJ-RN-09: creating needs no active adjustment of the target; changing needs the stored version. */
    private void checkVersion(FronteiraAdjustment current, Long sent, UUID companyId, UUID documentId) {
        if (current == null && sent == null) {
            return;
        }
        if (current == null || sent == null || current.getVersion() != sent) {
            throw versionConflict(current == null ? null : current.getVersion(), companyId, documentId);
        }
    }

    private FronteiraAdjustment flush(FronteiraAdjustment adjustment, UUID companyId, YearMonth month, UUID documentId, int itemNumber) {
        try {
            return adjustments.saveAndFlush(adjustment);
        } catch (DataIntegrityViolationException e) {
            // the unique key of the target: someone else created it between our read and our write
            Long current = freshTransaction.execute(status -> adjustments.findOfPeriod(companyId, month.toString()).stream()
                    .filter(found -> documentId.equals(found.getDocumentId()) && found.getItemNumber() == itemNumber)
                    .map(FronteiraAdjustment::getVersion).findFirst().orElse(null));
            throw versionConflict(current, companyId, documentId);
        }
    }

    // ---------------------------------------------------------------- helpers

    private FronteiraAdjustmentEvent event(FronteiraAdjustmentAction action, FronteiraAdjustment adjustment, BigDecimal adjusted,
                                           BigDecimal previous, User user, String userName) {
        FronteiraAdjustmentEvent event = new FronteiraAdjustmentEvent();
        event.setAdjustmentId(adjustment.getId());
        event.setCompanyId(adjustment.getCompany().getId());
        event.setPeriod(adjustment.getPeriod());
        event.setDocumentId(adjustment.getDocumentId());
        event.setItemNumber(adjustment.getItemNumber());
        event.setAction(action);
        event.setMode(adjustment.getMode());
        event.setCalculatedValue(adjustment.getCalculatedValue());
        event.setAdjustedValue(adjusted);
        event.setPreviousAdjustedValue(previous);
        event.setReason(adjustment.getReason());
        event.setUserId(user == null ? null : user.getId());
        event.setUserName(userName);
        event.setCreatedAt(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        return event;
    }

    private static String userName(User user) {
        String name = user == null || user.getName() == null || user.getName().isBlank() ? "sistema" : user.getName().strip();
        return name.length() > NAME_LIMIT ? name.substring(0, NAME_LIMIT) : name;
    }

    private int itemNumber(Integer informed) {
        if (informed == null) {
            return FronteiraAdjustment.NOTE_LEVEL;
        }
        if (informed < 1) {
            throw notFound(ITEM_NOT_FOUND);
        }
        return informed;
    }

    private String required(String value) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException(BAD_REQUEST, messages.getMessage(BAD_REQUEST));
        }
        return value;
    }

    private static String item(int itemNumber) {
        return itemNumber == FronteiraAdjustment.NOTE_LEVEL ? "nota" : String.valueOf(itemNumber);
    }

    private ResourceNotFoundException notFound(String code) {
        return new ResourceNotFoundException(code, messages.getMessage(code));
    }

    private ConflictException notAllowed(String reason) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("motivo", reason);
        return new ConflictException(NOT_ALLOWED, messages.getMessage(NOT_ALLOWED), extras);
    }

    private ConflictException versionConflict(Long currentVersion, UUID companyId, UUID documentId) {
        log.info("fronteira.adjustment.conflict code=version company={} document={}", companyId, documentId);
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("versaoAtual", currentVersion);
        return new ConflictException(VERSION_CONFLICT, messages.getMessage(VERSION_CONFLICT), extras);
    }
}
