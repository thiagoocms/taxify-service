package br.com.cshub.taxify.service.manualrectification;

import br.com.cshub.taxify.domain.manualrectification.ManualRectificationState;

import java.util.UUID;

/**
 * What the assembly of a rectified version asks of the manual side of a note (MR-RN-10, 14, 15, 30): the lock of the note,
 * the state read after it and the fingerprint of the version assembled. {@link #NONE} is a world without the feature - the
 * assembly then behaves exactly as it did before it.
 */
public interface ManualRectificationStore {

    ManualRectificationStore NONE = new ManualRectificationStore() {
        @Override
        public void lock(UUID documentId) {
        }

        @Override
        public ManualRectificationState load(UUID documentId) {
            return ManualRectificationState.none();
        }

        @Override
        public void recordFingerprint(UUID documentId, String fingerprint) {
        }
    };

    /** Locks the row of the note until the end of the transaction (before any other read of the note). */
    void lock(UUID documentId);

    /** The state of the note, read under the lock; {@link ManualRectificationState#none()} when it never had a manual correction. */
    ManualRectificationState load(UUID documentId);

    /** Stores the fingerprint of the corrections of the version just assembled (no-op for a note without manual state). */
    void recordFingerprint(UUID documentId, String fingerprint);
}
