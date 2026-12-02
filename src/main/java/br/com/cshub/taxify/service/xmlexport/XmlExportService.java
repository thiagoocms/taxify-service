package br.com.cshub.taxify.service.xmlexport;

import br.com.cshub.taxify.dto.export.XmlExportLimitsDTO;
import br.com.cshub.taxify.dto.fiscalxml.ServiceInvoiceDTOs;
import br.com.cshub.taxify.dto.fiscalxml.XmlSearchFilterDTO;
import br.com.cshub.taxify.service.FiscalXmlQueryService;
import br.com.cshub.taxify.service.ServiceInvoiceQueryService;
import br.com.cshub.taxify.service.fiscaldocument.TransportDocumentQueryService;
import org.springframework.stereotype.Service;

/**
 * Entry of the three XML exports (spec 2026-12-02): each screen reads its list through its own query service - the
 * list's predicate - and {@link XmlZipExporter} does the rest.
 */
@Service
public class XmlExportService {

    private final XmlZipExporter exporter;
    private final FiscalXmlQueryService notes;
    private final TransportDocumentQueryService transport;
    private final ServiceInvoiceQueryService serviceInvoices;

    public XmlExportService(XmlZipExporter exporter, FiscalXmlQueryService notes, TransportDocumentQueryService transport,
                            ServiceInvoiceQueryService serviceInvoices) {
        this.exporter = exporter;
        this.notes = notes;
        this.transport = transport;
        this.serviceInvoices = serviceInvoices;
    }

    public PreparedXmlExport notes(XmlSearchFilterDTO filter) {
        return exporter.prepare(XmlExportScreen.NFE, max -> notes.exportSelection(filter, max));
    }

    public PreparedXmlExport transport(TransportDocumentQueryService.Filter filter) {
        return exporter.prepare(XmlExportScreen.CTE, max -> transport.exportSelection(filter, max));
    }

    public PreparedXmlExport serviceInvoices(ServiceInvoiceDTOs.Filter filter) {
        return exporter.prepare(XmlExportScreen.NFSE, max -> serviceInvoices.exportSelection(filter, max));
    }

    /** EXZ-RN-16: the limit the front uses to disable the button without calling the export. */
    public XmlExportLimitsDTO limits() {
        return new XmlExportLimitsDTO(exporter.maxDocuments());
    }
}
