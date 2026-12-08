package com.laptopstore.laptopstore.assistant;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

/** [DEMO-5B] Một khoảng ngày (tính cả hai đầu). Kỳ báo cáo theo ngày đặt đơn, như Dashboard. */
public record Period(LocalDate from, LocalDate to, Kind kind, String label) {

    public enum Kind { DAY, DAYS, WEEK, MONTH, QUARTER, YEAR, ALL, CUSTOM }

    private static final DateTimeFormatter VN = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    public static Period day(LocalDate d, String label) { return new Period(d, d, Kind.DAY, label); }

    public static Period lastDays(LocalDate today, int n) {
        return new Period(today.minusDays(n - 1L), today, Kind.DAYS, n + " ngày gần nhất");
    }

    /** Tháng chứa {@code any}, không vượt quá hôm nay. */
    public static Period month(LocalDate any, LocalDate today) {
        LocalDate first = any.withDayOfMonth(1), last = first.plusMonths(1).minusDays(1);
        boolean current = first.equals(today.withDayOfMonth(1));
        return new Period(first, last.isAfter(today) ? today : last, Kind.MONTH,
                current ? "Tháng này" : first.equals(today.withDayOfMonth(1).minusMonths(1)) ? "Tháng trước"
                        : "Tháng " + first.getMonthValue() + "/" + first.getYear());
    }

    public static Period week(LocalDate any, LocalDate today, String label) {
        LocalDate mon = any.with(java.time.DayOfWeek.MONDAY), sun = mon.plusDays(6);
        return new Period(mon, sun.isAfter(today) ? today : sun, Kind.WEEK, label);
    }

    public long days() { return ChronoUnit.DAYS.between(from, to) + 1; }

    /** "08/11/2026 – 07/12/2026" hoặc một ngày. */
    public String text() { return from.equals(to) ? from.format(VN) : from.format(VN) + " – " + to.format(VN); }

    /** Kỳ liền trước, CÙNG số ngày đã qua: ngày 1–8 tháng này so với ngày 1–8 tháng trước, không so với cả tháng. */
    public Period previous() {
        return switch (kind) {
            case WEEK -> new Period(from.minusWeeks(1), to.minusWeeks(1), Kind.CUSTOM, "Cùng kỳ tuần trước");
            case MONTH -> {
                LocalDate f = from.minusMonths(1);
                boolean full = to.equals(from.plusMonths(1).minusDays(1));
                LocalDate end = f.plusMonths(1).minusDays(1), same = f.plusDays(days() - 1);
                yield new Period(f, full || same.isAfter(end) ? end : same, Kind.CUSTOM, full ? "Tháng liền trước" : "Cùng kỳ tháng trước");
            }
            case QUARTER -> new Period(from.minusMonths(3), to.minusMonths(3), Kind.CUSTOM, "Cùng kỳ quý trước");
            case YEAR -> new Period(from.minusYears(1), to.minusYears(1), Kind.CUSTOM, "Cùng kỳ năm trước");
            default -> new Period(from.minusDays(days()), from.minusDays(1), Kind.CUSTOM, kind == Kind.DAY ? "Ngày liền trước" : days() + " ngày liền trước");
        };
    }
}
