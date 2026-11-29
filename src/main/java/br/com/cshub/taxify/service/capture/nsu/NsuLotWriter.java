package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.domain.capture.nsu.NsuAdvance;
import br.com.cshub.taxify.domain.capture.nsu.NsuCounters;
import br.com.cshub.taxify.domain.capture.nsu.ReadFailure;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.DocumentSourceKey;
import br.com.cshub.taxify.dto.sieg.XmlDownloadResultDTO;
import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import br.com.cshub.taxify.enumerated.ReadFailureReason;
import br.com.cshub.taxify.enumerated.ReadFailureStatus;
import br.com.cshub.taxify.enumerated.RetrievalMode;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlEnvelopeReader;
import br.com.cshub.taxify.repository.CaptureReadFailureRepository;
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
 * the cursor advance (conditional on the expected cursor and on the lease), the day's counters and the read failures
 * of the lot (N2-RN-31). An advance that touches no row ({@link CursorConflict}) rolls everything back, failures
 * included: the next tick does the batch again, without duplicating anything (the key is unique per company, FD-RN-12).
 * No provider call in here (C1).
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
    public record Routed(byte[] xml, NsuRouting.Decision decision, Long nsu) {
        public Routed(byte[] xml, NsuRouting.Decision decision) {
            this(xml, decision, null);
        }
    }

    /** The lot's NSU range and the documents of it that were not read (N2-RN-30), written with the advance. */
    public record Lot(long from, long to, List<ReadFailure> failures) {
        public Lot {
            failures = failures == null ? List.of() : List.copyOf(failures);
        }

        static final Lot NONE = new Lot(0, 0, List.of());
    }

    private final FiscalXmlIntegrationService ingestion;
    private final CompanyRepository companyRepository;
    private final CaptureStreamRepository streamRepository;
    private final CaptureStreamStatsRepository statsRepository;
    private final CaptureReadFailureRepository failureRepository;

    public NsuLotWriter(FiscalXmlIntegrationService ingestion, CompanyRepository companyRepository,
                        CaptureStreamRepository streamRepository, CaptureStreamStatsRepository statsRepository,
                        CaptureReadFailureRepository failureRepository) {
        this.ingestion = ingestion;
        this.companyRepository = companyRepository;
        this.streamRepository = streamRepository;
        this.statsRepository = statsRepository;
        this.failureRepository = failureRepository;
    }

    /** A batch without read failures to record. */
    @Transactional
    public NsuCounters store(String streamId, String owner, Long expectedCursor, NsuAdvance advance, List<Routed> routed,
                             DocumentSourceKey source, CaptureStreamCode warning, NsuCounters counters, LocalDate statDay,
                             Instant now, LocalDateTime nowRecife) {
        return store(streamId, owner, expectedCursor, advance, routed, Lot.NONE, source, warning, counters, statDay, now,
                nowRecife);
    }

    /**
     * @param counters the batch's counters so far (requests, discards); the stored ones are added here, and the whole
     *                 set is written with the advance
     * @param lot      the lot's range and the documents that were not read before the distribution; the ones the
     *                 ingestion refuses here are added to them
     */
    @Transactional
    public NsuCounters store(String streamId, String owner, Long expectedCursor, NsuAdvance advance, List<Routed> routed,
                             Lot lot, DocumentSourceKey source, CaptureStreamCode warning, NsuCounters counters, LocalDate statDay,
                             Instant now, LocalDateTime nowRecife) {
        List<ReadFailure> failures = new ArrayList<>(lot.failures());
        ingest(routed, source, counters, failures);

        int advanced = streamRepository.advance(streamId, owner, expectedCursor, advance.cursor(), advance.missingCursor(),
                advance.missingAttempts(), warning, now);
        if (advanced != 1) {
            throw new CursorConflict();
        }
        statsRepository.add(streamId, statDay, counters, nowRecife);
        failureRepository.insertAll(streamId, lot.from(), lot.to(), failures, FiscalXmlEnvelopeReader.VERSION, now);
        return counters;
    }

    /**
     * N2-RN-32: one failure tried again, in one transaction and without touching the cursor - the documents read now are
     * stored like any other. A lot row closes together with every other open lot row of the same lot
     * ({@code siblingIds}: a lot with two broken documents has two rows but is asked for once) and each NSU that still
     * fails (not read, or refused again by the ingestion) becomes a row of its own with the NSU. An NSU row stays
     * {@code STILL_FAILING} while it fails and is resolved only when nothing failed.
     *
     * @return true when nothing failed (resolved)
     */
    @Transactional
    public boolean storeReprocessed(String streamId, CaptureReadFailureRepository.Row failure, List<String> siblingIds,
                                    List<Routed> routed, List<ReadFailure> stillFailing, NsuCounters counters,
                                    DocumentSourceKey source, LocalDate statDay, Instant now, LocalDateTime nowRecife) {
        List<ReadFailure> rejected = new ArrayList<>();
        ingest(routed, source, counters, rejected);
        counters.parseErrors = 0; // counted when the documents were first read
        boolean clean = stillFailing.isEmpty() && rejected.isEmpty();
        boolean lotRow = failure.nsu() == null;
        // NSU-RN-10: an NSU not delivered before that came now is resolved; what fails in it now is a row of its own
        boolean replaced = lotRow || ReadFailureReason.NOT_DELIVERED.name().equals(failure.reason());
        if (replaced) {
            for (ReadFailure found : stillFailing) {
                failureRepository.insertStillFailing(streamId, failure.lotFrom(), failure.lotTo(), found,
                        FiscalXmlEnvelopeReader.VERSION, now);
            }
            for (ReadFailure found : rejected) {
                failureRepository.insertStillFailing(streamId, failure.lotFrom(), failure.lotTo(), found,
                        FiscalXmlEnvelopeReader.VERSION, now);
            }
        }
        int closed = failureRepository.finishAttempt(failure.id(), replaced || clean ? ReadFailureStatus.RESOLVED
                : ReadFailureStatus.STILL_FAILING, FiscalXmlEnvelopeReader.VERSION, now);
        if (lotRow) {
            for (String sibling : siblingIds) {
                closed += failureRepository.finishAttempt(sibling, ReadFailureStatus.RESOLVED, FiscalXmlEnvelopeReader.VERSION, now);
            }
        }
        if (clean) {
            // N2-RN-42: only the rows this UPDATE really closed (one closed meanwhile by another write is not counted twice)
            counters.readFailuresResolved += closed;
        }
        statsRepository.add(streamId, statDay, counters, nowRecife);
        return clean;
    }

    /**
     * Stores the routed documents of every company they go to, adding what the ingestion refuses to {@code failures}
     * (with the NSU when the document's NSU is known: those go one by one so the refusal can be told apart).
     */
    private void ingest(List<Routed> routed, DocumentSourceKey source, NsuCounters counters, List<ReadFailure> failures) {
        Map<UUID, List<Routed>> regular = new LinkedHashMap<>();
        Map<UUID, List<Routed>> oldEvents = new LinkedHashMap<>();
        for (Routed item : routed) {
            Map<UUID, List<Routed>> target = switch (item.decision().outcome()) {
                case STORE, EVENT -> regular;
                case OLD_EVENT -> oldEvents;
                default -> null;
            };
            if (target == null) {
                continue;
            }
            for (UUID companyId : item.decision().companies()) {
                target.computeIfAbsent(companyId, key -> new ArrayList<>()).add(item);
            }
        }
        Map<UUID, Company> companies = new LinkedHashMap<>();
        List<UUID> ids = new ArrayList<>(regular.keySet());
        oldEvents.keySet().stream().filter(id -> !regular.containsKey(id)).forEach(ids::add);
        companyRepository.findAllById(ids).forEach(company -> companies.put(company.getId(), company));

        regular.forEach((companyId, items) -> {
            Company company = companies.get(companyId);
            if (company == null) {
                return;
            }
            List<byte[]> unknownNsu = new ArrayList<>();
            for (Routed item : items) {
                if (item.nsu() == null) {
                    unknownNsu.add(item.xml());
                } else {
                    storeDocuments(company, List.of(item.xml()), source, counters, failures, item.nsu());
                }
            }
            if (!unknownNsu.isEmpty()) {
                storeDocuments(company, unknownNsu, source, counters, failures, null);
            }
        });
        oldEvents.forEach((companyId, items) -> {
            Company company = companies.get(companyId);
            if (company != null) {
                XmlDownloadResultDTO result = ingestion.ingestCaptured(company, items.stream().map(Routed::xml).toList(), source,
                        RetrievalMode.NSU);
                counters.oldEventsApplied += result.totalEventsRecorded();
            }
        });
    }

    private void storeDocuments(Company company, List<byte[]> xmls, DocumentSourceKey source, NsuCounters counters,
                                List<ReadFailure> failures, Long nsu) {
        XmlDownloadResultDTO result = ingestion.ingestCaptured(company, xmls, source, RetrievalMode.NSU);
        counters.storedNew += result.totalPersistedNew();
        counters.duplicated += result.totalDuplicatedSkipped();
        counters.parseErrors += result.totalParseErrors();
        counters.eventsStored += result.totalEventsRecorded();
        // N2-RN-29: a document the ingestion refused - only that it was (and its NSU when known), never its content
        for (int i = 0; i < result.totalParseErrors(); i++) {
            failures.add(new ReadFailure(ReadFailureReason.INGESTION_REJECTED, null, nsu, "OTHER"));
        }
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
        advanceOnly(streamId, owner, expectedCursor, advance, warning, counters, Lot.NONE, statDay, now, nowRecife);
    }

    /** As above, with the lot's read failures ({@code STORE_SKIPPED} included) in the same transaction (N2-RN-31). */
    @Transactional
    public void advanceOnly(String streamId, String owner, Long expectedCursor, NsuAdvance advance, CaptureStreamCode warning,
                            NsuCounters counters, Lot lot, LocalDate statDay, Instant now, LocalDateTime nowRecife) {
        if (streamRepository.advance(streamId, owner, expectedCursor, advance.cursor(), advance.missingCursor(),
                advance.missingAttempts(), warning, now) != 1) {
            throw new CursorConflict();
        }
        statsRepository.add(streamId, statDay, counters, nowRecife);
        failureRepository.insertAll(streamId, lot.from(), lot.to(), new ArrayList<>(lot.failures()),
                FiscalXmlEnvelopeReader.VERSION, now);
    }
}
