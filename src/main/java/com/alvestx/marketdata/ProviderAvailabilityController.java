package com.alvestx.marketdata;

import com.alvestx.marketdata.provider.AlpacaOptionsDataProvider;
import com.alvestx.marketdata.provider.TiingoAdapter;
import com.alvestx.fundamentals.provider.FmpAdapter;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ProviderAvailabilityController {
    private final AlpacaOptionsDataProvider alpaca;
    private final TiingoAdapter tiingo;
    private final JdbcTemplate jdbc;
    private final FmpAdapter fmp;
    @Value("${providers.alpaca.options.minimum-underlying-volume:10000}")
    private long minimumUnderlyingVolume;
    @Value("${providers.alpaca.options.volume-refresh-days:30}")
    private int volumeRefreshDays;
    public ProviderAvailabilityController(AlpacaOptionsDataProvider alpaca, FmpAdapter fmp,
            TiingoAdapter tiingo, JdbcTemplate jdbc) {
        this.alpaca = alpaca;
        this.fmp = fmp;
        this.tiingo = tiingo;
        this.jdbc = jdbc;
    }

    @GetMapping({"/api/ingestion/providers","/api/admin/data-providers/status"})
    public List<Map<String,Object>> providers(){
        return List.of(
          Map.of("provider","FMP","configured",fmp.isConfigured(),"entitlementVerified",false,"endpoints",fmp.endpoints(),"workflow","configured stable endpoints; plan permissions are provider controlled"),
          Map.of("provider","ALPACA","configured",alpaca.isConfigured(),"historicalBarsFeedType",alpaca.historicalBarsFeedType(),"tradingHost",alpaca.tradingHost(),
              "stockBarsFeedType",alpaca.stockBarsFeedType(),"entitlementVerified",false,
              "workflow","stock bars explicitly request IEX (Basic-tier coverage) for the SEC universe; configured credentials do not confirm subscription access, and the options volume gate uses provider-reported volume, which may be IEX-only where no Tiingo bar exists"),
          Map.of("provider","TIINGO","configured",tiingo.isConfigured(),"entitlementVerified",false,
              "workflow","daily prices currently cover active watchlist securities; account request limits and data-use license are not queried"))
          .stream().map(item->{String provider=(String)item.get("provider");Map<String,Object> result=new java.util.LinkedHashMap<>(item);
              result.put("lastRun",jdbc.query("SELECT status,started_at,finished_at,error_summary FROM ingestion_runs WHERE provider=? ORDER BY started_at DESC LIMIT 1",
                  rs->rs.next()?Map.of("status",rs.getString("status"),"startedAt",rs.getTimestamp("started_at").toInstant().toString(),"finishedAt",rs.getTimestamp("finished_at")==null?"":rs.getTimestamp("finished_at").toInstant().toString(),"error",rs.getString("error_summary")==null?"":rs.getString("error_summary")):null,provider));
              if ("ALPACA".equals(provider)) result.put("volumeEligibility",volumeEligibility());
              return result;}).toList();
    }

    private Map<String,Object> volumeEligibility() {
        return jdbc.queryForMap("""
                SELECT COUNT(*) AS activeSecurities,
                       COUNT(*) FILTER (WHERE latest.volume>? AND latest.observation_date>=
                           timezone('America/New_York', now())::date-make_interval(days=>CAST(? AS integer))) AS volumeQualified,
                       COUNT(*) FILTER (WHERE latest.volume<=? AND latest.observation_date>=
                           timezone('America/New_York', now())::date-make_interval(days=>CAST(? AS integer))) AS belowThreshold,
                       COUNT(*) FILTER (WHERE latest.volume IS NULL OR latest.volume<0 OR latest.observation_date IS NULL) AS unknownVolume,
                       COUNT(*) FILTER (WHERE latest.observation_date<
                           timezone('America/New_York', now())::date-make_interval(days=>CAST(? AS integer))) AS staleVolume
                FROM securities security JOIN companies company ON company.id=security.company_id
                LEFT JOIN LATERAL (
                    SELECT price.observation_date,price.volume FROM daily_prices price
                    WHERE price.security_id=security.id AND price.close>0
                    ORDER BY price.observation_date DESC,
                        CASE WHEN price.volume IS NOT NULL AND price.volume>=0 THEN 0 ELSE 1 END,
                        CASE price.provider WHEN 'TIINGO' THEN 0 WHEN 'ALPACA' THEN 1 ELSE 2 END,
                        price.retrieved_at DESC LIMIT 1
                ) latest ON TRUE
                WHERE security.is_active=TRUE AND company.universe_source='SEC_EDGAR' AND company.universe_status<>'INACTIVE'
                """,minimumUnderlyingVolume,volumeRefreshDays,minimumUnderlyingVolume,volumeRefreshDays,volumeRefreshDays);
    }
}
