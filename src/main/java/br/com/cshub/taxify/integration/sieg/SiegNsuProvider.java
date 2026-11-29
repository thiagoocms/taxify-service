package br.com.cshub.taxify.integration.sieg;

import br.com.cshub.taxify.domain.capture.nsu.NsuRange;
import br.com.cshub.taxify.domain.fiscaldocument.ProviderKey;
import br.com.cshub.taxify.enumerated.CaptureStreamCode;
import br.com.cshub.taxify.service.capture.nsu.CursorCaptureProvider;
import br.com.cshub.taxify.service.capture.nsu.CursorProviderException;
import feign.FeignException;
import feign.Request;
import feign.Response;
import feign.RetryableException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The SIEG NSU mode as a {@link CursorCaptureProvider} (B-NSU-02). Reads the ZIPs in memory (no temporary file,
 * NSU-RN-36) and never logs: the caller logs the code only. Status: 401/403 = {@code PROVIDER_AUTH_FAILED}, 429 =
 * {@code RATE_LIMITED}, 404 of one NSU = no document, other 4xx and a ZIP that does not open =
 * {@code PROVIDER_BAD_RESPONSE}, 5xx/timeout/connection = {@code PROVIDER_UNAVAILABLE}. The range envelope with
 * {@code IsSuccess = false} or {@code IsFailure = true} is classified by its {@code StatusCode}; its
 * {@code ErrorMessage} is never read (NSU-RN-07, CA-NSU-17).
 */
@Component
public class SiegNsuProvider implements CursorCaptureProvider {

    /** One XML never gets near this; a bigger entry is skipped (zip bomb guard, like the upload). */
    static final int MAX_XML_BYTES = 20 * 1024 * 1024;

    private final SiegNsuFeignClient client;
    private final ObjectMapper objectMapper;

    public SiegNsuProvider(SiegNsuFeignClient client, ObjectMapper objectMapper) {
        this.client = client;
        this.objectMapper = objectMapper;
    }

    @Override
    public String providerKey() {
        return ProviderKey.SIEG.value();
    }

    @Override
    public NsuRange range(String credential) {
        return parseRange(call(() -> client.range(credential), false));
    }

    @Override
    public NsuRange range(String credential, Duration timeout) {
        long millis = Math.max(1, timeout.toMillis());
        Request.Options options = new Request.Options(millis, TimeUnit.MILLISECONDS, millis, TimeUnit.MILLISECONDS, true);
        return parseRange(call(() -> client.range(credential, options), false));
    }

    private NsuRange parseRange(byte[] body) {
        SiegNsuFeignClient.RangeResponse response;
        try {
            response = objectMapper.readValue(body, SiegNsuFeignClient.RangeResponse.class);
        } catch (RuntimeException e) {
            throw new CursorProviderException(CaptureStreamCode.PROVIDER_BAD_RESPONSE, null);
        }
        if (response == null || !response.success() || response.failure()) {
            throw new CursorProviderException(classify(response == null ? null : response.statusCode()),
                    response == null ? null : response.statusCode());
        }
        SiegNsuFeignClient.RangeData data = response.data();
        if (data == null || data.first() == null || data.last() == null || data.first() < 0 || data.last() < data.first()) {
            throw new CursorProviderException(CaptureStreamCode.PROVIDER_BAD_RESPONSE, null);
        }
        return new NsuRange(data.first(), data.last());
    }

    @Override
    public List<byte[]> batch(String credential, List<Long> numbers) {
        byte[] body = call(() -> client.batch(credential, new SiegNsuFeignClient.BatchRequest(List.copyOf(numbers))), true);
        return xmls(body, true);
    }

    @Override
    public Optional<byte[]> single(String credential, long number) {
        byte[] body = call(() -> client.single(credential, new SiegNsuFeignClient.SingleRequest(number)), true);
        List<byte[]> xmls = xmls(body, false);
        return xmls.isEmpty() ? Optional.empty() : Optional.of(xmls.getFirst());
    }

    /** The body of a 2xx answer; 404 (when {@code notFoundIsEmpty}) = an empty body. */
    private byte[] call(java.util.function.Supplier<Response> request, boolean notFoundIsEmpty) {
        try (Response response = request.get()) {
            int status = response.status();
            if (status == 404 && notFoundIsEmpty) {
                return new byte[0];
            }
            if (status >= 400) {
                throw new CursorProviderException(classify(status), status);
            }
            return read(response);
        } catch (RetryableException e) {
            throw new CursorProviderException(CaptureStreamCode.PROVIDER_UNAVAILABLE, null);
        } catch (FeignException e) {
            throw new CursorProviderException(e.status() > 0 ? classify(e.status()) : CaptureStreamCode.PROVIDER_UNAVAILABLE,
                    e.status() > 0 ? e.status() : null);
        }
    }

    private static byte[] read(Response response) {
        if (response.body() == null) {
            return new byte[0];
        }
        try (InputStream in = response.body().asInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new CursorProviderException(CaptureStreamCode.PROVIDER_UNAVAILABLE, null);
        }
    }

    static CaptureStreamCode classify(Integer status) {
        if (status == null) {
            return CaptureStreamCode.PROVIDER_BAD_RESPONSE;
        }
        if (status == 401 || status == 403) {
            return CaptureStreamCode.PROVIDER_AUTH_FAILED;
        }
        if (status == 429) {
            return CaptureStreamCode.RATE_LIMITED;
        }
        if (status >= 500) {
            return CaptureStreamCode.PROVIDER_UNAVAILABLE;
        }
        return CaptureStreamCode.PROVIDER_BAD_RESPONSE;
    }

    /**
     * The XMLs of a ZIP, in memory. A body that is not a ZIP: an XML on its own is that XML; anything else (the JSON
     * of "nothing found") is no document. A ZIP that does not open is {@code PROVIDER_BAD_RESPONSE} for a batch and no
     * document for a single NSU (it is asked again, NSU-RN-10).
     */
    static List<byte[]> xmls(byte[] body, boolean strict) {
        List<byte[]> xmls = new ArrayList<>();
        if (body == null || body.length == 0) {
            return xmls;
        }
        if (body.length < 2 || body[0] != 'P' || body[1] != 'K') {
            if (startsLikeXml(body)) {
                xmls.add(body);
            }
            return xmls;
        }
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(body))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                byte[] xml = readLimited(zip);
                if (xml != null && startsLikeXml(xml)) {
                    xmls.add(xml);
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            if (strict) {
                throw new CursorProviderException(CaptureStreamCode.PROVIDER_BAD_RESPONSE, null);
            }
            return List.of();
        }
        return xmls;
    }

    private static boolean startsLikeXml(byte[] content) {
        for (byte b : content) {
            if (b == ' ' || b == '\n' || b == '\r' || b == '\t' || b == (byte) 0xEF || b == (byte) 0xBB || b == (byte) 0xBF) {
                continue;
            }
            return b == '<';
        }
        return false;
    }

    private static byte[] readLimited(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = in.read(chunk)) != -1) {
            if (buffer.size() + read > MAX_XML_BYTES) {
                while (in.read(chunk) != -1) {
                    // drained without keeping it
                }
                return null;
            }
            buffer.write(chunk, 0, read);
        }
        return buffer.toByteArray();
    }
}
