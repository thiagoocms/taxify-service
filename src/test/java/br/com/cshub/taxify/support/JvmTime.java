package br.com.cshub.taxify.support;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Colunas que a aplicacao grava no fuso da JVM (LocalDateTime.now() da captura direta, auditoria JPA, validade do
 * certificado): o teste escreve o horario de Recife que quer ver no painel, no fuso da JVM em que roda (UTC no
 * container, -03 na maquina do desenvolvedor), para o resultado nao depender do fuso da maquina.
 */
public final class JvmTime {

    private static final ZoneId RECIFE = ZoneId.of("America/Recife");

    private JvmTime() {
    }

    public static LocalDateTime of(LocalDateTime recife) {
        return recife.atZone(RECIFE).withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
    }

    public static Timestamp timestamp(LocalDateTime recife) {
        return Timestamp.valueOf(of(recife));
    }
}
