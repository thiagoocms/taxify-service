package br.com.cshub.taxify.service.capture;

import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.CaptureCounts;
import br.com.cshub.taxify.domain.fiscaldocument.CapturePeriodCount;
import br.com.cshub.taxify.domain.fiscaldocument.ProviderKey;
import br.com.cshub.taxify.enumerated.CaptureSide;
import br.com.cshub.taxify.enumerated.FiscalDocumentType;
import br.com.cshub.taxify.repository.CapturePeriodCountRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Loads and saves the capture counts of a company (FD-RN-32): {@link CaptureCounts} over the rows of
 * {@code capture_period_counts} of the SIEG NF-e channel. A fixed number of queries per call: one to load, one save
 * per changed row.
 */
@Service
public class CaptureCountsService {

    static final String WRITER = "system";

    private final CapturePeriodCountRepository repository;
    private final Clock clock;

    public CaptureCountsService(CapturePeriodCountRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /** The SIEG NF-e counts of the company, every month. */
    @Transactional(readOnly = true)
    public CaptureCounts siegNfe(Company company) {
        return CaptureCounts.siegNfe(company, repository.findOfCompany(company.getId(), ProviderKey.SIEG, FiscalDocumentType.NFE));
    }

    /** The SIEG counts of another type of the company (CT-e, NFC-e of the period mode), every month. */
    @Transactional(readOnly = true)
    public CaptureCounts sieg(Company company, FiscalDocumentType documentType) {
        return CaptureCounts.of(company, ProviderKey.SIEG, documentType,
                repository.findOfCompany(company.getId(), ProviderKey.SIEG, documentType));
    }

    /**
     * Writes the rows the counts created or changed: a row already stored is updated as an entity; a row created now
     * goes as an atomic upsert ({@link CapturePeriodCountRepository#upsert}) - two writers creating the same month
     * (the scheduler and a manual sync, or two instances) never fail on the unique key (I-3).
     */
    @Transactional
    public void save(CaptureCounts counts) {
        List<CapturePeriodCount> stored = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now(clock);
        for (CapturePeriodCount row : counts.changedRows()) {
            if (row.getId() == null) {
                insert(row, now);
            } else {
                stored.add(row);
            }
        }
        if (!stored.isEmpty()) {
            repository.saveAll(stored);
        }
    }

    /** One row created by the counts, upserted (overridden by the in-memory counts of the unit tests). */
    protected void insert(CapturePeriodCount row, LocalDateTime now) {
        repository.upsert(UUID.randomUUID().toString(), row.getCompany().getId().toString(), row.getChannel().value(),
                row.getDocumentType().name(), row.getSide().name(), row.getPeriodMonth().toString(), row.getWindowStart(),
                row.getWindowEnd(), row.getProviderTotal(), row.getProviderCountedAt(), row.getImportedTotal(),
                row.getStoredAnySourceTotal(), row.getKnownGap(), row.getImportedCountedAt(), row.getClosedAt(), WRITER, now);
    }

    /**
     * N2-RN-06: the NFC-e and CT-e counts that came in the same {@code contar-xmls} answer as the NF-e one (no extra call),
     * kept as rows {@code NFCE}/{@code CTE} of the month - only the provider's total and when. A type the provider did not
     * send ({@code null}) is not written. The panel and "Sincronizar agora" keep reading only NF-e/NFS-e.
     */
    @Transactional
    public void recordOtherTypeCounts(Company company, CaptureSide side, YearMonth month, Integer nfce, Integer cte) {
        recordOtherTypeCounts(company, side, month, nfce, cte, null);
    }

    /**
     * The same with the NFS-e total (CMP-RN-15): kept as the {@code NFSE} row of the side - {@code CnpjEmit} is ISSUED,
     * {@code CnpjDest} RECEIVED, like the NF-e's - from the same answer, so no extra call. Atomic upsert on the unique
     * key (two instances writing the same month never fail); an absent field ({@code null}) writes nothing.
     */
    @Transactional
    public void recordOtherTypeCounts(Company company, CaptureSide side, YearMonth month, Integer nfce, Integer cte,
                                      Integer nfse) {
        if (repository == null || company == null || side == null || month == null) {
            return; // the in-memory counts of the unit tests
        }
        LocalDateTime now = LocalDateTime.now(clock);
        record(company, side, month, FiscalDocumentType.NFCE, nfce, now);
        record(company, side, month, FiscalDocumentType.CTE, cte, now);
        record(company, side, month, FiscalDocumentType.NFSE, nfse, now);
    }

    private void record(Company company, CaptureSide side, YearMonth month, FiscalDocumentType type, Integer total,
                        LocalDateTime now) {
        if (total != null) {
            repository.recordProviderCount(UUID.randomUUID().toString(), company.getId().toString(), ProviderKey.SIEG.value(),
                    type.name(), side.name(), month.toString(), total, now);
        }
    }

    /** The SIEG NF-e counts of several companies at once (one query). Companies without any row get empty counts. */
    @Transactional(readOnly = true)
    public Map<UUID, CaptureCounts> siegNfe(Collection<Company> companies) {
        Map<UUID, Company> byId = new HashMap<>();
        companies.forEach(company -> byId.put(company.getId(), company));
        Map<UUID, List<CapturePeriodCount>> rows = new HashMap<>();
        if (!byId.isEmpty()) {
            repository.findOfCompanies(byId.keySet(), ProviderKey.SIEG, FiscalDocumentType.NFE)
                    .forEach(row -> rows.computeIfAbsent(row.getCompany().getId(), id -> new ArrayList<>()).add(row));
        }
        Map<UUID, CaptureCounts> result = new HashMap<>();
        byId.forEach((id, company) -> result.put(id, CaptureCounts.siegNfe(company, rows.getOrDefault(id, List.of()))));
        return result;
    }

    /**
     * When each side of each company was last checked on the SIEG, any month (one query) - the queue order of the
     * scheduler. Companies never checked are absent.
     */
    @Transactional(readOnly = true)
    public Map<UUID, Map<CaptureSide, LocalDateTime>> siegLastChecks() {
        Map<UUID, Map<CaptureSide, LocalDateTime>> result = new HashMap<>();
        for (Object[] row : repository.lastCheckedBySide(ProviderKey.SIEG, FiscalDocumentType.NFE)) {
            result.computeIfAbsent((UUID) row[0], id -> new EnumMap<>(CaptureSide.class))
                    .put((CaptureSide) row[1], (LocalDateTime) row[2]);
        }
        return result;
    }
}
