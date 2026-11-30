package br.com.cshub.taxify.dto.signup;

/**
 * 201: cadastro criado. Com {@code verificationRequired=true} aguarda o clique no link enviado ao e-mail do ADMIN
 * (status PENDING_VERIFICATION); com {@code false} o teste já começou (status TRIAL) e o front vai direto ao login.
 */
public record SignupResponseDTO(String status, int verificationHours, boolean verificationRequired) {
}
