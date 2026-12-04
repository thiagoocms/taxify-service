package br.com.cshub.taxify.integration.efisco;

import br.com.cshub.taxify.integration.sefaz.A1Certificate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PE's e-Fisco as the browser uses it, mapped step by step on the accountant's own session:
 * <ol>
 *   <li>login: the public menu's form posted to efiscoi's {@code PRGerenciarLoginUsuario} with
 *       {@code evento=tratarLoginCertificado} - efiscoi asks for the ICP-Brasil certificate in the TLS handshake;</li>
 *   <li>the service "Extrato Contribuinte - CONTESTAÇÃO" ({@code cd_menu=190696});</li>
 *   <li>"Calculadas" in PDF: {@code evento=emitirRelatorioExtratoCalculadas} with {@code DtPeriodoFiscal=mm/aaaa}
 *       and {@code NuDocumentoIdentificacao} (the IE, masked);</li>
 *   <li>"Visualizar": {@code evento=exibirDocumento} with the {@code id_contexto_sessao} the success page carries -
 *       the PDF stays in the session between the two.</li>
 * </ol>
 * Every page's {@code frm_principal} goes back as the browser would send it. Nothing is evaded: a Cloudflare
 * challenge, a refused login or a page that isn't the expected one stops the run with the reason
 * ({@link EfiscoException}). One client = one session; not thread-safe.
 */
public final class EfiscoClient {

    static final String PUBLIC_MENU = "https://efisco.sefaz.pe.gov.br/sfi_com_sca/PRMontarMenuAcesso";
    static final String HOST = "https://efiscoi.sefaz.pe.gov.br";
    static final String LOGIN = HOST + "/sfi_com_sca/PRGerenciarLoginUsuario";
    static final String EXTRACT = HOST + "/sfi_trb_cmt/PREmitirExtratosContribuinte";
    static final String EXTRACT_MENU = "190696";
    static final String MEMORY = HOST + "/sfi_trb_cmt/PRConsultarNotaFiscalMemoria";
    static final String MEMORY_MENU = "190701";

    private static final Logger log = LoggerFactory.getLogger(EfiscoClient.class);
    private static final Charset PAGE_CHARSET = Charset.forName("ISO-8859-1");
    private static final Pattern CONTENT_CHARSET = Pattern.compile("charset\\s*=\\s*[\"']?([\\w-]+)", Pattern.CASE_INSENSITIVE);
    /** Each diagnostic log line carries at most this much HTML (CloudWatch events have a size limit). */
    private static final int LOG_CHUNK = 8000;
    /** A row of the memória list: {@code <INPUT type="radio" id="rdb_consulta" name="chave_primaria" value="...">}. */
    private static final Pattern MEMORY_ROW = Pattern.compile(
            "<input\\b[^>]*name=\"chave_primaria\"[^>]*value=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern FORM = Pattern.compile("<form[^>]*name=\"?frm_principal\"?[^>]*>(.*?)</form>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern INPUT = Pattern.compile("<input\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTR = Pattern.compile("(\\w[\\w-]*)\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>]+))");
    /** "Operação concluída com sucesso! TL.UTL.30-MP.1" - the message e-Fisco shows, before its code. */
    private static final Pattern MESSAGE = Pattern.compile("([^.!?<>]{4,300}[.!?])\\s*([A-Z]{2}\\.[A-Z]{3}\\.\\d+[-\\w.]*)");

    private final HttpClient http;
    private Map<String, String> form = Map.of();

    public EfiscoClient(A1Certificate certificate) throws GeneralSecurityException {
        this.http = HttpClient.newBuilder()
                .sslContext(certificate.sslContext())
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    /** Logs the certificate's holder in; afterwards the session reaches every company linked to them. */
    public void login() throws IOException, InterruptedException {
        Page menu = send(HttpRequest.newBuilder(URI.create(PUBLIC_MENU)).GET());
        form = menu.form();
        if (form.isEmpty()) {
            throw new EfiscoException(EfiscoException.Reason.PAGINA_INESPERADA, "O e-Fisco não mostrou a página de acesso.");
        }
        Map<String, String> fields = new LinkedHashMap<>(form);
        fields.put("evento", "tratarLoginCertificado");
        Page logged = post(LOGIN, fields);
        if (!logged.html().contains("btt_encerrarsessao")) {
            throw new EfiscoException(EfiscoException.Reason.LOGIN_RECUSADO,
                    "O e-Fisco não aceitou o login com o certificado" + logged.messageSuffix());
        }
        form = logged.form();
    }

    /**
     * The "Calculadas" extract of one IE and period, as PDF - or {@link Extract#none} with e-Fisco's message when
     * there is none (no notes calculated in the month, no debit, IE not linked to the accountant...).
     */
    public Extract calculatedExtract(String stateRegistration, String companyName, YearMonth period)
            throws IOException, InterruptedException {
        // the service, as the menu opens it
        Map<String, String> open = new LinkedHashMap<>(form);
        open.put("cd_menu", EXTRACT_MENU);
        open.put("evento", "");
        Page screen = post(EXTRACT, open);
        Map<String, String> fields = screen.form();
        if (!fields.containsKey("DtPeriodoFiscal")) {
            throw new EfiscoException(EfiscoException.Reason.PAGINA_INESPERADA,
                    "O e-Fisco não abriu a emissão de extrato" + screen.messageSuffix());
        }
        fields.put("DtPeriodoFiscal", String.format(Locale.ROOT, "%02d/%d", period.getMonthValue(), period.getYear()));
        fields.put("SqExtrato", "");
        fields.put("NuDocumentoIdentificacao", maskStateRegistration(stateRegistration));
        fields.put("NmRazaoSocial", companyName == null ? "" : companyName);
        fields.put("radio", "on");
        fields.put("evento", "emitirRelatorioExtratoCalculadas");
        Page result = post(EXTRACT, fields);
        form = result.form().isEmpty() ? form : result.form();
        if (!result.html().contains("btt_pmu_acao_1")) {
            // no document to show: e-Fisco explains why (no extract in the month, IE not linked...)
            return Extract.none(result.message());
        }

        Map<String, String> show = new LinkedHashMap<>(result.form());
        show.put("evento", "exibirDocumento");
        show.put("parametro_metodo_botao", "");
        HttpResponse<byte[]> pdf = postRaw(EXTRACT, show);
        String type = pdf.headers().firstValue("Content-Type").orElse("");
        byte[] body = pdf.body();
        if (!type.toLowerCase(Locale.ROOT).contains("pdf") && !(body.length > 4 && body[0] == '%' && body[1] == 'P')) {
            Page page = new Page(decode(pdf));
            checkChallenge(pdf.statusCode(), page.html());
            throw new EfiscoException(EfiscoException.Reason.PAGINA_INESPERADA,
                    "O e-Fisco não devolveu o PDF do extrato" + page.messageSuffix());
        }
        return Extract.of(body);
    }

    /**
     * e-Fisco's "Memória de Cálculo" of one note, by its recordNumber (the extract's "Registro" column): the service
     * ({@code cd_menu=190701}) and the filter with the recordNumber - one note, so e-Fisco answers with the detail itself.
     * {@code null} when e-Fisco has no memória for it (with its message in the exception-free result).
     */
    public MemoryPage calculationMemory(String recordNumber) throws IOException, InterruptedException {
        Map<String, String> open = new LinkedHashMap<>(form);
        open.put("cd_menu", MEMORY_MENU);
        open.put("evento", "");
        Page screen = post(MEMORY, open);
        Map<String, String> fields = screen.form();
        if (!fields.containsKey("NumeroRegistroNotaFiscal")) {
            throw new EfiscoException(EfiscoException.Reason.PAGINA_INESPERADA,
                    "O e-Fisco não abriu a consulta de memória de cálculo" + screen.messageSuffix());
        }
        fields.put("NumeroRegistroNotaFiscal", recordNumber);
        fields.put("NumeroNotaFiscal", "");
        fields.put("qt_registros_pagina", "20");
        fields.put("evento", "processarFiltroConsulta");
        Page result = post(MEMORY, fields);
        form = result.form().isEmpty() ? form : result.form();
        if (isMemoryDetail(result.html())) {
            return new MemoryPage(result.html(), null);
        }

        // the filter answers with the list ("Registro de Nota", "DH Geração Memória"...): one radio per memória;
        // "Detalhar" posts the form with the chosen radio - the newest memória when the note was calculated again
        String key = newestMemoryKey(result.html());
        if (key == null) {
            return new MemoryPage(null, result.message() == null ? "O e-Fisco não tem memória de cálculo para esse registro." : result.message());
        }
        Map<String, String> detailFields = new LinkedHashMap<>(result.form());
        detailFields.put("chave_primaria", key);
        detailFields.put("evento", "exibirDetalhamentoConsulta");
        Page detail = post(MEMORY, detailFields);
        form = detail.form().isEmpty() ? form : detail.form();
        if (!isMemoryDetail(detail.html())) {
            logDiagnostic("registro " + recordNumber + " - detalhamento (chave " + key + ")", detail.html());
            return new MemoryPage(null, detail.message() == null
                    ? "O e-Fisco listou a memória de cálculo, mas não abriu o detalhamento." : detail.message());
        }
        return new MemoryPage(detail.html(), null);
    }

    /** A CNPJ as the pages show it ("12.345.678/0001-95") or bare (14 digits not inside a longer number). */
    private static final Pattern CNPJ = Pattern.compile("(?<![\\d./-])(\\d{2}\\.?\\d{3}\\.?\\d{3}/?\\d{4}-?\\d{2})(?![\\d./-])");

    /**
     * "Empresas sob Responsabilidade" of the logged accountant (spec 2026-12-04, PES-RN-22; no captcha): the service is
     * opened as the menu does ({@code cd_menu}) and the CNPJs on the page are read, only digits. {@code path} and
     * {@code menu} come from the setting until the LEV-PE-3 maps the navigation (pagination included); the page is never
     * logged. A page without any CNPJ stops with {@link EfiscoException}.
     */
    public java.util.Set<String> responsibleCompanyDocuments(String path, String menu) throws IOException, InterruptedException {
        Map<String, String> open = new LinkedHashMap<>(form);
        open.put("cd_menu", menu);
        open.put("evento", "");
        Page page = post(HOST + path, open);
        form = page.form().isEmpty() ? form : page.form();
        java.util.Set<String> documents = new java.util.LinkedHashSet<>();
        Matcher matcher = CNPJ.matcher(page.html());
        while (matcher.find()) {
            documents.add(matcher.group(1).replaceAll("\\D", ""));
        }
        if (documents.isEmpty()) {
            throw new EfiscoException(EfiscoException.Reason.PAGINA_INESPERADA, "O e-Fisco não listou empresas sob responsabilidade.");
        }
        return documents;
    }

    /** The detail itself: items "Cálculo Mercadoria: ..." with the variables (accent written or as an entity). */
    private static boolean isMemoryDetail(String html) {
        return html.contains("lculo Mercadoria") || html.contains("ICMSAntecipadoItem[");
    }

    /** "12[[*]]6[[*]]585302508[[*]]2026-11-18 23:17:34.729[[*]]..." - the 4th part is when the memória was made. */
    static String newestMemoryKey(String html) {
        Matcher radio = MEMORY_ROW.matcher(html);
        String newest = null;
        String newestAt = null;
        while (radio.find()) {
            String key = Page.unescape(radio.group(1));
            String[] parts = key.split("\\[\\[\\*]]");
            String at = parts.length > 3 ? parts[3] : "";
            if (newest == null || at.compareTo(newestAt) > 0) {
                newest = key;
                newestAt = at;
            }
        }
        return newest;
    }

    /** The page as it came, in a few log lines, to map what e-Fisco answered when it wasn't the expected one. */
    private static void logDiagnostic(String what, String html) {
        String flat = html.replaceAll("\\s+", " ");
        int parts = Math.max(1, (flat.length() + LOG_CHUNK - 1) / LOG_CHUNK);
        for (int i = 0; i < parts; i++) {
            log.warn("e-Fisco diagnóstico [{}] parte {}/{}: {}", what, i + 1, parts,
                    flat.substring(i * LOG_CHUNK, Math.min(flat.length(), (i + 1) * LOG_CHUNK)));
        }
    }

    /** The memória page, or why there is none. */
    public record MemoryPage(String html, String message) {
        public boolean found() {
            return html != null;
        }
    }

    /** "039469751" → "0394697-51" (the 9-digit PE IE as the screen takes it); other layouts go as they are. */
    static String maskStateRegistration(String value) {
        String digits = value == null ? "" : value.replaceAll("\\D", "");
        return digits.length() == 9 ? digits.substring(0, 7) + "-" + digits.substring(7) : digits;
    }

    // ---------------------------------------------------------------- http

    private Page post(String url, Map<String, String> fields) throws IOException, InterruptedException {
        HttpResponse<byte[]> response = postRaw(url, fields);
        Page page = new Page(decode(response));
        checkChallenge(response.statusCode(), page.html());
        if (response.statusCode() >= 400) {
            throw new EfiscoException(EfiscoException.Reason.ERRO_HTTP, "O e-Fisco respondeu HTTP " + response.statusCode() + ".");
        }
        return page;
    }

    private HttpResponse<byte[]> postRaw(String url, Map<String, String> fields) throws IOException, InterruptedException {
        StringJoiner body = new StringJoiner("&");
        fields.forEach((name, value) -> body.add(URLEncoder.encode(name, PAGE_CHARSET) + "=" + URLEncoder.encode(value, PAGE_CHARSET)));
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(90))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.US_ASCII));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private Page send(HttpRequest.Builder request) throws IOException, InterruptedException {
        HttpResponse<byte[]> response = http.send(request.timeout(Duration.ofSeconds(60)).build(), HttpResponse.BodyHandlers.ofByteArray());
        Page page = new Page(decode(response));
        checkChallenge(response.statusCode(), page.html());
        if (response.statusCode() >= 400) {
            throw new EfiscoException(EfiscoException.Reason.ERRO_HTTP, "O e-Fisco respondeu HTTP " + response.statusCode() + ".");
        }
        return page;
    }

    /** The page text in the charset e-Fisco declares (header, then the page's meta), ISO-8859-1 otherwise. */
    static String decode(HttpResponse<byte[]> response) {
        byte[] body = response.body();
        String declared = response.headers().firstValue("Content-Type").map(EfiscoClient::charsetOf).orElse(null);
        if (declared == null) {
            String head = new String(body, 0, Math.min(body.length, 4096), StandardCharsets.US_ASCII);
            declared = charsetOf(head.replaceAll("(?is).*?(<meta[^>]*charset[^>]*>).*", "$1"));
        }
        try {
            return new String(body, declared == null ? PAGE_CHARSET : Charset.forName(declared));
        } catch (IllegalArgumentException e) {
            return new String(body, PAGE_CHARSET);
        }
    }

    private static String charsetOf(String text) {
        Matcher matcher = CONTENT_CHARSET.matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }

    /**
     * A Cloudflare challenge (the interstitial, not the passive script every page carries): the run stops here -
     * it is never solved or worked around.
     */
    static void checkChallenge(int status, String html) {
        boolean interstitial = html.contains("cf-chl") || html.contains("Just a moment") || html.contains("cf_chl_opt")
                || html.contains("Attention Required! | Cloudflare");
        if (interstitial || status == 403 || status == 429 || status == 503) {
            throw new EfiscoException(EfiscoException.Reason.BLOQUEADO,
                    "O e-Fisco (Cloudflare) pediu uma verificação de navegador ou recusou o acesso (HTTP " + status
                            + "). A rotina parou; tente mais tarde ou importe o PDF à mão.");
        }
    }

    // ---------------------------------------------------------------- pages

    /** A page of e-Fisco: its {@code frm_principal} as the browser would post it, and its message. */
    record Page(String html) {

        /** Hidden and text inputs, the checked radios and checkboxes - buttons are never part of a form post. */
        Map<String, String> form() {
            Matcher formMatcher = FORM.matcher(html);
            String scope = formMatcher.find() ? formMatcher.group(1) : html;
            Map<String, String> fields = new LinkedHashMap<>();
            Matcher input = INPUT.matcher(scope);
            while (input.find()) {
                Map<String, String> attrs = attributes(input.group());
                String name = attrs.get("name");
                String type = attrs.getOrDefault("type", "text").toLowerCase(Locale.ROOT);
                if (name == null || type.equals("button") || type.equals("submit") || type.equals("file") || type.equals("image")
                        || type.equals("reset")) {
                    continue;
                }
                if ((type.equals("radio") || type.equals("checkbox")) && !attrs.containsKey("checked")) {
                    continue;
                }
                fields.putIfAbsent(name, unescape(attrs.getOrDefault("value", type.equals("checkbox") || type.equals("radio") ? "on" : "")));
            }
            return fields;
        }

        String message() {
            String text = html.replaceAll("(?is)<script.*?</script>|<style.*?</style>", " ").replaceAll("<[^>]+>", " ")
                    .replaceAll("&nbsp;", " ").replaceAll("\\s+", " ");
            Matcher matcher = MESSAGE.matcher(text);
            return matcher.find() ? unescape(matcher.group(1).strip()) : null;
        }

        String messageSuffix() {
            String message = message();
            return message == null ? "." : ": " + message;
        }

        private static Map<String, String> attributes(String tag) {
            Map<String, String> attrs = new LinkedHashMap<>();
            Matcher matcher = ATTR.matcher(tag);
            while (matcher.find()) {
                String value = matcher.group(3) != null ? matcher.group(3) : matcher.group(4) != null ? matcher.group(4) : matcher.group(5);
                attrs.put(matcher.group(1).toLowerCase(Locale.ROOT), value);
            }
            // a bare attribute ("checked", "disabled") has no "=": still present
            if (tag.matches("(?is).*\\schecked(\\s|>|/).*")) {
                attrs.putIfAbsent("checked", "checked");
            }
            return attrs;
        }

        static String unescape(String value) {
            return value.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">");
        }
    }

    /** The PDF of the extract, or why there is none. */
    public record Extract(byte[] pdf, String message) {

        static Extract of(byte[] pdf) {
            return new Extract(pdf, null);
        }

        static Extract none(String message) {
            return new Extract(null, message);
        }

        public boolean found() {
            return pdf != null;
        }
    }
}
