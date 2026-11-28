package br.com.cshub.taxify.dto.capture;

/** One task of a period request (NSU-RN-28): {@code month} yyyy-MM, {@code side} RECEIVED/ISSUED (null for NFS-e). */
public record PeriodRequestTaskDTO(String month, String side, String documentType, String status) {
}
