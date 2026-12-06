package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class EodCollectionScheduleTest {
    private final UsEquityTradingCalendar calendar=new UsEquityTradingCalendar();
    @Test void waitsForConfiguredPostCloseBufferUsingNewYorkClock() {
        Clock before=Clock.fixed(Instant.parse("2026-12-08T01:59:00Z"),ZoneOffset.UTC); // Monday 20:59 ET
        Clock ready=Clock.fixed(Instant.parse("2026-12-08T02:00:00Z"),ZoneOffset.UTC); // Monday 21:00 ET
        assertThat(EodCollectionSchedule.latestEligibleTradingDate(before,calendar,Duration.ofHours(5))).isEqualTo(java.time.LocalDate.of(2026,12,4));
        assertThat(EodCollectionSchedule.latestEligibleTradingDate(ready,calendar,Duration.ofHours(5))).isEqualTo(java.time.LocalDate.of(2026,12,7));
    }
    @Test void retriesLatestTradingDateOnWeekendAndAfterHoliday() {
        Clock saturday=Clock.fixed(Instant.parse("2026-12-05T17:00:00Z"),ZoneOffset.UTC);
        Clock christmasWeekend=Clock.fixed(Instant.parse("2026-12-26T17:00:00Z"),ZoneOffset.UTC);
        assertThat(EodCollectionSchedule.latestEligibleTradingDate(saturday,calendar,Duration.ofHours(5))).isEqualTo(java.time.LocalDate.of(2026,12,4));
        assertThat(EodCollectionSchedule.latestEligibleTradingDate(christmasWeekend,calendar,Duration.ofHours(5))).isEqualTo(java.time.LocalDate.of(2026,12,24));
    }
    @Test void daylightSavingTransitionStillUsesNinePmNewYorkLocalTime() {
        Clock before=Clock.fixed(Instant.parse("2026-03-10T00:59:00Z"),ZoneOffset.UTC); // Monday 20:59 EDT
        Clock ready=Clock.fixed(Instant.parse("2026-03-10T01:00:00Z"),ZoneOffset.UTC); // Monday 21:00 EDT
        assertThat(EodCollectionSchedule.latestEligibleTradingDate(before,calendar,Duration.ofHours(5))).isEqualTo(java.time.LocalDate.of(2026,3,6));
        assertThat(EodCollectionSchedule.latestEligibleTradingDate(ready,calendar,Duration.ofHours(5))).isEqualTo(java.time.LocalDate.of(2026,3,9));
    }
}
