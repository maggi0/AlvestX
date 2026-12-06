package com.alvestx.marketdata;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.Month;
import java.time.temporal.TemporalAdjusters;
import java.util.Set;
import java.util.HashSet;
import org.springframework.stereotype.Component;

/** NYSE-style full-day US equity holiday calendar; scheduling itself uses America/New_York for DST. */
@Component
public class UsEquityTradingCalendar {
    public boolean isTradingDay(LocalDate date) {
        DayOfWeek day = date.getDayOfWeek();
        if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) return false;
        return !holidays(date.getYear()).contains(date);
    }

    private Set<LocalDate> holidays(int year) {
        Set<LocalDate> holidays = new HashSet<>(Set.of(
                observed(LocalDate.of(year, 1, 1)),
                observed(LocalDate.of(year + 1, 1, 1)),
                nthWeekday(year, Month.JANUARY, DayOfWeek.MONDAY, 3),
                nthWeekday(year, Month.FEBRUARY, DayOfWeek.MONDAY, 3),
                easterSunday(year).minusDays(2),
                lastWeekday(year, Month.MAY, DayOfWeek.MONDAY),
                observed(LocalDate.of(year, 7, 4)),
                nthWeekday(year, Month.SEPTEMBER, DayOfWeek.MONDAY, 1),
                nthWeekday(year, Month.NOVEMBER, DayOfWeek.THURSDAY, 4),
                observed(LocalDate.of(year, 12, 25))
        ));
        if (year >= 2022) holidays.add(observed(LocalDate.of(year, 6, 19)));
        holidays.removeIf(date -> date.getYear() != year);
        return holidays;
    }

    private static LocalDate observed(LocalDate date) {
        return switch (date.getDayOfWeek()) {
            case SATURDAY -> date.minusDays(1);
            case SUNDAY -> date.plusDays(1);
            default -> date;
        };
    }

    private static LocalDate nthWeekday(int year, Month month, DayOfWeek day, int nth) {
        return LocalDate.of(year, month, 1).with(TemporalAdjusters.dayOfWeekInMonth(nth, day));
    }

    private static LocalDate lastWeekday(int year, Month month, DayOfWeek day) {
        return LocalDate.of(year, month, 1).with(TemporalAdjusters.lastInMonth(day));
    }

    // Meeus/Jones/Butcher Gregorian Easter calculation, used to determine Good Friday.
    private static LocalDate easterSunday(int year) {
        int a = year % 19, b = year / 100, c = year % 100, d = b / 4, e = b % 4;
        int f = (b + 8) / 25, g = (b - f + 1) / 3;
        int h = (19 * a + b - d - g + 15) % 30;
        int i = c / 4, k = c % 4, l = (32 + 2 * e + 2 * i - h - k) % 7;
        int m = (a + 11 * h + 22 * l) / 451;
        int month = (h + l - 7 * m + 114) / 31;
        int day = (h + l - 7 * m + 114) % 31 + 1;
        return LocalDate.of(year, month, day);
    }
}
