package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.alvestx.fundamentals.provider.FmpAdapter;
import com.alvestx.marketdata.provider.AlpacaOptionsDataProvider;
import com.alvestx.marketdata.provider.TiingoAdapter;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

class ProviderAvailabilityControllerTest {
    @Test
    void reportsTiingoConfigurationSeparatelyFromUnverifiedEntitlements() {
        AlpacaOptionsDataProvider alpaca = mock(AlpacaOptionsDataProvider.class);
        FmpAdapter fmp = mock(FmpAdapter.class);
        TiingoAdapter tiingo = mock(TiingoAdapter.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(alpaca.historicalBarsFeedType()).thenReturn("not_reported");
        when(alpaca.stockBarsFeedType()).thenReturn("iex");
        when(alpaca.tradingHost()).thenReturn("paper-api.alpaca.markets");
        when(fmp.endpoints()).thenReturn(List.of("profile"));
        when(tiingo.isConfigured()).thenReturn(true);
        when(jdbc.query(anyString(), any(ResultSetExtractor.class), any(Object[].class))).thenReturn(null);
        when(jdbc.queryForMap(anyString(), any(Object[].class))).thenReturn(Map.of(
                "activeSecurities", 1L, "volumeQualified", 0L, "belowThreshold", 0L, "unknownVolume", 1L, "staleVolume", 0L));

        List<Map<String, Object>> providers = new ProviderAvailabilityController(alpaca, fmp, tiingo, jdbc).providers();

        assertThat(providers).anySatisfy(provider -> assertThat(provider)
                .containsEntry("provider", "TIINGO")
                .containsEntry("configured", true)
                .containsEntry("entitlementVerified", false)
                .containsEntry("lastRun", (Object) null));
    }
}