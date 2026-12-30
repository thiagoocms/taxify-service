package br.com.cshub.taxify.service.manualrectification;

import br.com.cshub.taxify.config.ManualRectificationProperties;
import br.com.cshub.taxify.domain.manualrectification.ManualFieldValue;
import br.com.cshub.taxify.domain.manualrectification.ManualRectificationField;
import br.com.cshub.taxify.domain.manualrectification.ManualRectificationState;
import br.com.cshub.taxify.repository.FiscalDocumentRepository;
import br.com.cshub.taxify.repository.ManualRectificationFieldRepository;
import br.com.cshub.taxify.repository.ManualRectificationRepository;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/** The store over the three tables: one indexed read of the header and, only when it exists, one of the fields. */
@Component
public class JpaManualRectificationStore implements ManualRectificationStore {

    private final FiscalDocumentRepository documents;
    private final ManualRectificationRepository headers;
    private final ManualRectificationFieldRepository fields;
    private final ManualRectificationProperties properties;

    public JpaManualRectificationStore(FiscalDocumentRepository documents, ManualRectificationRepository headers,
                                       ManualRectificationFieldRepository fields,
                                       ManualRectificationProperties properties) {
        this.properties = properties;
        this.documents = documents;
        this.headers = headers;
        this.fields = fields;
    }

    @Override
    public boolean engaged(UUID documentId) {
        return properties.isEnabled() || headers.existsById(documentId);
    }

    @Override
    public void lock(UUID documentId, UUID firmId) {
        if (firmId == null) {
            documents.lockById(documentId.toString());
        } else {
            documents.lockOfFirm(documentId.toString(), firmId.toString());
        }
    }

    @Override
    public ManualRectificationState load(UUID documentId) {
        return headers.findById(documentId).map(header -> {
            List<ManualFieldValue> active = fields.findOfDocument(documentId).stream().map(ManualRectificationField::toValue).toList();
            return ManualRectificationState.of(header.getVersion(), header.getFingerprint(), active);
        }).orElseGet(ManualRectificationState::none);
    }

    @Override
    public void recordFingerprint(UUID documentId, String fingerprint) {
        headers.findById(documentId).ifPresent(header -> header.setFingerprint(fingerprint));
    }
}
