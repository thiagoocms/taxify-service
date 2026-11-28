package br.com.cshub.taxify.service.fiscaldocument;

import br.com.cshub.taxify.common.DuplicateKeys;
import br.com.cshub.taxify.dto.sieg.XmlDownloadResultDTO;
import br.com.cshub.taxify.service.FiscalXmlIntegrationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;

/**
 * The manual upload of a package (CT-NSU-32), outside any transaction: the transactional import runs at most twice.
 * When the same key is stored at the same time by another upload or a capture, the first run loses on the unique key
 * and rolls back whole; the second reads the package again and finds that note already there ({@code duplicated}),
 * never a 500. Any other failure goes up as it is.
 */
@Service
public class FiscalXmlUploadService {

    private static final Logger log = LoggerFactory.getLogger(FiscalXmlUploadService.class);
    static final int ATTEMPTS = 2;

    /** Opens the package again for each attempt (the multipart's temporary file). */
    @FunctionalInterface
    public interface PackageSource {
        InputStream open() throws IOException;
    }

    private final FiscalXmlIntegrationService ingestion;

    public FiscalXmlUploadService(FiscalXmlIntegrationService ingestion) {
        this.ingestion = ingestion;
    }

    /** @param fileName the name of the file the user sent (an XML on its own is named by it in the rejections) */
    public XmlDownloadResultDTO upload(String companyId, PackageSource source, String fileName) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try (InputStream upload = source.open()) {
                return ingestion.importManual(companyId, upload, fileName);
            } catch (RuntimeException e) {
                if (attempt >= ATTEMPTS || !DuplicateKeys.isDuplicateKey(e)) {
                    throw e;
                }
                log.info("fiscal.xml.upload.retry company={} reason=duplicate", companyId);
            }
        }
    }
}
