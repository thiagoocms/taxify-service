package br.com.cshub.taxify.enumerated;

/**
 * Avisos do fim do teste por e-mail (F1-RN-16): 3 dias antes, 1 dia antes e no último dia; e, no dia seguinte ao fim,
 * TRIAL_EXPIRED se o escritório continua em somente leitura pelo teste vencido (spec 2026-11-29, CC-RN-05).
 */
public enum FirmNotificationType {
    TRIAL_D3(3),
    TRIAL_D1(1),
    TRIAL_D0(0),
    TRIAL_EXPIRED(-1);

    private final int daysBefore;

    FirmNotificationType(int daysBefore) {
        this.daysBefore = daysBefore;
    }

    /** Dias entre o aviso e o {@code trial_ends_on}: negativo = depois do fim. */
    public int daysBefore() {
        return daysBefore;
    }

    /** O aviso depois do fim do teste: só para o escritório bloqueado pelo teste vencido. */
    public boolean afterTheEnd() {
        return daysBefore < 0;
    }
}
