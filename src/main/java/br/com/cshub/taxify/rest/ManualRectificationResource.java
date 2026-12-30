package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.ConflictsInput;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.Event;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.SaveInput;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.State;
import br.com.cshub.taxify.dto.manualrectification.ManualRectificationDTOs.UndoInput;
import br.com.cshub.taxify.enumerated.Permission;
import br.com.cshub.taxify.security.RequiresPermission;
import br.com.cshub.taxify.service.manualrectification.ManualRectificationService;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The manual rectification of a note (spec 2026-12-30-retificacao-unitaria-nota, section 6): the analyst corrects, item by item,
 * the fields of the product rule inside the note. Reading is {@code INVOICES_VIEW}; every write is {@code INVOICES_RECTIFY}
 * (and, with {@code aplicarNaRegra}, {@code FISCAL_RULES_MANAGE}, checked by the service). The writes carry no
 * {@code @ReadOnlyOperation}: a blocked firm gets 403 {@code error.firm.access.blocked}. The rules are in the service.
 */
@RequiresPermission(Permission.INVOICES_VIEW)
@RestController
@RequestMapping(AppConstants.API + AppConstants.V1 + "/integrations/xmls/{documentId}/retificacao-manual")
public class ManualRectificationResource {

    private final ManualRectificationService service;

    public ManualRectificationResource(ManualRectificationService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<State> estado(@PathVariable UUID documentId) {
        return ResponseEntity.ok(service.state(documentId));
    }

    @RequiresPermission(Permission.INVOICES_RECTIFY)
    @PutMapping
    public ResponseEntity<State> salvar(@PathVariable UUID documentId, @RequestBody SaveInput input) {
        return ResponseEntity.ok(service.save(documentId, input));
    }

    @RequiresPermission(Permission.INVOICES_RECTIFY)
    @PostMapping("/desfazer")
    public ResponseEntity<State> desfazer(@PathVariable UUID documentId, @RequestBody UndoInput input) {
        return ResponseEntity.ok(service.undo(documentId, input));
    }

    @RequiresPermission(Permission.INVOICES_RECTIFY)
    @PostMapping("/conflitos")
    public ResponseEntity<State> resolverConflitos(@PathVariable UUID documentId, @RequestBody ConflictsInput input) {
        return ResponseEntity.ok(service.resolveConflicts(documentId, input));
    }

    @GetMapping("/historico")
    public ResponseEntity<Page<Event>> historico(@PathVariable UUID documentId, @RequestParam(defaultValue = "0") int page,
                                                 @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(service.history(documentId, page, size));
    }
}
