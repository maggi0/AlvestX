package com.alvestx.marketdata;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class UsEquityTradingCalendarTest {
    private final UsEquityTradingCalendar calendar = new UsEquityTradingCalendar();

    @Test
    void recognizesWeekendsAndMajorMarketHolidays() {
        assertFalse(calendar.isTradingDay(LocalDate.of(2026, 12, 5)));
        assertFalse(calendar.isTradingDay(LocalDate.of(2026, 11, 26))); // Thanksgiving
        assertFalse(calendar.isTradingDay(LocalDate.of(2026, 4, 3))); // Good Friday
        assertTrue(calendar.isTradingDay(LocalDate.of(2026, 12, 4)));
    }
}
