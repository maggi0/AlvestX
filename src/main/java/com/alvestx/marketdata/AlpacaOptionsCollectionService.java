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
    private final Duration availabilityBuffer, retryDelay;
    private final int minDte, maxDte, maxContracts, maxSecuritiesPerRun, volumeRefreshDays;
    private final long minimumUnderlyingVolume;
    private final double strikeBand;

    public AlpacaOptionsCollectionService(JdbcTemplate jdbc, AlpacaOptionsDataProvider provider, UsEquityTradingCalendar calendar,
            IngestionAuditService audit, ObjectMapper mapper, Clock clock,
            @Value("${ingestion.eod.availability-buffer:PT5H}") Duration availabilityBuffer,
            @Value("${providers.alpaca.options.min-dte:7}") int minDte,
            @Value("${providers.alpaca.options.max-dte:90}") int maxDte,
            @Value("${providers.alpaca.options.strike-band-percent:0.20}") double strikeBand,
            @Value("${providers.alpaca.options.max-contracts-per-underlying:80}") int maxContracts,
            @Value("${providers.alpaca.options.max-securities-per-run:100}") int maxSecuritiesPerRun,
            @Value("${providers.alpaca.options.retry-delay:PT1H}") Duration retryDelay,
            @Value("${providers.alpaca.options.minimum-underlying-volume:10000}") long minimumUnderlyingVolume,
            @Value("${providers.alpaca.options.volume-refresh-days:30}") int volumeRefreshDays) {
        this.jdbc=jdbc; this.provider=provider; this.calendar=calendar; this.audit=audit; this.mapper=mapper; this.clock=clock;
        this.availabilityBuffer=availabilityBuffer; this.minDte=minDte; this.maxDte=maxDte; this.strikeBand=strikeBand;
        this.maxContracts=maxContracts; this.maxSecuritiesPerRun=Math.max(1,maxSecuritiesPerRun); this.retryDelay=retryDelay;
        this.minimumUnderlyingVolume=Math.max(0,minimumUnderlyingVolume); this.volumeRefreshDays=Math.max(1,volumeRefreshDays);
    }

    public void collect() {
        if (!provider.isConfigured()) { long run=audit.start("ALPACA","eod-options"); audit.finish(run,"SKIPPED",0,0,"ALPACA_API_KEY and ALPACA_API_SECRET are not configured"); log.warn("Skipping Alpaca options collection: API key or secret is not configured"); return; }
        LocalDate date = latestReadyTradingDate(); if (date == null) return;
        List<Security> securities = jdbc.query("""
                SELECT s.id,s.ticker,s.currency
                FROM securities s JOIN companies c ON c.id=s.company_id
                LEFT JOIN LATERAL (
                    SELECT price.observation_date, price.volume
                    FROM daily_prices price
                    WHERE price.security_id=s.id AND price.observation_date<=?
                      AND price.close>0
                    ORDER BY price.observation_date DESC,
                        CASE WHEN price.volume IS NOT NULL AND price.volume>=0 THEN 0 ELSE 1 END,
                        CASE price.provider WHEN 'TIINGO' THEN 0 WHEN 'ALPACA' THEN 1 ELSE 2 END,
                        price.retrieved_at DESC
                    LIMIT 1
                ) latest_price ON TRUE
                WHERE s.is_active=TRUE AND c.universe_source='SEC_EDGAR' AND c.universe_status<>'INACTIVE'
                  AND (latest_price.observation_date IS NULL OR latest_price.observation_date<?
                       OR latest_price.volume IS NULL OR latest_price.volume<0 OR latest_price.volume>?)
                  AND (
                    NOT EXISTS (SELECT 1 FROM eod_provider_collection_state state
                        WHERE state.provider='ALPACA' AND state.dataset='options' AND state.security_id=s.id
                          AND state.observation_date=?)
                    OR EXISTS (SELECT 1 FROM eod_provider_collection_state state
                        WHERE state.provider='ALPACA' AND state.dataset='options' AND state.security_id=s.id
                          AND state.observation_date=? AND state.status NOT IN ('SUCCEEDED','FILTERED')
                          AND (state.last_attempted_at IS NULL OR state.last_attempted_at<=now()-make_interval(secs => CAST(? AS double precision))))
                    OR EXISTS (SELECT 1 FROM eod_provider_collection_state state
                        WHERE state.provider='ALPACA' AND state.dataset='options' AND state.security_id=s.id
                          AND state.observation_date>=? AND state.observation_date<?
                          AND state.status IN ('PENDING','FAILED','NO_DATA')
                          AND (state.last_attempted_at IS NULL OR state.last_attempted_at<=now()-make_interval(secs => CAST(? AS double precision)))
                    )
                  )
                ORDER BY CASE WHEN latest_price.volume>? THEN 0 ELSE 1 END,
                         (SELECT MAX(state.last_attempted_at) FROM eod_provider_collection_state state
                          WHERE state.provider='ALPACA' AND state.dataset='options' AND state.security_id=s.id
                            AND state.observation_date>=? AND state.observation_date<=?) NULLS FIRST,
                         s.ticker
                LIMIT ?
                """, (rs,n)->new Security(rs.getLong(1),rs.getString(2),rs.getString(3)),
                Date.valueOf(date), Date.valueOf(date.minusDays(volumeRefreshDays)), minimumUnderlyingVolume,
                Date.valueOf(date), Date.valueOf(date), retryDelay.getSeconds(), Date.valueOf(date.minusDays(7)),
                Date.valueOf(date), retryDelay.getSeconds(), minimumUnderlyingVolume, Date.valueOf(date.minusDays(7)),
                Date.valueOf(date), maxSecuritiesPerRun);
        if (securities.isEmpty()) log.info("No Alpaca option securities are due for collection; targetDate={}", date);
        long run=audit.start("ALPACA","eod-options-"+date); int inserted=0,checked=0; List<String> errors=new ArrayList<>();
        List<String> noData=new ArrayList<>(); List<String> filtered=new ArrayList<>();
        log.info("Starting Alpaca EOD options collection targetDate={} universe=SEC_EDGAR selectedSecurities={} maxSecuritiesPerRun={} minimumUnderlyingVolume={} volumeRefreshDays={} feedType={} tradingHost={} dte={}..{} strikeBand={} maxContracts={}",
                date,securities.size(),maxSecuritiesPerRun,minimumUnderlyingVolume,volumeRefreshDays,provider.historicalBarsFeedType(),provider.tradingHost(),minDte,maxDte,strikeBand,maxContracts);
        for (Security security : securities) {
            checked++;
            List<LocalDate> dates=jdbc.query("""
                SELECT observation_date FROM eod_provider_collection_state WHERE provider='ALPACA' AND dataset='options'
                  AND security_id=? AND status IN ('PENDING','FAILED','NO_DATA') AND observation_date>=? AND observation_date<=?
                  AND (last_attempted_at IS NULL OR last_attempted_at<=now()-make_interval(secs => CAST(? AS double precision)))
                UNION SELECT ? WHERE NOT EXISTS (SELECT 1 FROM eod_provider_collection_state state
                  WHERE state.provider='ALPACA' AND state.dataset='options' AND state.security_id=? AND state.observation_date=?
                    AND (state.status IN ('SUCCEEDED','FILTERED') OR state.last_attempted_at>now()-make_interval(secs => CAST(? AS double precision))))
                ORDER BY observation_date
                """,(rs,n)->rs.getDate(1).toLocalDate(),security.id(),Date.valueOf(date.minusDays(7)),Date.valueOf(date),
                retryDelay.getSeconds(),Date.valueOf(date),security.id(),Date.valueOf(date),retryDelay.getSeconds());
            for(LocalDate observationDate:dates) try { int securityInserted=collectSecurity(security,observationDate,noData,filtered); inserted+=securityInserted; log.info("Alpaca EOD options processed ticker={} observationDate={} inserted={}",security.ticker(),observationDate,securityInserted); }
            catch (Exception e) { String msg=safe(e); errors.add(security.ticker()+" "+observationDate+": "+msg); state(security.id(),observationDate,"FAILED",msg); log.error("Alpaca options collection failed ticker={} observationDate={} reason={}",security.ticker(),observationDate,msg); }
        }
        String status=!errors.isEmpty()?(checked==errors.size()?"FAILED":"PARTIAL"):noData.isEmpty()?"SUCCEEDED":"PARTIAL";
        List<String> details=new ArrayList<>(errors); details.addAll(noData); details.addAll(filtered);
        audit.finish(run,status,checked,inserted,String.join("\n",details));
        log.info("Finished Alpaca EOD options run={} targetDate={} status={} checked={} inserted={} errors={} filteredBelowVolume={}",
                run,date,status,checked,inserted,errors.size(),filtered.size());
    }

    private int collectSecurity(Security security, LocalDate date, List<String> noData, List<String> filtered) throws Exception {
        String priorStatus=jdbc.query("SELECT status FROM eod_provider_collection_state WHERE provider='ALPACA' AND dataset='options' AND security_id=? AND observation_date=?",
                rs->rs.next()?rs.getString(1):null,security.id(),Date.valueOf(date));
        if ("SUCCEEDED".equals(priorStatus)) return 0;
        if ("NO_DATA".equals(priorStatus)) log.info("Retrying Alpaca options collection previously marked NO_DATA ticker={} observationDate={}",security.ticker(),date);
        state(security.id(),date,"PENDING",null);
        var price=jdbc.query("""
                SELECT close,observation_date,volume FROM daily_prices
                WHERE security_id=? AND observation_date=? AND close IS NOT NULL AND close>0
                ORDER BY CASE WHEN volume IS NOT NULL AND volume>=0 THEN 0 ELSE 1 END,
                         CASE provider WHEN 'TIINGO' THEN 0 WHEN 'ALPACA' THEN 1 ELSE 2 END,retrieved_at DESC LIMIT 1
                """, rs->rs.next()?new Underlying(rs.getBigDecimal(1),rs.getDate(2).toLocalDate(),rs.getBigDecimal(3)):null,
                security.id(),Date.valueOf(date));
        if (price==null || price.close()==null || price.close().signum()<=0 || price.volume()==null || price.volume().signum()<0)
            price=fetchAndStoreUnderlyingPrice(security,date);
        if (price==null || price.close()==null || price.close().signum()<=0) {
            state(security.id(),date,"FAILED","No provider-reported underlying close is available for strike selection");
            throw new IllegalStateException("No provider-reported underlying close is available for contract selection");
        }
        if (price.volume()==null || price.volume().signum()<0) {
            state(security.id(),date,"FAILED","Provider did not report a valid underlying daily volume; volume eligibility is unknown");
            throw new IllegalStateException("Provider did not report a valid underlying daily volume; volume eligibility is unknown");
        }
        if (price.volume().compareTo(java.math.BigDecimal.valueOf(minimumUnderlyingVolume))<=0) {
            String reason=security.ticker()+" "+date+": underlying volume "+price.volume()+" is not greater than "+minimumUnderlyingVolume;
            state(security.id(),date,"FILTERED",reason);
            filtered.add(reason);
            log.info("Skipping Alpaca options ticker={} observationDate={} volume={} minimumExclusive={}",
                    security.ticker(),date,price.volume(),minimumUnderlyingVolume);
            return 0;
        }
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
            if (!hasCompleteOptionBar(bar)) missingBars++;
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

    private Underlying fetchAndStoreUnderlyingPrice(Security security,LocalDate date) throws Exception {
        JsonNode bar=provider.underlyingDailyBar(security.ticker(),date.toString());
        java.math.BigDecimal close=decimal(bar,"c");
        if(bar==null) return null;
        java.math.BigDecimal volume=decimal(bar,"v");
        Map<String,Object> payload=new LinkedHashMap<>(); payload.put("feed",provider.stockBarsFeedType()); payload.put("adjustment","raw"); payload.put("bar",bar);
        String raw=mapper.writeValueAsString(payload);
        String sourceId="alpaca:"+security.id()+":"+security.ticker()+":"+date+":"+sha(raw);
        jdbc.update("""
            INSERT INTO daily_prices(security_id,provider,source_record_id,observation_date,currency,market_data_feed,open,high,low,close,volume,raw_payload)
            VALUES(?,'ALPACA',?,?,?,'iex', ?,?,?,?, ?,CAST(? AS jsonb))
            ON CONFLICT(provider,source_record_id) DO NOTHING
            """,security.id(),sourceId,Date.valueOf(date),security.currency(),decimal(bar,"o"),decimal(bar,"h"),decimal(bar,"l"),close,
                volume,raw);
        return new Underlying(close,date,volume);
    }

    static boolean hasCompleteOptionBar(JsonNode bar) {
        if (bar == null || bar.isNull() || timestampAny(bar.path("t").asText(null)) == null) return false;
        for (String field : List.of("o", "h", "l", "c")) {
            java.math.BigDecimal value=decimal(bar,field);
            if (value==null || value.signum()<=0) return false;
        }
        java.math.BigDecimal volume=decimal(bar,"v");
        return volume!=null && volume.signum()>=0;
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
        INSERT INTO eod_provider_collection_state(provider,dataset,security_id,observation_date,status,error_summary,retrieved_at,last_attempted_at)
        VALUES('ALPACA','options',?,?,?, ?,CASE WHEN ? IN ('SUCCEEDED','NO_DATA','FILTERED') THEN now() END,now())
        ON CONFLICT(provider,dataset,security_id,observation_date) DO UPDATE SET status=EXCLUDED.status,error_summary=EXCLUDED.error_summary,
            retrieved_at=EXCLUDED.retrieved_at,last_attempted_at=now()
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
    private record Security(long id,String ticker,String currency){}
    private record Underlying(java.math.BigDecimal close,LocalDate date,java.math.BigDecimal volume){}
}
