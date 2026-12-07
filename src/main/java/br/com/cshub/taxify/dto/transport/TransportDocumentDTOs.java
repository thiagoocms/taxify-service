package br.com.cshub.taxify.dto.transport;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * The CT-e screens (NSU-RN-32, section 6.1). Values in {@code BigDecimal} as stored (2 decimals; the rate 4). A CPF is
 * masked ({@code ***.456.789-**}). Nothing of a CT-e enters a note total, the assessment or a report (CX-RN-40).
 * {@code sources} (CTD-RN-15): the CT-e's origins, the first seen first.
 */
public final class TransportDocumentDTOs {

    private TransportDocumentDTOs() {
    }

    /** {@code roles}: every role of the company in the CT-e; {@code parsed}: false for a CT-e copied without the parser. */
    public record Summary(UUID id, String accessKey, String number, String series, @StoredIn(StoredZone.SOURCE) LocalDateTime issueDate, String status,
                          List<String> roles, String primaryRole, String issuerName, String takerRole, String takerName,
                          String originUf, String destinationUf, BigDecimal serviceTotal, BigDecimal icmsAmount,
                          long nfeRefCount, long linkedNfeCount, boolean parsed, String takerRoleLabel, List<Source> sources) {
    }

    /**
     * CTD-RN-15: one origin of the CT-e - {@code source} ({@code SIEG}, {@code SEFAZ_DFE}, {@code UPLOAD}), {@code mode}
     * ({@code PERIOD}, {@code NSU}, {@code CURSOR}, {@code NONE}) and when it was first seen (Recife, {@code -03:00}).
     */
    public record Source(String source, String mode, OffsetDateTime firstSeenAt) {
    }

    public record Participant(String document, String documentType, String name, String uf) {
    }

    public record Route(String originCityCode, String originUf, String destinationCityCode, String destinationUf) {
    }

    public record Icms(String group, String cst, BigDecimal base, BigDecimal rate, BigDecimal amount) {
    }

    public record NfeRef(String referencedAccessKey, UUID referencedDocumentId, String nfeNumber, String nfeIssuerName,
                         String fiscalDocumentType) {
    }

    public record Event(String type, @StoredIn(StoredZone.SOURCE) LocalDateTime date) {
    }

    public record Detail(UUID id, String accessKey, String number, String series, @StoredIn(StoredZone.SOURCE) LocalDateTime issueDate, String status,
                         List<String> roles, String primaryRole, String issuerName, String takerRole, String takerName,
                         String originUf, String destinationUf, BigDecimal serviceTotal, BigDecimal icmsAmount,
                         long nfeRefCount, long linkedNfeCount, boolean parsed,
                         String cteType, String serviceType, String modal, String cfop, String operationNature,
                         Participant issuer, Participant sender, Participant shipper, Participant receiver,
                         Participant recipient, Participant taker, Route route, BigDecimal amountReceivable,
                         BigDecimal cargoValue, Icms icms, @StoredIn(StoredZone.SOURCE) LocalDateTime canceledAt, List<NfeRef> nfeRefs, List<Event> events,
                         boolean xmlAvailable, String cteTypeLabel, String serviceTypeLabel, String modalLabel,
                         String takerRoleLabel, List<Source> sources) {
    }
}
