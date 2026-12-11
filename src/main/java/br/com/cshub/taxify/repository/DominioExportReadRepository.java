package br.com.cshub.taxify.repository;

import br.com.cshub.taxify.domain.fiscaldocument.Nfe;
import br.com.cshub.taxify.service.dominioexport.ItemRow;
import br.com.cshub.taxify.service.dominioexport.NoteRow;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * The reads of the export to the Domínio (spec 2026-12-07, section 7): the notes with the <b>same predicate</b> as the
 * NF-e list ({@link FiscalDocumentSearchFilter#WHERE}, DOM-RN-02) and the items of a batch of notes, both as projections -
 * no entity, no collection, a fixed number of queries whatever the volume.
 */
public interface DominioExportReadRepository extends Repository<Nfe, UUID> {

    String NOTE = "select new br.com.cshub.taxify.service.dominioexport.NoteRow(d.id, d.number, d.series, d.issueDate,"
            + " d.accessKey, d.status, d.companyRole,"
            + " coalesce(d.review.status, br.com.cshub.taxify.enumerated.ReviewStatus.PENDING),"
            + " d.issuer.document, d.xmlFilePath, d.xmlPurgedAt, d.totalAmount, d.header.destinationType, d.rectifiedFilePath, d.lastRectificationCheckedAt, d.issuer.name) from Nfe d where";

    @Query("select count(d) from Nfe d where" + FiscalDocumentSearchFilter.WHERE)
    long count(@Param(FiscalDocumentSearchFilter.PARAM) FiscalDocumentSearchFilter filter);

    @Query(NOTE + FiscalDocumentSearchFilter.WHERE + " order by d.issueDate, d.id")
    List<NoteRow> notes(@Param(FiscalDocumentSearchFilter.PARAM) FiscalDocumentSearchFilter filter);

    @Query("select new br.com.cshub.taxify.service.dominioexport.ItemRow(i.document.id, i.itemNumber, i.product.code,"
            + " i.product.description, i.product.cfop, i.totalAmount, i.effectiveCfop) from FiscalDocumentItem i"
            + " where i.document.id in :documentIds order by i.document.id, i.itemNumber")
    List<ItemRow> items(@Param("documentIds") Collection<UUID> documentIds);
}
