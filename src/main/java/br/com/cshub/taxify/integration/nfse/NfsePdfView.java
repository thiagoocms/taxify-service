package br.com.cshub.taxify.integration.nfse;

import br.com.cshub.taxify.common.DocumentMask;
import br.com.cshub.taxify.common.time.DisplayTime;
import br.com.cshub.taxify.integration.fiscalxml.FiscalXmlDomParser;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

import static br.com.cshub.taxify.integration.nfse.NfseXml.child;
import static br.com.cshub.taxify.integration.nfse.NfseXml.decimal;
import static br.com.cshub.taxify.integration.nfse.NfseXml.first;
import static br.com.cshub.taxify.integration.nfse.NfseXml.text;

/**
 * What the PDF of an NFS-e shows (spec 2026-12-30, NP-RN-01 to 13), read again from the stored XML for viewing only: each
 * field comes from one tag of the layout and a missing or empty tag leaves the field out - never a "0,00", never a value
 * the XML does not carry. Both layouts the Taxify reads: NACIONAL ({@code infNFSe}/{@code infDPS}) and ABRASF 1.x/2.x
 * ({@code InfNfse}). Phone and e-mail of the parties are never read (LGPD: minimization). Pure: no I/O, the XML or any
 * piece of it never goes to a log.
 */
public record NfsePdfView(String layout, String number, boolean canceled, String title, String notice, List<Block> blocks) {

    /** Texts longer than this are cut in the view (NP-RN-10). */
    static final int MAX_TEXT = 20_000;
    static final String CUT_NOTICE = "(texto cortado na visualização; veja o XML)";

    public static final String NATIONAL_TITLE = "NFS-e — visualização (padrão nacional)";
    public static final String NATIONAL_NOTICE = "Visualização gerada pelo Taxify a partir do XML da NFS-e. Não substitui a NFS-e; "
            + "a validade se confere no Portal Nacional da NFS-e.";
    public static final String ABRASF_TITLE = "NFS-e — documento auxiliar";
    public static final String ABRASF_NOTICE = "Documento auxiliar gerado pelo Taxify — não substitui a NFS-e.";

    private static final Locale PT_BR = Locale.of("pt", "BR");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM/yyyy");

    /** A titled group of fields; a block with no field is never created. */
    public record Block(String title, List<Field> fields) {
    }

    /** {@code longText}: a free text that takes the whole width and may run over several pages. */
    public record Field(String label, String value, boolean longText) {
    }

    /** The same view with the note marked as canceled (the database knows a cancellation the XML of a national note never carries). */
    public NfsePdfView withCanceled(boolean value) {
        return new NfsePdfView(layout, number, value, title, notice, blocks);
    }

    /** Empty when the XML is not an NFS-e of either layout (the caller answers 422). */
    public static Optional<NfsePdfView> read(byte[] xml) {
        Document doc;
        try {
            doc = FiscalXmlDomParser.parse(xml);
        } catch (Exception e) {
            return Optional.empty();
        }
        Element root = doc.getDocumentElement();
        Element national = first(root, "infNFSe");
        if (national != null) {
            return nationalView(national);
        }
        Element abrasf = first(root, "InfNfse");
        if (abrasf != null) {
            boolean canceled = first(root, "NfseCancelamento") != null || first(root, "CancelamentoNfse") != null;
            return abrasfView(abrasf, canceled);
        }
        return Optional.empty();
    }

    // ---------------------------------------------------------------- nacional

    private static Optional<NfsePdfView> nationalView(Element inf) {
        String key = digits(inf.getAttribute("Id"));
        Element dps = first(inf, "infDPS");
        if (key.isEmpty() || dps == null) {
            return Optional.empty();
        }
        Element emit = child(inf, "emit");
        Element prest = child(dps, "prest");
        Element issuer = emit != null ? emit : prest;
        Element toma = child(dps, "toma");
        Element interm = child(dps, "interm");
        Element serv = child(dps, "serv");
        Element cServ = first(serv, "cServ");
        Element nfseValues = child(inf, "valores");
        Element dpsValues = child(dps, "valores");
        Element trib = first(dpsValues, "trib");
        Element tribMun = first(trib, "tribMun");
        Element tribFed = first(trib, "tribFed");
        Element pisCofins = first(tribFed, "piscofins");

        List<Block> blocks = new ArrayList<>();
        add(blocks, "Identificação", fields(
                field("Chave de acesso", groupsOfFour(key)),
                field("Número da NFS-e", text(inf, "nNFSe")),
                field("Número da DPS", text(dps, "nDPS")),
                field("Série da DPS", text(dps, "serie")),
                field("Emissão (horário de Recife)", dateTime(text(dps, "dhEmi"))),
                field("Competência", competence(text(dps, "dCompet"))),
                field("Município emissor (código IBGE)", text(dps, "cLocEmi")),
                field("Município de incidência (código IBGE)", text(inf, "cLocIncid"))));
        add(blocks, "Prestador", partyFields(issuer, nationalAddress(issuer), true));
        add(blocks, "Tomador", partyFields(toma, nationalAddress(toma), true));
        if (interm != null) {
            add(blocks, "Intermediário", partyFields(interm, null, false));
        }
        add(blocks, "Serviço", fields(
                field("Código de tributação nacional", text(cServ, "cTribNac")),
                field("Código de tributação municipal", text(cServ, "cTribMun")),
                longField("Descrição do serviço", text(cServ, "xDescServ"))));
        add(blocks, "Valores", fields(
                field("Valor do serviço", money(text(first(dpsValues, "vServPrest"), "vServ"))),
                field("Deduções/reduções", money(text(first(dpsValues, "vDedRed"), "vDR"))),
                field("Base de cálculo", money(text(nfseValues, "vBC"))),
                field("Alíquota aplicada (%)", rate(firstText(text(nfseValues, "pAliqAplic"), text(tribMun, "pAliq")))),
                field("ISS", money(text(nfseValues, "vISSQN"))),
                field("Retenção do ISS", issRetention(text(tribMun, "tpRetISSQN"))),
                field("IRRF retido", money(text(tribFed, "vRetIRRF"))),
                field("CSLL retida", money(text(tribFed, "vRetCSLL"))),
                field("CP/INSS retido", money(text(tribFed, "vRetCP"))),
                field("PIS", money(text(pisCofins, "vPis"))),
                field("COFINS", money(text(pisCofins, "vCofins"))),
                field("Retenção de PIS/COFINS", pisCofinsRetention(text(pisCofins, "tpRetPisCofins"))),
                field("Valor líquido", money(text(nfseValues, "vLiq")))));
        add(blocks, "Informações complementares", fields(longField("Informações complementares", text(dps, "xInfComp"))));
        return Optional.of(new NfsePdfView(NfseXml.NACIONAL, text(inf, "nNFSe"), false, NATIONAL_TITLE, NATIONAL_NOTICE,
                List.copyOf(blocks)));
    }

    /** Name, document and, for the provider and the taker, the municipal registration and the address. */
    private static List<Field> partyFields(Element party, String address, boolean withRegistration) {
        if (party == null) {
            return List.of();
        }
        return fields(
                field("Nome", text(party, "xNome")),
                field("CNPJ/CPF", DocumentMask.forPrint(firstText(text(party, "CNPJ"), text(party, "CPF")))),
                withRegistration ? field("Inscrição municipal", text(party, "IM")) : null,
                field("Endereço", address));
    }

    /** {@code enderNac} of the issuer or {@code end} of the DPS parties: street, number, complement, district, city, state, ZIP. */
    private static String nationalAddress(Element party) {
        Element address = firstElement(child(party, "enderNac"), child(party, "end"));
        if (address == null) {
            return null;
        }
        String city = text(address, "cMun");
        String state = text(address, "UF");
        return join(text(address, "xLgr"), text(address, "nro"), text(address, "xCpl"), text(address, "xBairro"),
                city == null ? null : "município IBGE " + city + (state == null ? "" : "/" + state),
                city == null ? state : null, zip(text(address, "CEP")));
    }

    private static String issRetention(String code) {
        if (code == null) {
            return null;
        }
        return switch (code) {
            case "1" -> "Não retido (1)";
            case "2", "3" -> "Retido (" + code + ")";
            default -> "Código " + code;
        };
    }

    private static String pisCofinsRetention(String code) {
        if (code == null) {
            return null;
        }
        return switch (code) {
            case "1" -> "Retido (1)";
            case "2" -> "Não retido (2)";
            default -> "Código " + code;
        };
    }

    // ---------------------------------------------------------------- ABRASF

    private static Optional<NfsePdfView> abrasfView(Element inf, boolean canceled) {
        String number = NfseXml.blankToNull(directText(inf, "Numero"));
        if (number == null) {
            number = text(inf, "Numero");
        }
        if (number == null) {
            return Optional.empty();
        }
        Element provider = firstElement(first(inf, "PrestadorServico"), first(inf, "Prestador"));
        Element taker = firstElement(first(inf, "TomadorServico"), first(inf, "Tomador"));
        Element service = first(inf, "Servico");
        Element values = first(service, "Valores");
        Element valuesNfse = first(inf, "ValoresNfse");

        List<Block> blocks = new ArrayList<>();
        add(blocks, "Identificação", fields(
                field("Número", number),
                field("Código de verificação", text(inf, "CodigoVerificacao")),
                field("Emissão", dateTime(text(inf, "DataEmissao"))),
                field("Competência", competence(text(inf, "Competencia"))),
                field("Município gerador (código IBGE)", text(first(inf, "OrgaoGerador"), "CodigoMunicipio"))));
        add(blocks, "Prestador", fields(
                field("Razão social", firstText(text(provider, "RazaoSocial"), text(provider, "NomeFantasia"))),
                field("CNPJ/CPF", DocumentMask.forPrint(abrasfDocument(provider))),
                field("Inscrição municipal", text(provider, "InscricaoMunicipal")),
                field("Endereço", abrasfAddress(provider))));
        add(blocks, "Tomador", fields(
                field("Razão social", text(taker, "RazaoSocial")),
                field("CNPJ/CPF", DocumentMask.forPrint(abrasfDocument(taker))),
                field("Endereço", abrasfAddress(taker))));
        add(blocks, "Serviço", fields(
                field("Item da lista de serviços", text(service, "ItemListaServico")),
                field("Código de tributação municipal", text(service, "CodigoTributacaoMunicipio")),
                field("Município da prestação/incidência (código IBGE)",
                        firstText(text(service, "MunicipioIncidencia"), text(service, "CodigoMunicipio"))),
                longField("Discriminação", text(service, "Discriminacao"))));
        add(blocks, "Valores", fields(
                field("Valor dos serviços", money(text(values, "ValorServicos"))),
                field("Deduções", money(text(values, "ValorDeducoes"))),
                field("Base de cálculo", money(firstText(text(valuesNfse, "BaseCalculo"), text(values, "BaseCalculo")))),
                field("Alíquota (como no XML)", asInXml(firstText(text(valuesNfse, "Aliquota"), text(values, "Aliquota")))),
                field("ISS", money(firstText(text(valuesNfse, "ValorIss"), text(values, "ValorIss")))),
                field("ISS retido", yesNo(firstText(text(service, "IssRetido"), text(values, "IssRetido")))),
                field("Valor do ISS retido", money(text(values, "ValorIssRetido"))),
                field("IR", money(text(values, "ValorIr"))),
                field("PIS", money(text(values, "ValorPis"))),
                field("COFINS", money(text(values, "ValorCofins"))),
                field("CSLL", money(text(values, "ValorCsll"))),
                field("INSS", money(text(values, "ValorInss"))),
                field("Valor líquido", money(firstText(text(valuesNfse, "ValorLiquidoNfse"), text(values, "ValorLiquidoNfse"))))));
        add(blocks, "Outras informações", fields(longField("Outras informações", text(inf, "OutrasInformacoes"))));
        return Optional.of(new NfsePdfView(NfseXml.ABRASF, number, canceled, ABRASF_TITLE, ABRASF_NOTICE, List.copyOf(blocks)));
    }

    /** ABRASF address: the outer {@code Endereco} holds the street ({@code Endereco}), number, complement, district, city, state and ZIP. */
    private static String abrasfAddress(Element party) {
        Element address = first(party, "Endereco");
        if (address == null) {
            return null;
        }
        String city = text(address, "CodigoMunicipio");
        String state = text(address, "Uf");
        return join(directText(address, "Endereco"), text(address, "Numero"), text(address, "Complemento"),
                text(address, "Bairro"), city == null ? null : "município IBGE " + city + (state == null ? "" : "/" + state),
                city == null ? state : null, zip(text(address, "Cep")));
    }

    private static String abrasfDocument(Element party) {
        String value = firstText(text(party, "Cnpj"), text(party, "Cpf"));
        return value == null ? null : digits(value);
    }

    private static String yesNo(String flag) {
        if (flag == null) {
            return null;
        }
        return switch (flag) {
            case "1" -> "Sim";
            case "2" -> "Não";
            default -> "Código " + flag;
        };
    }

    // ---------------------------------------------------------------- formatting

    /** NP-RN-04: two decimals, pt-BR separators, the XML's own value (no recomputation). Not a number: left out. */
    static String money(String raw) {
        BigDecimal value = decimal(raw);
        return value == null ? null : String.format(PT_BR, "%,.2f", value);
    }

    /** NP-RN-05: the rate as the XML wrote it, only with the decimal comma. */
    static String asInXml(String raw) {
        return decimal(raw) == null ? null : raw.strip().replace('.', ',');
    }

    static String rate(String raw) {
        return asInXml(raw);
    }

    /** NP-RN-08: an instant with offset goes to Recife; without offset the value of the XML is shown as written. */
    static String dateTime(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(raw).atZoneSameInstant(DisplayTime.ZONE).toLocalDateTime().format(DATE_TIME);
        } catch (DateTimeParseException notAnInstant) {
            try {
                return LocalDateTime.parse(raw).format(DATE_TIME);
            } catch (DateTimeParseException notADateTime) {
                LocalDate day = day(raw);
                return day == null ? null : day.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
            }
        }
    }

    static String competence(String raw) {
        LocalDate day = day(raw);
        return day == null ? null : day.format(MONTH);
    }

    private static LocalDate day(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return LocalDate.parse(raw.length() >= 10 ? raw.substring(0, 10) : raw);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    static String groupsOfFour(String digits) {
        return digits.replaceAll("(\\d{4})(?=\\d)", "$1 ");
    }

    private static String zip(String raw) {
        String digits = raw == null ? "" : digits(raw);
        return digits.length() == 8 ? digits.substring(0, 5) + "-" + digits.substring(5) : raw;
    }

    private static String digits(String value) {
        return value == null ? "" : value.replaceAll("\\D", "");
    }

    /** NP-RN-10: a long text keeps its line breaks, loses control characters and is cut at 20,000 characters with a notice. */
    static String longText(String raw) {
        if (raw == null) {
            return null;
        }
        String clean = raw.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", " ").replace("\t", " ").strip();
        if (clean.isEmpty()) {
            return null;
        }
        return clean.length() > MAX_TEXT ? clean.substring(0, MAX_TEXT) + "\n" + CUT_NOTICE : clean;
    }

    // ---------------------------------------------------------------- helpers

    private static Field field(String label, String value) {
        return value == null || value.isBlank() ? null : new Field(label, value, false);
    }

    private static Field longField(String label, String value) {
        String text = longText(value);
        return text == null ? null : new Field(label, text, true);
    }

    private static List<Field> fields(Field... candidates) {
        return Stream.of(candidates).filter(f -> f != null).toList();
    }

    private static void add(List<Block> blocks, String title, List<Field> fields) {
        if (!fields.isEmpty()) {
            blocks.add(new Block(title, fields));
        }
    }

    private static String directText(Element parent, String localName) {
        Element child = child(parent, localName);
        return child == null ? null : NfseXml.blankToNull(child.getTextContent());
    }

    private static String join(String... parts) {
        String joined = Stream.of(parts).filter(p -> p != null && !p.isBlank()).reduce((a, b) -> a + ", " + b).orElse(null);
        return joined;
    }

    private static String firstText(String... values) {
        return Stream.of(values).filter(v -> v != null).findFirst().orElse(null);
    }

    private static Element firstElement(Element... values) {
        return Stream.of(values).filter(v -> v != null).findFirst().orElse(null);
    }
}
