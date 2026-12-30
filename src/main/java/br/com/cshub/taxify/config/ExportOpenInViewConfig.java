package br.com.cshub.taxify.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.orm.jpa.support.OpenEntityManagerInViewInterceptor;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;

import java.util.regex.Pattern;

/**
 * EXZ-RN-11: the XML ZIP streams for minutes, so it must not hold a pooled connection for the whole response. The
 * open-in-view session keeps one from its first query on, so these routes leave it out: their queries run in the
 * transaction of {@code exportSelection} and the stream touches no database. Everything else keeps open-in-view as before
 * (Boot backs off its own interceptor when this bean exists and registers this one the same way).
 */
@Configuration
public class ExportOpenInViewConfig {

    private static final Pattern EXPORT_ROUTES = Pattern.compile(".*/(integrations/xmls|transport-documents|notas-servico)/zip"
            + "|.*/notas-servico/relatorio\\.pdf|.*/notas-servico/[^/]+/pdf"); // the NFS-e report renders without holding a connection (NR-RN-13)
    /**
     * CI-RN-12: the bulk certificate import writes file by file, each in its own transaction after locking the company;
     * with open-in-view they would share the request's EntityManager and read a stale certificate from its cache.
     */
    /** DOM-RN-24: the Domínio export builds its ZIP in a temp file and streams it - no connection held for the response. */
    private static final Pattern DOMINIO_EXPORT_ROUTES = Pattern.compile(".*/dominio-exports(/xml)?");
    private static final Pattern CERTIFICATE_IMPORT_ROUTES = Pattern.compile(".*/certificate-imports(/.*)?");

    /** The routes that never hold the open-in-view connection (the Domínio export, TXT and XML, included). */
    static boolean skips(String uri) {
        return EXPORT_ROUTES.matcher(uri).matches() || DOMINIO_EXPORT_ROUTES.matcher(uri).matches()
                || CERTIFICATE_IMPORT_ROUTES.matcher(uri).matches();
    }

    @Bean
    public OpenEntityManagerInViewInterceptor openEntityManagerInViewInterceptor() {
        return new OpenEntityManagerInViewInterceptor() {
            @Override
            public void preHandle(WebRequest request) {
                if (!skipped(request)) {
                    super.preHandle(request);
                }
            }

            @Override
            public void afterCompletion(WebRequest request, Exception ex) {
                if (!skipped(request)) {
                    super.afterCompletion(request, ex);
                }
            }

            private boolean matches(String uri) {
                return skips(uri);
            }

            private boolean skipped(WebRequest request) {
                return request instanceof ServletWebRequest servlet && matches(servlet.getRequest().getRequestURI());
            }
        };
    }
}
