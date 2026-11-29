package br.com.cshub.taxify.service.capture;

import java.util.UUID;

/**
 * N2-RN-07 (C3): the period mode's event sweep stored {@code count} new events of the firm whose {@code dhEvento} is more
 * than 24 h old - events the NSU should already have brought. Only counts; never fails the sweep.
 */
public interface PeriodEventsListener {

    void oldEventsFound(UUID firmId, int count);
}
