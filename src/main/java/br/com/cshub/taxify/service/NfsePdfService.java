package br.com.cshub.taxify.service;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.exception.UnprocessableEntityException;
import br.com.cshub.taxify.integration.nfse.NfsePdfView;
import br.com.cshub.taxify.service.report.NfsePdfRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * The PDF of one NFS-e, assembled from its stored XML (spec 2026-12-30, NP-RN-01): no call to the ADN, SIEG or the city hall,
 * nothing saved - it is built at every request, as the DANFE is. Access is the one of the XML download
 * ({@link ServiceInvoiceQueryService#storedXml}).
 */
@Service
public class NfsePdfService {

    private static final Logger log = LoggerFactory.getLogger(NfsePdfService.class);

    private final ServiceInvoiceQueryService queryService;
    private final MessageService messageService;
    private final Clock clock;

    public NfsePdfService(ServiceInvoiceQueryService queryService, MessageService messageService, Clock clock) {
        this.queryService = queryService;
        this.messageService = messageService;
        this.clock = clock;
    }

    /** NP-RN-13: the file is named by the note number only (letters and digits), or by its id; never a CNPJ or a key. */
    public record NfsePdf(String fileName, byte[] content) {
    }

    public NfsePdf generate(UUID id) {
        long started = System.currentTimeMillis();
        ServiceInvoiceQueryService.StoredNfse stored = queryService.storedXml(id);
        NfsePdfView view = NfsePdfView.read(stored.xml()).orElseThrow(() -> unreadable(id));
        byte[] pdf = NfsePdfRenderer.render(view.withCanceled(stored.canceled() || view.canceled()), LocalDateTime.now(clock));
        log.info("nfse.pdf generated id={} layout={} pages={} ms={}", id, view.layout(), NfsePdfRenderer.pageCount(pdf),
                System.currentTimeMillis() - started);
        return new NfsePdf(fileName(stored.number(), view.number(), id), pdf);
    }

    private UnprocessableEntityException unreadable(UUID id) {
        log.info("nfse.pdf failed id={} reason=UNREADABLE", id);
        return new UnprocessableEntityException("error.nfse.pdf.unreadable", messageService.getMessage("error.nfse.pdf.unreadable"));
    }

    static String fileName(String storedNumber, String xmlNumber, UUID id) {
        String number = (storedNumber == null || storedNumber.isBlank() ? xmlNumber : storedNumber);
        String clean = number == null ? "" : number.replaceAll("[^A-Za-z0-9]", "");
        return "nfse-" + (clean.isEmpty() ? id : clean) + ".pdf";
    }
}
