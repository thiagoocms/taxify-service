package db.migration;

/**
 * Fechamento do mês, F1 (FM-RN-05): the holidays the deadline calculation skips, kept by the platform (public data, not
 * a client's). {@code uf} and {@code city_code} are empty text (never null) when the scope doesn't use them, so the
 * unique key really keeps one row per (date, scope, uf, city). Born empty (P-FM-02): without rows the deadline
 * considers only weekends and the sheet says so.
 */
public class V91_28__CalendarHolidays extends TableMigration {

    public V91_28__CalendarHolidays() {
        super("calendar_holidays");
        lockWaitSeconds(5);

        column("id", "varchar(36) not null");
        column("holiday_date", "date not null");
        column("scope", "varchar(10) not null");
        column("uf", "varchar(2) not null default ''");
        column("city_code", "varchar(7) not null default ''");
        column("name", "varchar(120) not null");
        column("source_reference", "varchar(500)");
        column("deleted", "bit not null default 0");
        column("created_by", "varchar(50) not null");
        column("created_date", "datetime(6) not null");
        column("last_modified_by", "varchar(50)");
        column("last_modified_date", "datetime(6)");

        unique("uk_calendar_holidays_date_scope", "holiday_date", "scope", "uf", "city_code");
    }
}
