package br.com.cshub.taxify.dto.obligation;

import br.com.cshub.taxify.enumerated.ObligationSettingMode;

/**
 * A firm's setting for a company and an obligation (FM-RN-03): {@code ALWAYS}, {@code NEVER} or - on the PUT - {@code null}
 * to remove the setting that starts at {@code fromCompetence} ({@code AAAA-MM}).
 */
public record ObligationSettingDTO(String obligationCode, ObligationSettingMode mode, String fromCompetence) {
}
