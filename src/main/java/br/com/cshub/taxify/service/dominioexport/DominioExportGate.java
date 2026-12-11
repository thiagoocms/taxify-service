package br.com.cshub.taxify.service.dominioexport;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.exception.ResourceNotFoundException;
import org.springframework.stereotype.Component;

/** The switch {@code TAXIFY_DOMINIO_EXPORT_ENABLED} (off by default): with it off every route but the settings is a 404. */
@Component
public class DominioExportGate {

    static final String DISABLED = "error.dominioExport.disabled";

    private final DominioExportProperties properties;
    private final MessageService messages;

    public DominioExportGate(DominioExportProperties properties, MessageService messages) {
        this.properties = properties;
        this.messages = messages;
    }

    public boolean enabled() {
        return properties.isEnabled();
    }

    static final String XML_MIRROR_DISABLED = "error.dominioExport.xmlMirror.disabled";

    public boolean xmlMirrorEnabled() {
        return properties.isEnabled() && properties.isXmlMirrorEnabled();
    }

    /** The general key first (404 disabled), then the key of the XML with the mirror CFOP (spec 2026-12-10, 6.5). */
    public void requireXmlMirrorEnabled() {
        requireEnabled();
        if (!properties.isXmlMirrorEnabled()) {
            throw new ResourceNotFoundException(XML_MIRROR_DISABLED, messages.getMessage(XML_MIRROR_DISABLED));
        }
    }

    public void requireEnabled() {
        if (!properties.isEnabled()) {
            throw new ResourceNotFoundException(DISABLED, messages.getMessage(DISABLED));
        }
    }
}
