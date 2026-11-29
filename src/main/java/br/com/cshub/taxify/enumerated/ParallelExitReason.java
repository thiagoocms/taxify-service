package br.com.cshub.taxify.enumerated;

/**
 * The reason of an {@code OVERRIDE} exit of the parallel (N2-RN-02). A closed list on purpose: free text could carry
 * client data.
 */
public enum ParallelExitReason {
    EXPLAINED_READ_FAILURE,
    EXPLAINED_NEW_COMPANY,
    EXPLAINED_PROVIDER_COUNT,
    OTHER
}
