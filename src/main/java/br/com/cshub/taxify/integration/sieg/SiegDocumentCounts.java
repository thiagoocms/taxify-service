package br.com.cshub.taxify.integration.sieg;

/**
 * What {@code contar-xmls} answered for one filter, for the types the capture uses: NF-e (the regular sync) and NFS-e (the
 * service invoices' daily check reuses the count the NF-e side already paid for - SIEG breaks the count down by every
 * type, whatever the request's TipoXml). A type SIEG left out counts as 0. N2-RN-06: the NFC-e and CT-e of the same
 * answer are kept too ({@code null} = SIEG did not send the type), at no extra call.
 */
public record SiegDocumentCounts(int nfe, int nfse, Integer nfce, Integer cte) {

    public SiegDocumentCounts(int nfe, int nfse) {
        this(nfe, nfse, null, null);
    }

    /** The CT-e of an answer that came: a type SIEG left out counts as 0, like the NF-e and the NFS-e. */
    public int cteOrZero() {
        return valueOf(cte);
    }

    public int nfceOrZero() {
        return valueOf(nfce);
    }

    static SiegDocumentCounts of(SiegCountXmlsDataDTO data) {
        return new SiegDocumentCounts(valueOf(data.nfe()), valueOf(data.nfse()), data.nfce(), data.cte());
    }

    private static int valueOf(Integer value) {
        return value == null ? 0 : value;
    }
}
