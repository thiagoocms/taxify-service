package br.com.cshub.taxify.service.assessment.summary;

import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocumentItem;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository;
import br.com.cshub.taxify.repository.AssessmentMonthlySummaryRepository.CompanyMonth;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.Hibernate;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.engine.spi.TransactionCompletionCallbacks;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.hibernate.event.spi.PostDeleteEvent;
import org.hibernate.event.spi.PostDeleteEventListener;
import org.hibernate.event.spi.PostInsertEvent;
import org.hibernate.event.spi.PostInsertEventListener;
import org.hibernate.event.spi.PostUpdateEvent;
import org.hibernate.event.spi.PostUpdateEventListener;
import org.hibernate.persister.entity.EntityPersister;
import org.hibernate.proxy.HibernateProxy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Keeps the monthly summary of the assessment honest: every write of an NF-e/NFC-e or of one of its items through
 * Hibernate - SIEG, NSU, SEFAZ, upload, cancellation events, reprocessing, rectification, deletion (soft deletes are
 * updates) - records the (company, month) it touched in {@code assessment_summary_changes}, <b>in the same
 * transaction</b>: after the flush of the commit, on the transaction's own connection. The change commits with the notes
 * or not at all, so a reader that sees the new notes also sees the change, and reads that (company, month) from the
 * notes until the summary is rebuilt ({@link MonthlySummaryFigures}).
 *
 * <p>A note's update counts only when a field the summary reads changed (company, issue date, direction, status,
 * deleted, review); both the old and the new month are recorded. Without the old state the whole company is. An item records
 * the month of its note (looked up on the connection when the note was not loaded). A company created by the
 * application starts built (it has no note). Native SQL on the notes - none in the application today besides the XML
 * purge, which the summary doesn't read - is not seen: the nightly reconciliation rebuilds every company.
 */
@Component
public class MonthlySummaryChangeTracker implements PostInsertEventListener, PostUpdateEventListener, PostDeleteEventListener {

    static final Set<String> DOCUMENT_FIELDS = Set.of("company", "issueDate", "direction", "status", "deleted", "review");
    static final Set<String> ITEM_FIELDS = Set.of("document", "product", "totalAmount", "ibsCbs");

    private final EntityManagerFactory entityManagerFactory;
    private final Clock clock;
    /** Per Hibernate session, what its current transaction touched (identity keys: sessions don't override equals). */
    private final Map<SharedSessionContractImplementor, Pending> pending = Collections.synchronizedMap(new WeakHashMap<>());

    public MonthlySummaryChangeTracker(EntityManagerFactory entityManagerFactory, Clock clock) {
        this.entityManagerFactory = entityManagerFactory;
        this.clock = clock;
    }

    @PostConstruct
    void register() {
        EventListenerRegistry registry = entityManagerFactory.unwrap(SessionFactoryImplementor.class)
                .getServiceRegistry().getService(EventListenerRegistry.class);
        registry.appendListeners(EventType.POST_INSERT, this);
        registry.appendListeners(EventType.POST_UPDATE, this);
        registry.appendListeners(EventType.POST_DELETE, this);
    }

    /** What one transaction touched. */
    static final class Pending {
        final Set<CompanyMonth> months = new HashSet<>();
        final Set<UUID> documents = new HashSet<>();
        final Set<UUID> newCompanies = new HashSet<>();

        void month(Company company, LocalDateTime issueDate) {
            UUID companyId = company == null ? null : company.getId();
            if (companyId != null && issueDate != null) {
                months.add(new CompanyMonth(companyId, YearMonth.from(issueDate).atDay(1)));
            }
        }

        void wholeCompany(Company company) {
            if (company != null && company.getId() != null) {
                months.add(new CompanyMonth(company.getId(), AssessmentMonthlySummaryRepository.FULL_PERIOD));
            }
        }

        void item(GoodsInvoice document) {
            if (document == null) {
                return;
            }
            if (document instanceof HibernateProxy proxy && !Hibernate.isInitialized(proxy)) {
                documents.add((UUID) proxy.getHibernateLazyInitializer().getIdentifier());
            } else {
                month(document.getCompany(), document.getIssueDate());
            }
        }

        boolean isEmpty() {
            return months.isEmpty() && documents.isEmpty() && newCompanies.isEmpty();
        }
    }

    @Override
    public void onPostInsert(PostInsertEvent event) {
        switch (event.getEntity()) {
            case GoodsInvoice document -> pending(event.getSession()).month(document.getCompany(), document.getIssueDate());
            case FiscalDocumentItem item -> pending(event.getSession()).item(item.getDocument());
            case Company company -> pending(event.getSession()).newCompanies.add(company.getId());
            default -> {
            }
        }
    }

    @Override
    public void onPostUpdate(PostUpdateEvent event) {
        switch (event.getEntity()) {
            case GoodsInvoice document when touches(event, DOCUMENT_FIELDS) -> {
                Pending touched = pending(event.getSession());
                touched.month(document.getCompany(), document.getIssueDate());
                Object[] old = event.getOldState();
                if (old == null) {
                    touched.wholeCompany(document.getCompany());
                } else {
                    touched.month((Company) old[index(event.getPersister(), "company")],
                            (LocalDateTime) old[index(event.getPersister(), "issueDate")]);
                }
            }
            case FiscalDocumentItem item when touches(event, ITEM_FIELDS) -> {
                Pending touched = pending(event.getSession());
                touched.item(item.getDocument());
                Object[] old = event.getOldState();
                if (old != null) {
                    touched.item((GoodsInvoice) old[index(event.getPersister(), "document")]);
                }
            }
            default -> {
            }
        }
    }

    @Override
    public void onPostDelete(PostDeleteEvent event) {
        switch (event.getEntity()) {
            case GoodsInvoice document -> pending(event.getSession()).month(document.getCompany(), document.getIssueDate());
            case FiscalDocumentItem item -> pending(event.getSession()).item(item.getDocument());
            default -> {
            }
        }
    }

    @Override
    public boolean requiresPostCommitHandling(EntityPersister persister) {
        return false;
    }

    /** A field the summary reads changed - or Hibernate can't tell which did. */
    static boolean touches(PostUpdateEvent event, Set<String> fields) {
        int[] dirty = event.getDirtyProperties();
        if (dirty == null) {
            return true;
        }
        String[] names = event.getPersister().getPropertyNames();
        for (int index : dirty) {
            if (fields.contains(names[index])) {
                return true;
            }
        }
        return false;
    }

    private static int index(EntityPersister persister, String property) {
        String[] names = persister.getPropertyNames();
        for (int i = 0; i < names.length; i++) {
            if (names[i].equals(property)) {
                return i;
            }
        }
        throw new IllegalStateException("No property " + property + " in " + persister.getEntityName());
    }

    /**
     * The session's set for the current transaction; the first touch registers the write before the commit (after the
     * flush, so the last statements of the transaction count too) and the cleanup after it.
     */
    private Pending pending(SharedSessionContractImplementor session) {
        Pending existing = pending.get(session);
        if (existing != null) {
            return existing;
        }
        Pending created = new Pending();
        pending.put(session, created);        TransactionCompletionCallbacks callbacks = session.getTransactionCompletionCallbacks();
        callbacks.registerCallback((TransactionCompletionCallbacks.BeforeCompletionCallback) this::write);
        callbacks.registerCallback((TransactionCompletionCallbacks.AfterCompletionCallback) (success, s) -> pending.remove(s, created));
        // a rollback may leave Hibernate's callbacks unprocessed: Spring's end of the transaction drops the set too, so a
        // later transaction of the same session (open-in-view) starts its own set and registers its own write
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    pending.remove(session, created);
                }
            });
        }
        return created;
    }

    private void write(SharedSessionContractImplementor session) {
        Pending touched = pending.remove(session);        if (touched == null || touched.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        session.doWork(connection -> write(connection, touched, now));
    }

    static void write(Connection connection, Pending touched, LocalDateTime now) throws SQLException {
        Set<CompanyMonth> months = new HashSet<>(touched.months);
        if (!touched.documents.isEmpty()) {
            months.addAll(AssessmentMonthlySummaryRepository.monthsOfDocuments(connection, touched.documents));
        }
        // a whole-company change already covers its months
        Set<UUID> whole = new HashSet<>();
        months.stream().filter(change -> AssessmentMonthlySummaryRepository.FULL_PERIOD.equals(change.period()))
                .forEach(change -> whole.add(change.companyId()));
        months.removeIf(change -> whole.contains(change.companyId()) && !AssessmentMonthlySummaryRepository.FULL_PERIOD.equals(change.period()));
        AssessmentMonthlySummaryRepository.insertChanges(connection, months, now);
        AssessmentMonthlySummaryRepository.insertBuiltCompanies(connection, touched.newCompanies, now);
    }
}
