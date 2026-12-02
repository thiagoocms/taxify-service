package br.com.cshub.taxify.service.xmlexport;

/** One screen's way of reading its list as an export selection (the query services implement it by lambda). */
@FunctionalInterface
public interface XmlExportQuery {

    /** @param maxDocuments the limit: over it, the rows are not read */
    XmlExportSelection select(int maxDocuments);
}
