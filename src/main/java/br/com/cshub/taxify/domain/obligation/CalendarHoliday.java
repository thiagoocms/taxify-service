package br.com.cshub.taxify.domain.obligation;

import br.com.cshub.taxify.domain.AbstractAuditingEntity;
import br.com.cshub.taxify.enumerated.HolidayScope;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDate;
import java.util.UUID;

/**
 * A holiday the deadline calculation skips (FM-RN-05), kept by the platform. {@code uf} and {@code city_code} are empty
 * text when the scope does not use them (the unique key then keeps one row per date and scope).
 */
@Entity
@Table(name = "calendar_holidays",
        uniqueConstraints = @UniqueConstraint(name = "uk_calendar_holidays_date_scope",
                columnNames = {"holiday_date", "scope", "uf", "city_code"}))
public class CalendarHoliday extends AbstractAuditingEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "id", length = 36, updatable = false, nullable = false)
    private UUID id;

    @Column(name = "holiday_date", nullable = false)
    private LocalDate date;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "scope", length = 10, nullable = false)
    private HolidayScope scope;

    @Column(name = "uf", length = 2, nullable = false)
    private String uf = "";

    @Column(name = "city_code", length = 7, nullable = false)
    private String cityCode = "";

    @Column(name = "name", length = 120, nullable = false)
    private String name;

    @Column(name = "source_reference", length = 500)
    private String sourceReference;

    protected CalendarHoliday() {
    }

    public CalendarHoliday(LocalDate date, HolidayScope scope, String uf, String cityCode, String name, String sourceReference) {
        this.date = date;
        this.scope = scope;
        this.uf = uf == null ? "" : uf;
        this.cityCode = cityCode == null ? "" : cityCode;
        this.name = name;
        this.sourceReference = sourceReference;
    }

    /** Whether the holiday counts for a company of this UF and city. */
    public boolean appliesTo(String companyUf, String companyCityCode) {
        return switch (scope) {
            case NATIONAL -> true;
            case UF -> companyUf != null && uf.equalsIgnoreCase(companyUf.strip());
            case CITY -> companyCityCode != null && cityCode.equals(companyCityCode.strip());
        };
    }

    public UUID getId() {
        return id;
    }

    public LocalDate getDate() {
        return date;
    }

    public HolidayScope getScope() {
        return scope;
    }

    public String getUf() {
        return uf;
    }

    public String getCityCode() {
        return cityCode;
    }

    public String getName() {
        return name;
    }

    public String getSourceReference() {
        return sourceReference;
    }
}
