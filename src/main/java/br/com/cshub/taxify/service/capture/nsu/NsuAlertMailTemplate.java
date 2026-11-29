package br.com.cshub.taxify.service.capture.nsu;

import br.com.cshub.taxify.integration.mail.MailMessage;

import java.util.List;

/**
 * N2-RN-41: the alert e-mails of the NSU health - plain text, pure (no I/O). Each line carries the name of the firm, the
 * health, the reason codes and counts. <b>Never</b> a CNPJ, an access key, a value, a company name or the SIEG key: the
 * input ({@link Line}) has no place for them. The firm's name is cut at {@value #FIRM_NAME_MAX} characters.
 */
public final class NsuAlertMailTemplate {

    static final int FIRM_NAME_MAX = 60;
    static final String CONSOLE_PATH = "/plataforma/captura-nsu";

    private NsuAlertMailTemplate() {
    }

    /** One firm's stream: its name, health level, reason codes and counts. */
    public record Line(String firmName, String health, List<String> reasons, int consecutiveFailures, Long lagNsu,
                       int readFailuresOpen) {
    }

    /** The immediate warning: the stream of one firm became {@code CRITICAL} for these reasons. */
    public static MailMessage critical(List<String> to, Line line, String publicUrl) {
        StringBuilder body = new StringBuilder();
        body.append("A captura do SIEG por NSU de um escritório ficou CRÍTICA.\n\n");
        body.append("- ").append(describe(line)).append("\n\n");
        body.append("Veja no console do Taxify: ").append(stripSlash(publicUrl)).append(CONSOLE_PATH).append("\n\n");
        body.append("Taxify - CS Hub\n");
        return new MailMessage(to, "Taxify: captura SIEG por NSU crítica em um escritório", body.toString());
    }

    /** The daily digest: the streams that are {@code CRITICAL} or {@code ATTENTION} (worst first, as given). */
    public static MailMessage digest(List<String> to, List<Line> lines, String publicUrl) {
        StringBuilder body = new StringBuilder();
        body.append("Resumo diário da captura do SIEG por NSU: ").append(lines.size()).append(" escritório(s) com problema.\n\n");
        for (Line line : lines) {
            body.append("- ").append(describe(line)).append('\n');
        }
        body.append("\nVeja no console do Taxify: ").append(stripSlash(publicUrl)).append(CONSOLE_PATH).append("\n\n");
        body.append("Taxify - CS Hub\n");
        return new MailMessage(to, "Taxify: " + lines.size() + " escritório(s) com problema na captura SIEG por NSU", body.toString());
    }

    private static String describe(Line line) {
        StringBuilder text = new StringBuilder(name(line.firmName())).append(": ").append(line.health());
        if (!line.reasons().isEmpty()) {
            text.append(" (").append(String.join(", ", line.reasons())).append(')');
        }
        text.append("; falhas seguidas: ").append(line.consecutiveFailures());
        text.append("; atraso em NSUs: ").append(line.lagNsu() == null ? "-" : line.lagNsu());
        text.append("; erros de leitura abertos: ").append(line.readFailuresOpen());
        return text.toString();
    }

    private static String name(String firmName) {
        String name = firmName == null ? "" : firmName.strip().replaceAll("[\\r\\n]+", " ");
        return name.length() > FIRM_NAME_MAX ? name.substring(0, FIRM_NAME_MAX) : name;
    }

    private static String stripSlash(String url) {
        String value = url == null ? "" : url.strip();
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
