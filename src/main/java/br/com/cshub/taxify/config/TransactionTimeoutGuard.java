package br.com.cshub.taxify.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;

/**
 * The guarantee under the capture panel's day counters (spec 2026-11-30, CMP-RN-12). The counters find the companies written
 * since their last build by the notes' {@code last_modified_date}, which Spring Data stamps when the note is <b>saved</b>, not
 * when the transaction commits. A note saved at T0 and committed after T0 + margin would never be seen by the incremental
 * build, and the panel would count it a note short until the nightly rebuild.
 *
 * <p>So, with the counters on, every transaction of the application ends - commits, or is rolled back at its next statement or at
 * the commit - within {@code completeness-counters-tx-timeout-seconds} (default 20 min), and the margin
 * ({@code completeness-counters-margin-minutes}, default 30 min) must be larger than that: otherwise the application refuses to
 * start. One transaction a note is written in cannot outlive the margin, whichever path wrote it (the SIEG period and NSU
 * captures, the SEFAZ and ADN distributions, the uploads, the manual syncs, the reviews and rectifications). With the counters
 * off nothing changes: the default timeout stays as the framework has it (none).
 */
@Component
public class TransactionTimeoutGuard {

    private static final Logger log = LoggerFactory.getLogger(TransactionTimeoutGuard.class);

    private final CapturePanelProperties properties;
    private final PlatformTransactionManager transactionManager;

    @Autowired
    public TransactionTimeoutGuard(CapturePanelProperties properties, PlatformTransactionManager transactionManager) {
        this.properties = properties;
        this.transactionManager = transactionManager;
    }

    @PostConstruct
    void apply() {
        if (!properties.isCompletenessCountersEnabled()) {
            return;
        }
        int timeout = properties.getCompletenessCountersTxTimeoutSeconds();
        if (timeout <= 0 || timeout >= properties.getCompletenessCountersMarginMinutes() * 60L) {
            throw new IllegalStateException("capture panel day counters need a transaction timeout (seconds) smaller than their margin:"
                    + " timeout=" + timeout + " marginMinutes=" + properties.getCompletenessCountersMarginMinutes());
        }
        if (transactionManager instanceof AbstractPlatformTransactionManager manager) {
            manager.setDefaultTimeout(timeout);
            log.info("capture.counts.tx.timeout seconds={} marginMinutes={}", timeout, properties.getCompletenessCountersMarginMinutes());
        }
    }
}
