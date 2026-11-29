package com.baramej.fawtara.smp;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;

/** Oman working days: Sunday–Thursday, excluding configured public holidays. */
public final class WorkingDays {
    private WorkingDays() {}

    public static boolean isWorkingDay(LocalDate d, Collection<LocalDate> holidays) {
        DayOfWeek w = d.getDayOfWeek();
        return w != DayOfWeek.FRIDAY && w != DayOfWeek.SATURDAY
                && (holidays == null || !holidays.contains(d));
    }

    /** Deadline = start + N full working days (end of the Nth working day). */
    private static final java.time.ZoneId MUSCAT = java.time.ZoneId.of("Asia/Muscat");

    /** Deadline = end (23:59:59 Muscat) of the Nth working day after start. Input/output are UTC. */
    public static LocalDateTime addWorkingDays(LocalDateTime startUtc, int days, Collection<LocalDate> holidays) {
        LocalDate d = startUtc.atZone(java.time.ZoneOffset.UTC).withZoneSameInstant(MUSCAT).toLocalDate();
        int added = 0;
        while (added < days) {
            d = d.plusDays(1);
            if (isWorkingDay(d, holidays)) added++;
        }
        return d.atTime(23, 59, 59).atZone(MUSCAT)
                .withZoneSameInstant(java.time.ZoneOffset.UTC).toLocalDateTime();
    }
}