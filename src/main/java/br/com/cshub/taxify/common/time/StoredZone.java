package br.com.cshub.taxify.common.time;

/**
 * The zone a {@code LocalDateTime} is stored in, so the API can show it in the zone of the user (Recife, UTC-3).
 */
public enum StoredZone {

    /** Written by the JVM clock ({@code LocalDateTime.now()}, JPA auditing): the container runs in UTC. */
    UTC,

    /** Written by the injected Recife {@code Clock}. */
    RECIFE,

    /**
     * Not an instant of ours: the local time printed in the fiscal document or by the provider (issue date, event
     * date). It keeps the zone of the note and goes out unchanged, without offset.
     */
    SOURCE
}
