package br.com.cshub.taxify.enumerated;

/** PES-RN-22: the last read of "Empresas sob Responsabilidade" - OK, ERROR (only a code kept) or BLOCKED (Cloudflare/login). */
public enum LinkedSyncStatus {
    OK, ERROR, BLOCKED
}
