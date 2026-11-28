package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.domain.capture.nsu.NsuRange;
import br.com.cshub.taxify.enumerated.CaptureStreamCode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A SIEG of the tests (Q-NSU-1 in memory): the documents by NSU, the range, and the same answers the real one gives -
 * a batch with one XML per NSU found (in no order), a single NSU or nothing. Never calls the network.
 */
public class FakeCursorProvider implements CursorCaptureProvider {

    public final Map<Long, byte[]> documents = new ConcurrentHashMap<>();
    /** NSUs a batch leaves out (the ZIP of the lot is short) - a single call still finds them unless also in {@link #gone}. */
    public final Set<Long> shortInBatch = ConcurrentHashMap.newKeySet();
    /** NSUs nobody returns. */
    public final Set<Long> gone = ConcurrentHashMap.newKeySet();
    public final AtomicInteger rangeCalls = new AtomicInteger();
    public final AtomicInteger batchCalls = new AtomicInteger();
    public final AtomicInteger singleCalls = new AtomicInteger();
    /** The next calls answered with 429. */
    public final AtomicInteger rateLimitedCalls = new AtomicInteger();
    /** Every call fails with this code while set (the SIEG down). */
    public volatile CaptureStreamCode failing;
    /** A pause in every range call (two cycles at the same time). */
    public volatile long rangeDelayMillis = 0;
    public volatile long first = 1;
    public volatile long last = 0;

    public void reset() {
        documents.clear();
        shortInBatch.clear();
        gone.clear();
        rangeCalls.set(0);
        batchCalls.set(0);
        singleCalls.set(0);
        rateLimitedCalls.set(0);
        rangeDelayMillis = 0;
        failing = null;
        first = 1;
        last = 0;
    }

    @Override
    public String providerKey() {
        return "SIEG";
    }

    @Override
    public NsuRange range(String credential) {
        rangeCalls.incrementAndGet();
        limited();
        if (rangeDelayMillis > 0) {
            try {
                Thread.sleep(rangeDelayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return new NsuRange(first, last);
    }

    @Override
    public List<byte[]> batch(String credential, List<Long> numbers) {
        batchCalls.incrementAndGet();
        limited();
        List<byte[]> xmls = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (Long nsu : numbers) {
            byte[] xml = documents.get(nsu);
            if (xml != null && !gone.contains(nsu) && !shortInBatch.contains(nsu) && seen.add(nsu)) {
                xmls.add(xml);
            }
        }
        java.util.Collections.reverse(xmls);
        return xmls;
    }

    @Override
    public Optional<byte[]> single(String credential, long number) {
        singleCalls.incrementAndGet();
        limited();
        return gone.contains(number) ? Optional.empty() : Optional.ofNullable(documents.get(number));
    }

    private void limited() {
        if (failing != null) {
            throw new CursorProviderException(failing, 503);
        }
        if (rateLimitedCalls.get() > 0 && rateLimitedCalls.getAndDecrement() > 0) {
            throw new CursorProviderException(CaptureStreamCode.RATE_LIMITED, 429);
        }
    }
}
