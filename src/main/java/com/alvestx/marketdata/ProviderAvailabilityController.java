package com.alvestx.marketdata;

import com.alvestx.marketdata.provider.AlpacaOptionsDataProvider;
import com.alvestx.marketdata.provider.FinraQueryClient;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import com.alvestx.fundamentals.provider.FmpAdapter;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ProviderAvailabilityController {
    private final AlpacaOptionsDataProvider alpaca;
    private final FinraQueryClient finra;
    private final JdbcTemplate jdbc;
    private final FmpAdapter fmp;
    public ProviderAvailabilityController(AlpacaOptionsDataProvider alpaca,FinraQueryClient finra,FmpAdapter fmp,JdbcTemplate jdbc){this.alpaca=alpaca;this.finra=finra;this.fmp=fmp;this.jdbc=jdbc;}

    @GetMapping({"/api/ingestion/providers","/api/admin/data-providers/status"})
    public List<Map<String,Object>> providers(){
        return List.of(
          Map.of("provider","FMP","configured",fmp.isConfigured(),"endpoints",fmp.endpoints(),"workflow","configured stable endpoints; plan permissions are provider controlled"),
          Map.of("provider","ALPACA","configured",alpaca.isConfigured(),"feed",alpaca.feed(),"tradingHost",alpaca.tradingHost(),"workflow","historical daily options bars; no snapshot values assigned to historical dates"),
          Map.of("provider","FINRA","configured",finra.isConfigured(),"authMode",finra.authMode(),"datasets",List.of("regShoDaily","consolidatedShortInterest"),"workflow","daily volume after close; short interest periodic"))
          .stream().map(item->{String provider=(String)item.get("provider");Map<String,Object> result=new java.util.LinkedHashMap<>(item);
              result.put("lastRun",jdbc.query("SELECT status,started_at,finished_at,error_summary FROM ingestion_runs WHERE provider=? ORDER BY started_at DESC LIMIT 1",
                  rs->rs.next()?Map.of("status",rs.getString("status"),"startedAt",rs.getTimestamp("started_at").toInstant().toString(),"finishedAt",rs.getTimestamp("finished_at")==null?"":rs.getTimestamp("finished_at").toInstant().toString(),"error",rs.getString("error_summary")==null?"":rs.getString("error_summary")):null,provider));return result;}).toList();
    }
}
