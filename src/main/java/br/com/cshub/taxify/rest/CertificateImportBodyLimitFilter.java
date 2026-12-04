package br.com.cshub.taxify.rest;

import br.com.cshub.taxify.common.MessageService;
import br.com.cshub.taxify.config.CertificateImportProperties;
import br.com.cshub.taxify.constants.AppConstants;
import br.com.cshub.taxify.exception.PayloadTooLargeException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * The limit of 2 MB of the body of the bulk certificate import routes only (CI-RN-03, B-CI-05): 413
 * {@code error.certificate.import.too.large} with {@code maxBytes}, in the error format of the API (it goes through the
 * same {@code @RestControllerAdvice}). A declared {@code Content-Length} above the limit is refused without keeping
 * anything; without one (chunked) the body is read up to the limit plus one byte, in memory only. Either way an oversized
 * body is read to the end and discarded (up to 8 MB) before the 413, so the client receives it. The body is never
 * written to disk or to a log.
 */
@Component
public class CertificateImportBodyLimitFilter extends OncePerRequestFilter {

    /** How much of an oversized chunked body is read and discarded so the client sees the 413 (8 MB). */
    static final long DRAIN_LIMIT_BYTES = 8L * 1024 * 1024;
    private static final String PATH = AppConstants.API + AppConstants.V1 + "/certificate-imports";

    private final HandlerExceptionResolver resolver;
    private final MessageService messageService;

    public CertificateImportBodyLimitFilter(@Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver,
                                            MessageService messageService) {
        this.resolver = resolver;
        this.messageService = messageService;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !"POST".equalsIgnoreCase(request.getMethod()) || !(path.equals(PATH) || path.startsWith(PATH + "/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        int max = CertificateImportProperties.MAX_BODY_BYTES;
        long declared = request.getContentLengthLong();
        if (declared > max) {
            if (declared <= DRAIN_LIMIT_BYTES) {
                drain(request);
            }
            resolver.resolveException(request, response, null, tooLarge());
            return;
        }
        if (declared >= 0) {
            chain.doFilter(request, response);
            return;
        }
        byte[] body = request.getInputStream().readNBytes(max + 1);
        if (body.length > max) {
            drain(request);
            resolver.resolveException(request, response, null, tooLarge());
            return;
        }
        chain.doFilter(new BufferedBodyRequest(request, body), response);
    }

    /**
     * A body above the limit is read to the end (discarded, up to {@link #DRAIN_LIMIT_BYTES}) before the 413: a
     * response written while the client is still sending makes Tomcat close the connection with unread data, the client
     * gets a TCP reset and loses the 413 ("chunked transfer encoding, state: READING_LENGTH"; Tomcat swallows at most
     * 2 MB by itself). Above the cap the 413 still goes out and the connection closes.
     */
    private static void drain(HttpServletRequest request) throws IOException {
        InputStream in = request.getInputStream();
        byte[] buffer = new byte[64 * 1024];
        long read = 0;
        int n;
        while (read < DRAIN_LIMIT_BYTES && (n = in.read(buffer)) >= 0) {
            read += n;
        }
    }

    private PayloadTooLargeException tooLarge() {
        return new PayloadTooLargeException("error.certificate.import.too.large",
                messageService.getMessage("error.certificate.import.too.large"),
                Map.of("maxBytes", CertificateImportProperties.MAX_BODY_BYTES));
    }

    /** The request with the body already read (a chunked one), served from memory. */
    private static final class BufferedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        BufferedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream source = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return source.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("Blocking reads only");
                }

                @Override
                public int read() {
                    return source.read();
                }

                @Override
                public int read(byte[] target, int offset, int length) {
                    return source.read(target, offset, length);
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            String encoding = getCharacterEncoding();
            Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }
}
