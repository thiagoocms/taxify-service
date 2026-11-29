package db.migration;

/**
 * N2-RN-30 (complemento): {@code root_namespace}, o namespace URI do elemento raiz (truncado em 120), que identifica o
 * layout municipal de uma NFS-e não lida (ABRASF, nacional, prefeitura) sem nenhum dado da nota. Coluna nova NULL: a
 * versão anterior, rodando junto, não a escreve. Tabela pequena (só falhas de leitura).
 */
public class V91_15__CaptureReadFailureRootNamespace extends TableMigration {

    public V91_15__CaptureReadFailureRootNamespace() {
        super("capture_read_failures");
        lockWaitSeconds(5);

        column("root_namespace", "varchar(120)");
    }
}
