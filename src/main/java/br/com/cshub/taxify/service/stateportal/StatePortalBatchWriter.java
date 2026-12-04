package br.com.cshub.taxify.service.stateportal;

import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.dto.sieg.XmlDownloadResultDTO;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.repository.StatePortalCompanyRepository;
import br.com.cshub.taxify.service.FiscalXmlIntegrationService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * One batch of one company from a state portal package (spec 2026-12-04, PES-RN-10, 11, 13), in one transaction: the
 * notes and events stored by the common persistence with the origin of the provider and retrieval mode {@code NONE},
 * and the coverage of each model grown by the atomic upsert in the same transaction.
 */
@Component
public class StatePortalBatchWriter {

    /** A file of the batch; {@code outboundDay} = the issue day in Recife of an outgoing note (null otherwise). */
    public record Item(byte[] xml, String name, String model, LocalDate outboundDay) {
    }

    public record Result(int stored, int alreadyPresent, int parseErrors, List<XmlDownloadResultDTO.Rejection> rejections) {
    }

    private final FiscalXmlIntegrationService ingestion;
    private final CompanyRepository companyRepository;
    private final StatePortalCompanyRepository coverageRepository;
    private final Clock clock;

    public StatePortalBatchWriter(FiscalXmlIntegrationService ingestion, CompanyRepository companyRepository,
                                  StatePortalCompanyRepository coverageRepository, Clock clock) {
        this.ingestion = ingestion;
        this.companyRepository = companyRepository;
        this.coverageRepository = coverageRepository;
        this.clock = clock;
    }

    @Transactional
    public Result write(UUID firmId, UUID companyId, String providerKey, List<Item> items) {
        Company company = companyRepository.findById(companyId).orElseThrow();
        List<byte[]> xmls = new ArrayList<>(items.size());
        List<String> names = new ArrayList<>(items.size());
        for (Item item : items) {
            xmls.add(item.xml());
            names.add(item.name());
        }
        XmlDownloadResultDTO result = ingestion.ingestFromPackage(company, xmls, names, DocumentSourceKey.of(providerKey),
                RetrievalMode.NONE);
        LocalDateTime now = LocalDateTime.now(clock);
        coverageByModel(items).forEach((model, days) -> coverageRepository.upsertCoverage(companyId, model, firmId,
                providerKey, days.from, days.until, now, days.count));
        return new Result(result.totalPersistedNew(), result.totalDuplicatedSkipped(), result.totalParseErrors(),
                result.rejections());
    }

    /** PES-RN-13: the smallest and greatest issue day (Recife) of the outgoing notes of each model. */
    static Map<String, Days> coverageByModel(List<Item> items) {
        Map<String, Days> byModel = new TreeMap<>();
        for (Item item : items) {
            if (item.outboundDay() == null || item.model() == null) {
                continue;
            }
            byModel.computeIfAbsent(item.model(), m -> new Days()).add(item.outboundDay());
        }
        return byModel;
    }

    static final class Days {
        LocalDate from;
        LocalDate until;
        int count;

        void add(LocalDate day) {
            from = from == null || day.isBefore(from) ? day : from;
            until = until == null || day.isAfter(until) ? day : until;
            count++;
        }
    }
}
