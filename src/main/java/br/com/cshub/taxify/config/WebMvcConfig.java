package br.com.cshub.taxify.config;

import br.com.cshub.taxify.common.time.DisplayTimeModule;
import br.com.cshub.taxify.security.FirmAccessInterceptor;
import br.com.cshub.taxify.security.TermsAcceptanceInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.i18n.LocaleChangeInterceptor;
import org.springframework.web.servlet.i18n.SessionLocaleResolver;

import java.util.List;
import java.util.Locale;

@Configuration
@EnableWebMvc
public class WebMvcConfig implements WebMvcConfigurer {

    private final ObjectProvider<FirmAccessInterceptor> firmAccessInterceptor;
    private final ObjectProvider<TermsAcceptanceInterceptor> termsInterceptor;

    public WebMvcConfig(ObjectProvider<FirmAccessInterceptor> firmAccessInterceptor,
                        ObjectProvider<TermsAcceptanceInterceptor> termsInterceptor) {
        this.firmAccessInterceptor = firmAccessInterceptor;
        this.termsInterceptor = termsInterceptor;
    }

    // CORS é tratado exclusivamente pelo CorsFilter (HIGHEST_PRECEDENCE) para
    // evitar headers Access-Control-Allow-Origin duplicados/conflitantes.

    @Bean
    public MessageSource messageSource() {
        ReloadableResourceBundleMessageSource messageSource = new ReloadableResourceBundleMessageSource();
        messageSource.setBasenames(
                "classpath:/i18n/fields",
                "classpath:/i18n/errors",
                "classpath:/i18n/messages");
        messageSource.setDefaultEncoding("UTF-8");
        return messageSource;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        LocaleChangeInterceptor localeChangeInterceptor = new LocaleChangeInterceptor();
        localeChangeInterceptor.setParamName("language");
        registry.addInterceptor(localeChangeInterceptor);
        // somente leitura do escritório bloqueado (F1-RN-08) - resolvido tarde: depende do messageSource daqui
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
                return firmAccessInterceptor.getObject().preHandle(request, response, handler);
            }
        });
        // the new acceptance of the terms (NSU-RN-38) - off by default, resolved late as the one above
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
                TermsAcceptanceInterceptor interceptor = termsInterceptor.getIfAvailable();
                return interceptor == null || interceptor.preHandle(request, response, handler);
            }
        });
    }

    /**
     * {@code @EnableWebMvc} builds the JSON converters apart from the application's {@code ObjectMapper} bean, so the
     * module that shows every moment in Recife has to be put in each of them (the same settings, plus the module).
     */
    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        converters.replaceAll(converter -> converter.getClass() == JacksonJsonHttpMessageConverter.class
                ? new JacksonJsonHttpMessageConverter(((JacksonJsonHttpMessageConverter) converter).getMapper().rebuild()
                        .addModule(new DisplayTimeModule()).build())
                : converter);
    }

    @Bean
    public LocaleResolver localeResolver() {
        SessionLocaleResolver slr = new SessionLocaleResolver();
        slr.setDefaultLocale(Locale.forLanguageTag("pt-BR"));
        return slr;
    }

}
