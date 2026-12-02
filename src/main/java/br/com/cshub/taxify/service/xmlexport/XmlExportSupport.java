package br.com.cshub.taxify.service.xmlexport;

import br.com.cshub.taxify.common.DocumentNumbers;
import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.domain.company.Company;
import br.com.cshub.taxify.domain.fiscaldocument.FiscalDocument;
import br.com.cshub.taxify.domain.fiscaldocument.GoodsInvoice;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/**
 * What the three list services share to answer an export (EXZ-RN-01, 11): the order and the page of the projection, the
 * row of a document, the selection with its limit rules. The predicate is always the list itself - this never writes a
 * query.
 */
@Component
public class XmlExportSupport {

    /** EXZ-RN-11: the projection is read in pages of this size. */
    public static final int PAGE_SIZE = 500;
    /** EXZ-RN-15: oldest first, then id (a stable order for the pages). */
    public static final Sort ORDER = Sort.by(Sort.Order.asc("issueDate"), Sort.Order.asc("id"));

    private final MessageService messages;
    @PersistenceContext
    private EntityManager entityManager;

    public XmlExportSupport(MessageService messages) {
        this.messages = messages;
    }

    public FilterLines filters() {
        return new FilterLines(messages);
    }

    public MessageService messages() {
        return messages;
    }

    public static Pageable firstOfOne() {
        return PageRequest.of(0, 1, ORDER);
    }

    public static Pageable page(int index) {
        return PageRequest.of(index, PAGE_SIZE, ORDER);
    }

    public static XmlExportRow row(FiscalDocument document) {
        String rectified = document instanceof GoodsInvoice goods ? goods.getRectifiedFilePath() : null;
        return new XmlExportRow(document.getId(), document.getDocumentType().name(), document.getNumber(),
                document.getSeries(), document.getIssueDate(), document.getAccessKey(), document.getXmlFilePath(), rectified,
                document.getXmlPurgedAt());
    }

    public static List<XmlExportRow> rows(List<? extends FiscalDocument> documents) {
        return documents.stream().map(XmlExportSupport::row).toList();
    }

    /** All the pages of a list, as rows; the persistence context is emptied after each page so memory stays flat. */
    public List<XmlExportRow> readAll(IntFunction<? extends Slice<? extends FiscalDocument>> pageOf) {
        List<XmlExportRow> rows = new ArrayList<>();
        int index = 0;
        Slice<? extends FiscalDocument> page;
        do {
            page = pageOf.apply(index++);
            rows.addAll(rows(page.getContent()));
            if (entityManager != null) {
                entityManager.clear();
            }
        } while (page.hasNext());
        return rows;
    }

    /** The selection of a company; the rows are only read when there is something to export and within the limit. */
    public XmlExportSelection selection(Company company, String fileType, LocalDate from, LocalDate to, FilterLines filters,
                                        long total, int maxDocuments, Supplier<List<XmlExportRow>> rows) {
        boolean readable = total > 0 && total <= maxDocuments;
        return new XmlExportSelection(company.getId(),
                company.getAccountingFirm() == null ? null : company.getAccountingFirm().getId(),
                company.getName(), companyDocument(company), fileType, from, to,
                filters.lines(), filters.names(), total, readable ? rows.get() : List.of());
    }

    private static String companyDocument(Company company) {
        return company.getDocument() == null || company.getDocument().getNumber() == null ? ""
                : DocumentNumbers.onlyDigits(company.getDocument().getNumber());
    }
}
