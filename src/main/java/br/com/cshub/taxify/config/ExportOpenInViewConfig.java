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

    private static final Pattern EXPORT_ROUTES = Pattern.compile(".*/(integrations/xmls|transport-documents|notas-servico)/zip");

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

            private boolean skipped(WebRequest request) {
                return request instanceof ServletWebRequest servlet && EXPORT_ROUTES.matcher(servlet.getRequest().getRequestURI()).matches();
            }
        };
    }
}
