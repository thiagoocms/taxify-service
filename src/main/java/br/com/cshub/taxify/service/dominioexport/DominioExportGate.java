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

    public void requireEnabled() {
        if (!properties.isEnabled()) {
            throw new ResourceNotFoundException(DISABLED, messages.getMessage(DISABLED));
        }
    }
}
