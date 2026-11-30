package br.com.cshub.taxify.service.assessment;

import java.time.YearMonth;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/** Where {@link TaxAssessmentService} reads the {@link AssessmentFigures} from. */
public interface AssessmentFigureSource {

    AssessmentFigures load(AssessmentFigures.Request request);

    /**
     * Entries of the month still to be reviewed, per company (the closing checklist): inbound NF-e/NFC-e not canceled,
     * not deleted, never reviewed or PENDING. Only companies with any.
     */
    Map<UUID, Long> pendingReviews(Collection<UUID> companyIds, YearMonth month);
}
