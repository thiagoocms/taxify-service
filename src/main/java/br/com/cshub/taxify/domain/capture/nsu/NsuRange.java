package br.com.cshub.taxify.domain.capture.nsu;

/**
 * The provider's available NSUs ({@code consultar-nsu}: {@code PrimeiroNsu}..{@code UltimoNsu}) and the arithmetic the
 * cursor needs on it (NSU-RN-07, 22, 24). The provider keeps 90 days, so the density is the range over 90.
 */
public record NsuRange(long first, long last) {

    /** The provider's window, in days ("apenas os documentos disponíveis na nuvem nos últimos 90 dias"). */
    public static final int WINDOW_DAYS = 90;

    public NsuRange {
        if (first < 0 || last < first) {
            throw new IllegalArgumentException("invalid NSU range");
        }
    }

    /** NSUs per day, {@code (last - first) / 90} rounded down (CT-NSU-13: 650,997 / 90 = 7,233). */
    public long density() {
        return (last - first) / WINDOW_DAYS;
    }

    /** NSU-RN-22 (4): the margin in NSUs - {@code density x marginDays}, at least {@code minimum}. */
    public long margin(int marginDays, long minimum) {
        return Math.max(minimum, density() * Math.max(0, marginDays));
    }

    /** NSU-RN-09 (a): the next NSU after the cursor already expired at the provider. */
    public boolean expiredAfter(long cursor) {
        return cursor + 1 < first;
    }

    /** The lag shown on the panel ({@code lagNsu}): what the provider has beyond the cursor, never negative. */
    public long lag(long cursor) {
        return Math.max(0, last - cursor);
    }

    /**
     * NSU-RN-24: the cursor is further behind than the days since the limit day (plus the margin) can explain - the
     * start-point search must run. Never true when the stream is up to date.
     */
    public boolean behind(long cursor, long daysSinceLimit, int marginDays) {
        if (density() == 0) {
            return false; // fewer than 90 NSUs in the provider's window: nothing to tell days apart
        }
        long allowed = density() * (Math.max(0, daysSinceLimit) + Math.max(0, marginDays));
        return last - cursor > allowed;
    }
}
