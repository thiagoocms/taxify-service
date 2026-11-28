package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.domain.capture.nsu.NsuAdvance;
import br.com.cshub.taxify.domain.capture.nsu.NsuCounters;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.dto.sieg.XmlDownloadResultDTO;
import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.repository.CaptureStreamRepository;
import br.com.cshub.taxify.repository.CaptureStreamStatsRepository;
import br.com.cshub.taxify.repository.CompanyRepository;
import br.com.cshub.taxify.service.FiscalXmlIntegrationService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * NSU-RN-05 and 08: one batch of the cursor in one short transaction - the documents of every company that matched,
 * the cursor advance (conditional on the expected cursor and on the lease) and the day's counters. An advance that
 * touches no row ({@link CursorConflict}) rolls everything back: the next tick does the batch again, without
 * duplicating anything (the key is unique per company, FD-RN-12). No provider call in here (C1).
 */
@Service
public class NsuLotWriter {

    /** Another instance moved the cursor, or the lease was lost: the batch is undone. */
    public static class CursorConflict extends RuntimeException {
        public CursorConflict() {
            super("cursor advance did not match");
        }
    }

    /** One XML of the batch with the companies it goes to and whether it is an old event (counted apart). */
    public record Routed(byte[] xml, NsuRouting.Decision decision) {
    }

    private final FiscalXmlIntegrationService ingestion;
    private final CompanyRepository companyRepository;
    private final CaptureStreamRepository streamRepository;
    private final CaptureStreamStatsRepository statsRepository;

    public NsuLotWriter(FiscalXmlIntegrationService ingestion, CompanyRepository companyRepository,
                        CaptureStreamRepository streamRepository, CaptureStreamStatsRepository statsRepository) {
        this.ingestion = ingestion;
        this.companyRepository = companyRepository;
        this.streamRepository = streamRepository;
        this.statsRepository = statsRepository;
    }

    /**
     * @param counters the batch's counters so far (requests, discards); the stored ones are added here, and the whole
     *                 set is written with the advance
     */
    @Transactional
    public NsuCounters store(String streamId, String owner, Long expectedCursor, NsuAdvance advance, List<Routed> routed,
                             DocumentSourceKey source, CaptureStreamCode warning, NsuCounters counters, LocalDate statDay,
                             Instant now, LocalDateTime nowRecife) {
        Map<UUID, List<byte[]>> regular = new LinkedHashMap<>();
        Map<UUID, List<byte[]>> oldEvents = new LinkedHashMap<>();
        for (Routed item : routed) {
            Map<UUID, List<byte[]>> target = switch (item.decision().outcome()) {
                case STORE, EVENT -> regular;
                case OLD_EVENT -> oldEvents;
                default -> null;
            };
            if (target == null) {
                continue;
            }
            for (UUID companyId : item.decision().companies()) {
                target.computeIfAbsent(companyId, key -> new ArrayList<>()).add(item.xml());
            }
        }
        Map<UUID, Company> companies = new LinkedHashMap<>();
        List<UUID> ids = new ArrayList<>(regular.keySet());
        oldEvents.keySet().stream().filter(id -> !regular.containsKey(id)).forEach(ids::add);
        companyRepository.findAllById(ids).forEach(company -> companies.put(company.getId(), company));

        regular.forEach((companyId, xmls) -> {
            Company company = companies.get(companyId);
            if (company != null) {
                XmlDownloadResultDTO result = ingestion.ingestCaptured(company, xmls, source, RetrievalMode.NSU);
                counters.storedNew += result.totalPersistedNew();
                counters.duplicated += result.totalDuplicatedSkipped();
                counters.parseErrors += result.totalParseErrors();
                counters.eventsStored += result.totalEventsRecorded();
            }
        });
        oldEvents.forEach((companyId, xmls) -> {
            Company company = companies.get(companyId);
            if (company != null) {
                XmlDownloadResultDTO result = ingestion.ingestCaptured(company, xmls, source, RetrievalMode.NSU);
                counters.oldEventsApplied += result.totalEventsRecorded();
            }
        });

        int advanced = streamRepository.advance(streamId, owner, expectedCursor, advance.cursor(), advance.missingCursor(),
                advance.missingAttempts(), warning, now);
        if (advanced != 1) {
            throw new CursorConflict();
        }
        statsRepository.add(streamId, statDay, counters, nowRecife);
        return counters;
    }

    /**
     * A batch that failed to store several times in a row, isolated: one document in its own transaction - what it
     * stored goes into {@code counters} only when it commits.
     */
    @Transactional
    public void storeOne(Routed item, DocumentSourceKey source, NsuCounters counters) {
        NsuCounters own = new NsuCounters();
        for (Company company : companyRepository.findAllById(item.decision().companies())) {
            XmlDownloadResultDTO result = ingestion.ingestCaptured(company, List.of(item.xml()), source, RetrievalMode.NSU);
            if (item.decision().outcome() == NsuRouting.Outcome.OLD_EVENT) {
                own.oldEventsApplied += result.totalEventsRecorded();
            } else {
                own.storedNew += result.totalPersistedNew();
                own.duplicated += result.totalDuplicatedSkipped();
                own.parseErrors += result.totalParseErrors();
                own.eventsStored += result.totalEventsRecorded();
            }
        }
        counters.storedNew += own.storedNew;
        counters.duplicated += own.duplicated;
        counters.parseErrors += own.parseErrors;
        counters.eventsStored += own.eventsStored;
        counters.oldEventsApplied += own.oldEventsApplied;
    }

    /** The advance and the counters of an isolated batch (its documents already stored one by one). */
    @Transactional
    public void advanceOnly(String streamId, String owner, Long expectedCursor, NsuAdvance advance, CaptureStreamCode warning,
                            NsuCounters counters, LocalDate statDay, Instant now, LocalDateTime nowRecife) {
        if (streamRepository.advance(streamId, owner, expectedCursor, advance.cursor(), advance.missingCursor(),
                advance.missingAttempts(), warning, now) != 1) {
            throw new CursorConflict();
        }
        statsRepository.add(streamId, statDay, counters, nowRecife);
    }
}
