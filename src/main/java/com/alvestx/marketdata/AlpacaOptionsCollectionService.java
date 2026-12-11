package com.alvestx.marketdata;

import com.alvestx.marketdata.provider.AlpacaOptionsDataProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Collects historical 1Day bars per selected contract/date. */
@Service
public class AlpacaOptionsCollectionService {
    private static final Logger log=LoggerFactory.getLogger(AlpacaOptionsCollectionService.class);
    private static final ZoneId NY = ZoneId.of("America/New_York");
    private final JdbcTemplate jdbc; private final AlpacaOptionsDataProvider provider; private final UsEquityTradingCalendar calendar;
    private final IngestionAuditService audit; private final ObjectMapper mapper; private final Clock clock;
    private final Duration availabilityBuffer; private final int minDte, maxDte, maxContracts; private final double strikeBand;

    public AlpacaOptionsCollectionService(JdbcTemplate jdbc, AlpacaOptionsDataProvider provider, UsEquityTradingCalendar calendar,
            IngestionAuditService audit, ObjectMapper mapper, Clock clock,
            @Value("${ingestion.eod.availability-buffer:PT5H}") Duration availabilityBuffer,
            @Value("${providers.alpaca.options.min-dte:7}") int minDte,
            @Value("${providers.alpaca.options.max-dte:90}") int maxDte,
            @Value("${providers.alpaca.options.strike-band-percent:0.20}") double strikeBand,
            @Value("${providers.alpaca.options.max-contracts-per-underlying:80}") int maxContracts) {
        this.jdbc=jdbc; this.provider=provider; this.calendar=calendar; this.audit=audit; this.mapper=mapper; this.clock=clock;
        this.availabilityBuffer=availabilityBuffer; this.minDte=minDte; this.maxDte=maxDte; this.strikeBand=strikeBand; this.maxContracts=maxContracts;
    }

    public void collect() {
        if (!provider.isConfigured()) { long run=audit.start("ALPACA","eod-options"); audit.finish(run,"SKIPPED",0,0,"ALPACA_API_KEY and ALPACA_API_SECRET are not configured"); log.warn("Skipping Alpaca options collection: API key or secret is not configured"); return; }
        LocalDate date = latestReadyTradingDate(); if (date == null) return;
        List<Security> securities = jdbc.query("SELECT s.id,s.ticker FROM watchlist_items w JOIN securities s ON s.id=w.security_id WHERE w.active=true AND s.is_active=true ORDER BY s.ticker",
                (rs,n)->new Security(rs.getLong(1),rs.getString(2)));
        if (securities.isEmpty()) log.info("Skipping Alpaca options data requests: no active watchlist securities; targetDate={}", date);
        long run=audit.start("ALPACA","eod-options-"+date); int inserted=0,checked=0; List<String> errors=new ArrayList<>(); List<String> noData=new ArrayList<>();
        log.info("Starting Alpaca EOD options collection targetDate={} feedType={} tradingHost={} activeSecurities={} dte={}..{} strikeBand={} maxContracts={}",date,provider.historicalBarsFeedType(),provider.tradingHost(),securities.size(),minDte,maxDte,strikeBand,maxContracts);
        for (Security security : securities) {
            checked++;
            List<LocalDate> dates=jdbc.query("""
                SELECT observation_date FROM eod_provider_collection_state WHERE provider='ALPACA' AND dataset='options'
                  AND security_id=? AND status IN ('PENDING','FAILED','NO_DATA') AND observation_date>=?
                UNION SELECT ? ORDER BY observation_date
                """,(rs,n)->rs.getDate(1).toLocalDate(),security.id(),Date.valueOf(date.minusDays(7)),Date.valueOf(date));
            for(LocalDate observationDate:dates) try { int securityInserted=collectSecurity(security,observationDate,noData); inserted+=securityInserted; log.info("Alpaca EOD options processed ticker={} observationDate={} inserted={}",security.ticker(),observationDate,securityInserted); }
            catch (Exception e) { String msg=safe(e); errors.add(security.ticker()+" "+observationDate+": "+msg); state(security.id(),observationDate,"FAILED",msg); log.error("Alpaca options collection failed ticker={} observationDate={} reason={}",security.ticker(),observationDate,msg); }
        }
        String status=!errors.isEmpty()?(checked==errors.size()?"FAILED":"PARTIAL"):noData.isEmpty()?"SUCCEEDED":"PARTIAL";
        List<String> details=new ArrayList<>(errors); details.addAll(noData);
        audit.finish(run,status,checked,inserted,String.join("\n",details));
        log.info("Finished Alpaca EOD options run={} targetDate={} status={} checked={} inserted={} errors={}",run,date,status,checked,inserted,errors.size());
    }

    private int collectSecurity(Security security, LocalDate date, List<String> noData) throws Exception {
        String priorStatus=jdbc.query("SELECT status FROM eod_provider_collection_state WHERE provider='ALPACA' AND dataset='options' AND security_id=? AND observation_date=?",
                rs->rs.next()?rs.getString(1):null,security.id(),Date.valueOf(date));
        if ("SUCCEEDED".equals(priorStatus)) return 0;
        if ("NO_DATA".equals(priorStatus)) log.info("Retrying Alpaca options collection previously marked NO_DATA ticker={} observationDate={}",security.ticker(),date);
        state(security.id(),date,"PENDING",null);
        var price=jdbc.query("SELECT close,observation_date FROM daily_prices WHERE security_id=? AND observation_date<=? AND close IS NOT NULL ORDER BY observation_date DESC LIMIT 1",
                rs->rs.next()?new Underlying(rs.getBigDecimal(1),rs.getDate(2).toLocalDate()):null,security.id(),Date.valueOf(date));
        if (price==null || price.close().signum()==0) { state(security.id(),date,"FAILED","No stored underlying close is available for strike selection"); throw new IllegalStateException("No stored underlying close is available for contract selection"); }
        List<JsonNode> rawContracts=provider.contracts(security.ticker(),date.plusDays(minDte).toString(),date.plusDays(maxDte).toString());
        List<JsonNode> selected=selectContracts(rawContracts,price.close().doubleValue(),date);
        log.info("Alpaca contract selection ticker={} observationDate={} contractsReturned={} selected={} underlyingCloseDate={}",security.ticker(),date,rawContracts.size(),selected.size(),price.date());
        if (selected.isEmpty()) { state(security.id(),date,"NO_DATA",null); String reason=security.ticker()+" "+date+": no contracts in the configured expiration/strike selection window"; noData.add(reason); log.info("Alpaca returned no contracts in the configured selection window ticker={} observationDate={} expirations={}..{}",security.ticker(),date,minDte,maxDte); return 0; }
        for(JsonNode c:selected) saveContract(security,c);
        List<String> symbols=selected.stream().map(c->c.path("symbol").asText()).toList();
        Map<String,JsonNode> bars=provider.dailyBars(symbols,date.toString());
        log.info("Alpaca EOD historical bars response ticker={} observationDate={} contractsSelected={} barsReturned={} feedType={}",security.ticker(),date,selected.size(),bars.size(),provider.historicalBarsFeedType());
        int count=0, missingBars=0;
        for(JsonNode contract:selected) {
            String symbol=contract.path("symbol").asText(); JsonNode bar=bars.get(symbol);
            if (bar == null) { missingBars++; continue; }
            count += saveObservation(security,contract,date,price,bar,null);
        }
        if (missingBars > 0) {
            String reason="Historical daily bars missing for "+missingBars+" of "+selected.size()+" selected contracts";
            state(security.id(),date,"PENDING",reason);
            noData.add(security.ticker()+" "+date+": "+reason+"; left pending for retry");
            log.warn("Alpaca EOD options data is partial ticker={} observationDate={} missingBars={} selectedContracts={}; leaving pending",security.ticker(),date,missingBars,selected.size());
            return count;
        }
        state(security.id(),date,"SUCCEEDED",null);
        return count;
    }

    List<JsonNode> selectContracts(List<JsonNode> contracts,double underlying,LocalDate date) {
        return OptionContractSelector.select(contracts,underlying,date,minDte,maxDte,strikeBand,maxContracts);
    }

    private void saveContract(Security security,JsonNode c) throws Exception {
        String raw=mapper.writeValueAsString(c);
        jdbc.update("""
            INSERT INTO option_contracts(security_id,provider,contract_symbol,underlying_ticker,option_type,strike_price,expiration_date,contract_status,exercise_style,multiplier,open_interest,open_interest_date,raw_payload)
            VALUES (?,'ALPACA',?,?,?,?,?,?,?,?,?,?,CAST(? AS jsonb)) ON CONFLICT(provider,contract_symbol) DO UPDATE SET
            security_id=EXCLUDED.security_id,contract_status=EXCLUDED.contract_status,exercise_style=EXCLUDED.exercise_style,multiplier=EXCLUDED.multiplier,
            open_interest=EXCLUDED.open_interest,open_interest_date=EXCLUDED.open_interest_date,metadata_retrieved_at=now(),raw_payload=EXCLUDED.raw_payload
            """,security.id(),c.path("symbol").asText(),security.ticker(),c.path("type").asText(),decimal(c,"strike_price"),Date.valueOf(c.path("expiration_date").asText()),
                text(c,"status"),text(c,"style"),decimal(c,"multiplier"),number(c,"open_interest"),sqlDate(c,"open_interest_date"),raw);
        Long openInterest = number(c, "open_interest");
        Date openInterestDate = sqlDate(c, "open_interest_date");
        if (openInterest != null && openInterestDate != null) {
            jdbc.update("""
                INSERT INTO option_open_interest_observations(option_contract_id,security_id,provider,observation_date,open_interest,raw_payload)
                SELECT id,security_id,provider,?,?,raw_payload FROM option_contracts
                WHERE provider='ALPACA' AND contract_symbol=?
                ON CONFLICT(provider,option_contract_id,observation_date) DO UPDATE SET
                    open_interest=EXCLUDED.open_interest,retrieved_at=now(),raw_payload=EXCLUDED.raw_payload
                """, openInterestDate, openInterest, c.path("symbol").asText());
        }
    }

    private int saveObservation(Security security,JsonNode c,LocalDate date,Underlying underlying,JsonNode bar,JsonNode snapshot) throws Exception {
        String symbol=c.path("symbol").asText(); Long contractId=jdbc.queryForObject("SELECT id FROM option_contracts WHERE provider='ALPACA' AND contract_symbol=?",Long.class,symbol);
        JsonNode trade=snapshot==null?null:snapshot.path("latestTrade"), quote=snapshot==null?null:snapshot.path("latestQuote"), greeks=snapshot==null?null:snapshot.path("greeks");
        Timestamp tradeTime=timestamp(trade==null?null:trade.path("t").asText(null),date);
        Timestamp quoteTime=timestamp(quote==null?null:quote.path("t").asText(null),date);
        Map<String,Object> availability=new LinkedHashMap<>();
        Map<String,String> barFields=Map.of("open","o","high","h","low","l","close","c","volume","v","tradeCount","n","vwap","vw");
        barFields.forEach((field,key)->availability.put(field,bar!=null&&!bar.path(key).isMissingNode()&&!bar.path(key).isNull()));
        availability.put("latestTrade",tradeTime!=null); availability.put("endOfDayQuote",quoteTime!=null);
        availability.put("greeksSnapshotRetrieved",greeks!=null&&!greeks.isMissingNode());
        Map<String,Object> rawObj=new LinkedHashMap<>(); rawObj.put("bar",bar); rawObj.put("snapshot",snapshot);
        String raw=mapper.writeValueAsString(rawObj); String sourceId=symbol+":"+date+":"+sha(raw);
        JsonNode iv=snapshot==null?null:snapshot.path("impliedVolatility"); if(iv==null||iv.isMissingNode()) iv=greeks==null?null:greeks.path("impliedVolatility");
        Date oiDate=sqlDate(c,"open_interest_date");
        Long openInterestCount=oiDate!=null&&oiDate.toLocalDate().equals(date)?number(c,"open_interest"):null;
        java.math.BigDecimal openInterest=openInterestCount==null?null:java.math.BigDecimal.valueOf(openInterestCount);
        return jdbc.update("""
          INSERT INTO option_daily_observations(option_contract_id,security_id,provider,observation_date,feed_type,source_record_id,bar_timestamp,
            open,high,low,close,daily_volume,trade_count,daily_vwap,latest_trade_price,latest_trade_timestamp,bid,ask,quote_timestamp,
            implied_volatility,delta,gamma,theta,vega,rho,open_interest,open_interest_date,underlying_close,underlying_price_date,data_availability,raw_payload)
          VALUES (
            ?, ?, 'ALPACA', ?, ?, ?, ?,
            ?, ?, ?, ?, ?, ?, ?,
            ?, ?, ?, ?, ?, ?,
            ?, ?, ?, ?, ?, ?, ?,
            ?, ?, CAST(? AS jsonb), CAST(? AS jsonb)
          )
          ON CONFLICT(provider,source_record_id) DO NOTHING
          """,contractId,security.id(),Date.valueOf(date),provider.historicalBarsFeedType(),sourceId,bar==null?null:timestampAny(bar.path("t").asText(null)),
                decimal(bar,"o"),decimal(bar,"h"),decimal(bar,"l"),decimal(bar,"c"),number(bar,"v"),number(bar,"n"),decimal(bar,"vw"),
                tradeTime==null?null:decimal(trade,"p"),tradeTime,quoteTime==null?null:decimal(quote,"bp"),quoteTime==null?null:decimal(quote,"ap"),quoteTime,
                decimal(iv),decimal(greeks,"delta"),decimal(greeks,"gamma"),decimal(greeks,"theta"),decimal(greeks,"vega"),decimal(greeks,"rho"),
                openInterest,oiDate,underlying.close(),Date.valueOf(underlying.date()),mapper.writeValueAsString(availability),raw);
    }

    private LocalDate latestReadyTradingDate() {
        return EodCollectionSchedule.latestEligibleTradingDate(clock,calendar,availabilityBuffer);
    }
    private void state(long id,LocalDate date,String status,String error){ jdbc.update("""
        INSERT INTO eod_provider_collection_state(provider,dataset,security_id,observation_date,status,error_summary,retrieved_at)
        VALUES('ALPACA','options',?,?,?, ?,CASE WHEN ? IN ('SUCCEEDED','NO_DATA') THEN now() END)
        ON CONFLICT(provider,dataset,security_id,observation_date) DO UPDATE SET status=EXCLUDED.status,error_summary=EXCLUDED.error_summary,retrieved_at=EXCLUDED.retrieved_at
        """,id,Date.valueOf(date),status,error,status); }
    private static java.math.BigDecimal decimal(JsonNode n,String key){if(n==null||n.path(key).isMissingNode()||n.path(key).isNull())return null;try{return n.path(key).isNumber()?n.path(key).decimalValue():new java.math.BigDecimal(n.path(key).asText());}catch(NumberFormatException e){return null;}}
    private static java.math.BigDecimal decimal(JsonNode n){return n==null||n.isMissingNode()||n.isNull()?null:n.decimalValue();}
    private static Long number(JsonNode n,String key){if(n==null||n.path(key).isMissingNode()||n.path(key).isNull())return null;try{return n.path(key).isNumber()?n.path(key).longValue():Long.valueOf(n.path(key).asText());}catch(NumberFormatException e){return null;}}
    private static String text(JsonNode n,String key){return n.path(key).isMissingNode()||n.path(key).isNull()?null:n.path(key).asText();}
    private static Date sqlDate(JsonNode n,String key){String x=text(n,key);return x==null||x.isBlank()?null:Date.valueOf(x);}
    private static Timestamp timestamp(String value,LocalDate expected){try{if(value==null)return null;var instant=java.time.Instant.parse(value);var local=instant.atZone(NY);
        return local.toLocalDate().equals(expected)&&!local.toLocalTime().isAfter(java.time.LocalTime.of(16,0))?Timestamp.from(instant):null;}catch(Exception e){return null;}}
    private static Timestamp timestampAny(String value){try{return value==null?null:Timestamp.from(java.time.Instant.parse(value));}catch(Exception e){return null;}}
    private static String sha(String x)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(x.getBytes(StandardCharsets.UTF_8)));}
    private static String safe(Exception e){return e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();}
    private record Security(long id,String ticker){} private record Underlying(java.math.BigDecimal close,LocalDate date){}
}
