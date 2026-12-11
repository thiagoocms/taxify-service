package br.com.cshub.taxify.domain.dominioexport;

import br.com.cshub.taxify.common.time.StoredIn;
import br.com.cshub.taxify.common.time.StoredZone;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * The history of one finished export to the Domínio (DOM-RN-25): who, when, company, period, the <b>names</b> of the
 * filters on, the counts and the SHA-256 of the TXT. Never the file, a key or a supplier's CNPJ. Written once.
 */
@Entity
@Table(name = "dominio_exports")
public class DominioExport {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, updatable = false, nullable = false)
    private UUID id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "accounting_firm_id", length = 36, nullable = false, updatable = false)
    private UUID accountingFirmId;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "company_id", length = 36, nullable = false, updatable = false)
    private UUID companyId;

    @Column(name = "user_id", length = 36, updatable = false)
    private String userId;

    @Column(name = "user_name", length = 150, updatable = false)
    private String userName;

    @Column(name = "created_date", nullable = false, updatable = false)
    @StoredIn(StoredZone.UTC)
    private LocalDateTime createdDate;

    @Column(name = "period_start", nullable = false, updatable = false)
    private LocalDate periodStart;

    @Column(name = "period_end", nullable = false, updatable = false)
    private LocalDate periodEnd;

    @Column(name = "active_filters", length = 500, updatable = false)
    private String activeFilters;

    @Column(name = "exported_notes", nullable = false, updatable = false)
    private int exportedNotes;

    @Column(name = "exported_items", nullable = false, updatable = false)
    private int exportedItems;

    @Column(name = "excluded_notes", nullable = false, updatable = false)
    private int excludedNotes;

    @Column(name = "excluded_by_reason", length = 1000, updatable = false)
    private String excludedByReason;

    @Column(name = "include_divergent", nullable = false, updatable = false)
    private boolean includeDivergent;

    @Column(name = "file_sha256", columnDefinition = "char(64)", length = 64, nullable = false, updatable = false)
    private String fileSha256;

    /** {@code TXT} or {@code XML_ESPELHO} (spec 2026-12-10, XES-RN-24); the lines of before the XML format are TXT. */
    @Column(name = "format", length = 20, nullable = false, updatable = false)
    private String format = FORMAT_TXT;

    @Column(name = "mirrored_notes", updatable = false)
    private Integer mirroredNotes;

    @Column(name = "mirrored_items", updatable = false)
    private Integer mirroredItems;

    public static final String FORMAT_TXT = "TXT";
    public static final String FORMAT_XML_MIRROR = "XML_ESPELHO";

    protected DominioExport() {
    }

    /** The values of one export; the id comes from the database on save. */
    public record Summary(UUID firmId, UUID companyId, String userId, String userName, LocalDateTime createdDate,
                          LocalDate periodStart, LocalDate periodEnd, String activeFilters, int exportedNotes, int exportedItems,
                          int excludedNotes, String excludedByReason, boolean includeDivergent, String fileSha256,
                          String format, Integer mirroredNotes, Integer mirroredItems) {

        /** The TXT export: no mirror counts. */
        public Summary(UUID firmId, UUID companyId, String userId, String userName, LocalDateTime createdDate,
                       LocalDate periodStart, LocalDate periodEnd, String activeFilters, int exportedNotes, int exportedItems,
                       int excludedNotes, String excludedByReason, boolean includeDivergent, String fileSha256) {
            this(firmId, companyId, userId, userName, createdDate, periodStart, periodEnd, activeFilters, exportedNotes,
                    exportedItems, excludedNotes, excludedByReason, includeDivergent, fileSha256, FORMAT_TXT, null, null);
        }
    }

    public DominioExport(Summary summary) {
        this.accountingFirmId = summary.firmId();
        this.companyId = summary.companyId();
        this.userId = summary.userId();
        this.userName = truncate(summary.userName(), 150);
        this.createdDate = summary.createdDate();
        this.periodStart = summary.periodStart();
        this.periodEnd = summary.periodEnd();
        this.activeFilters = truncate(summary.activeFilters(), 500);
        this.exportedNotes = summary.exportedNotes();
        this.exportedItems = summary.exportedItems();
        this.excludedNotes = summary.excludedNotes();
        this.excludedByReason = truncate(summary.excludedByReason(), 1000);
        this.includeDivergent = summary.includeDivergent();
        this.fileSha256 = summary.fileSha256();
        this.format = summary.format();
        this.mirroredNotes = summary.mirroredNotes();
        this.mirroredItems = summary.mirroredItems();
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    public UUID getId() {
        return id;
    }

    public UUID getAccountingFirmId() {
        return accountingFirmId;
    }

    public UUID getCompanyId() {
        return companyId;
    }

    public String getUserName() {
        return userName;
    }

    public LocalDateTime getCreatedDate() {
        return createdDate;
    }

    public LocalDate getPeriodStart() {
        return periodStart;
    }

    public LocalDate getPeriodEnd() {
        return periodEnd;
    }

    public int getExportedNotes() {
        return exportedNotes;
    }

    public int getExportedItems() {
        return exportedItems;
    }

    public int getExcludedNotes() {
        return excludedNotes;
    }

    public String getFileSha256() {
        return fileSha256;
    }

    public String getFormat() {
        return format;
    }

    public Integer getMirroredNotes() {
        return mirroredNotes;
    }

    public Integer getMirroredItems() {
        return mirroredItems;
    }
}
