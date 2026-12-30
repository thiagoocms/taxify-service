package br.com.cshub.taxify.dto.manualrectification;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import br.com.cshub.taxify.domain.manualrectification.RectifiableField;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * The contract of the manual rectification of a note (spec 2026-12-30-retificacao-unitaria-nota, section 6): the names of
 * the fields are the ones of the spec, which the front reads. Instants are stored in UTC and shown in Recife by the
 * serializer ({@link StoredIn}).
 */
public final class ManualRectificationDTOs {

    private ManualRectificationDTOs() {
    }

    /** Where the {@code efetivo} of a field comes from. */
    public enum Origin {
        EMITIDO, REGRA, MANUAL
    }

    /** What the analyst decides for a field in conflict (MR-RN-24). */
    public enum Decision {
        MANTER_MANUAL, USAR_REGRA
    }

    /** One field changed: {@code valor} null = undo the field (MR-RN-27). */
    public record Change(Integer numeroItem, RectifiableField campo, String valor) {
    }

    /** {@code PUT}: applies only what comes; {@code aplicarNaRegra} = the items whose fields changed now go to the product rule (MR-RN-28). */
    public record SaveInput(Long versao, String motivo, List<Change> alteracoes, List<Integer> aplicarNaRegra) {
    }

    /** {@code POST desfazer}: undoes every manual field of the note. */
    public record UndoInput(Long versao, String motivo) {
    }

    public record ConflictDecision(Integer numeroItem, RectifiableField campo, Decision decisao) {
    }

    /** {@code POST conflitos}. */
    public record ConflictsInput(Long versao, String motivo, List<ConflictDecision> decisoes) {
    }

    /** MR-RN-22: the rule of now says {@code valorRegra} and changed at {@code regraAtualizadaEm}, after the analyst saw it. */
    public record Conflict(String valorRegra, @StoredIn(StoredZone.UTC) LocalDateTime regraAtualizadaEm) {
    }

    public record FieldState(RectifiableField campo, String rotulo, String emitido, String regra, String manual, String efetivo,
                             Origin origem, boolean sobrepoeRegra, Conflict conflito, boolean editavel,
                             String motivoNaoEditavel, List<String> opcoes, String corrigidoPor,
                             @StoredIn(StoredZone.UTC) LocalDateTime corrigidoEm, String motivo) {
    }

    public record ItemState(int numeroItem, String codigo, String descricao, UUID regraId, String regraEscopo,
                            List<FieldState> campos) {
    }

    public record LastChange(String usuarioNome, @StoredIn(StoredZone.UTC) LocalDateTime em, String motivo) {
    }

    /** Why the note cannot be edited now; the front picks the text. */
    public enum NotEditable {
        CANCELADA, PROPRIA, NAO_NFE, SEM_XML, BLOQUEADO, SEM_PERMISSAO, DESLIGADA
    }

    public record State(UUID documentId, long versao, boolean podeEditar, NotEditable motivoNaoEditavel, boolean podeAplicarNaRegra,
                        int lookbackDays, boolean retificada, boolean retificadaManualmente, int conflitos,
                        LastChange ultimaAlteracao, List<ItemState> itens) {
    }

    /** One row of the trail (MR-RN-31). */
    public record Event(UUID id, String acao, int numeroItem, String codigo, String campo, String rotulo, String valorEmitido,
                        String valorAntes, String valorDepois, String valorRegra, String motivo, boolean regraAtualizada,
                        String usuarioNome, @StoredIn(StoredZone.UTC) LocalDateTime em) {
    }
}
