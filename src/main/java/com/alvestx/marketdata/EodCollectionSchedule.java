package com.alvestx.marketdata;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

/** Shared NYSE-session date gate for once-per-day post-close collection. */
public final class EodCollectionSchedule {
    private static final ZoneId NEW_YORK=ZoneId.of("America/New_York");
    private EodCollectionSchedule() { }
    public static LocalDate latestEligibleTradingDate(Clock clock,UsEquityTradingCalendar calendar,Duration buffer) {
        var now=java.time.ZonedDateTime.now(clock.withZone(NEW_YORK));
        LocalDate date=now.toLocalDate();
        LocalDateTime readyAt=LocalDateTime.of(date,java.time.LocalTime.of(16,0)).plus(buffer);
        if(calendar.isTradingDay(date)&&now.toLocalDateTime().isBefore(readyAt))date=date.minusDays(1);
        while(!calendar.isTradingDay(date))date=date.minusDays(1);
        return date;
    }
}
