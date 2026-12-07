package br.com.cshub.taxify.service.dominioexport;

import java.util.concurrent.Semaphore;

/**
 * The exports one instance builds at once (DOM-RN-23): a local semaphore, no queue - the next one is refused (429) -
 * and no state shared between instances. {@code 0} slots refuse every export (the emergency switch).
 */
public final class ExportSlots {

    private final int total;
    private final Semaphore semaphore;

    public ExportSlots(int total) {
        this.total = Math.max(0, total);
        this.semaphore = new Semaphore(this.total);
    }

    /** @return false when every slot is taken */
    public boolean tryAcquire() {
        return semaphore.tryAcquire();
    }

    public void release() {
        semaphore.release();
    }

    public int inUse() {
        return total - semaphore.availablePermits();
    }
}
