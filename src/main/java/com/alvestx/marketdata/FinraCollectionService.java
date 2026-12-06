package com.alvestx.marketdata;

import com.alvestx.marketdata.provider.FinraShortInterestProvider;
import com.alvestx.marketdata.provider.FinraShortSaleVolumeProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Date;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Separate end-of-day ingestion paths for facility-level REG SHO volume and periodic short interest. */
@Service
public class FinraCollectionService {
    private static final Logger log=LoggerFactory.getLogger(FinraCollectionService.class);
    private final JdbcTemplate jdbc; private final FinraShortSaleVolumeProvider volumeProvider; private final FinraShortInterestProvider interestProvider;
    private final UsEquityTradingCalendar calendar; private final IngestionAuditService audit; private final ObjectMapper mapper;
    private final java.time.Clock clock; private final java.time.Duration availabilityBuffer; private final int interestLookbackDays;
    public FinraCollectionService(JdbcTemplate jdbc,FinraShortSaleVolumeProvider volumeProvider,FinraShortInterestProvider interestProvider,
            UsEquityTradingCalendar calendar,IngestionAuditService audit,ObjectMapper mapper,java.time.Clock clock,
            @Value("${ingestion.eod.availability-buffer:PT5H}") java.time.Duration availabilityBuffer,
            @Value("${providers.finra.short-interest-lookback-days:120}") int interestLookbackDays){
        this.jdbc=jdbc;this.volumeProvider=volumeProvider;this.interestProvider=interestProvider;this.calendar=calendar;this.audit=audit;this.mapper=mapper;this.clock=clock;this.availabilityBuffer=availabilityBuffer;this.interestLookbackDays=interestLookbackDays;
    }

    public void collectDailyVolume(){
        if(!volumeProvider.isConfigured()){long r=audit.start("FINRA","reg-sho-daily");audit.finish(r,"SKIPPED",0,0,"FINRA_API_CLIENT_ID and FINRA_API_CLIENT_SECRET are not configured");log.warn("Skipping FINRA daily short-sale-volume collection: API client credentials are not configured");return;}
        Date target=latestReadyDate();if(target==null)return; java.time.LocalDate date=target.toLocalDate();
        List<Security> active=active();long run=audit.start("FINRA","reg-sho-daily-"+date);int inserted=0,checked=0;boolean pendingPublication=false;List<String> errors=new ArrayList<>();List<String> pendingDetails=new ArrayList<>();
        if(active.isEmpty())log.info("Skipping FINRA daily volume requests: no active watchlist securities; targetDate={}",date);
        log.info("Starting FINRA daily short-sale-volume collection targetDate={} activeSecurities={}",date,active.size());
        for(Security security:active){checked++;
          List<java.time.LocalDate> dates=jdbc.query("""
            SELECT observation_date FROM eod_provider_collection_state WHERE provider='FINRA' AND dataset='short-sale-volume'
              AND security_id=? AND status IN ('PENDING','FAILED') AND observation_date>=?
            UNION SELECT ? ORDER BY observation_date
            """,(rs,n)->rs.getDate(1).toLocalDate(),security.id(),Date.valueOf(date.minusDays(7)),target);
          for(java.time.LocalDate observationDate:dates)try{
            Date observationSqlDate=Date.valueOf(observationDate);
            Boolean done=jdbc.query("SELECT status IN ('SUCCEEDED','NO_DATA') FROM eod_provider_collection_state WHERE provider='FINRA' AND dataset='short-sale-volume' AND security_id=? AND observation_date=?",rs->rs.next()?rs.getBoolean(1):false,security.id(),observationSqlDate);
            if(Boolean.TRUE.equals(done))continue;
            state("short-sale-volume",security.id(),observationDate,"PENDING",null);
            List<com.alvestx.marketdata.provider.RegShoDailyRecord> rows=volumeProvider.dailyRows(security.ticker(),observationDate.toString());
            log.info("FINRA daily volume response ticker={} tradingDate={} facilityRows={}",security.ticker(),observationDate,rows.size());
            for(var row:rows)inserted+=saveVolume(security,row,observationDate);
            if(!rows.isEmpty())state("short-sale-volume",security.id(),observationDate,"SUCCEEDED",null);
            else {pendingPublication=true;String detail=security.ticker()+" "+observationDate+": FINRA daily volume not published or returned no rows; left pending for retry";pendingDetails.add(detail);log.info("FINRA daily short-sale-volume data is not published yet ticker={} tradingDate={}; leaving pending for retry",security.ticker(),observationDate);} // Empty responses stay pending while publication may be delayed.
          }catch(Exception e){String msg=safe(e);errors.add(security.ticker()+" "+observationDate+": "+msg);state("short-sale-volume",security.id(),observationDate,"FAILED",msg);log.error("FINRA daily short-sale-volume request failed ticker={} tradingDate={} reason={}",security.ticker(),observationDate,msg);}}
        String status=errors.isEmpty()&&!pendingPublication?"SUCCEEDED":checked==errors.size()&&!pendingPublication?"FAILED":"PARTIAL";
        List<String> details=new ArrayList<>(errors);details.addAll(pendingDetails);
        audit.finish(run,status,checked,inserted,String.join("\n",details));
        log.info("Finished FINRA daily short-sale-volume run={} targetDate={} status={} checked={} inserted={} pendingPublication={} errors={}",run,date,status,checked,inserted,pendingPublication,errors.size());
    }

    public void checkShortInterest(){
        if(!interestProvider.isConfigured()){long r=audit.start("FINRA","short-interest");audit.finish(r,"SKIPPED",0,0,"FINRA_API_CLIENT_ID and FINRA_API_CLIENT_SECRET are not configured");log.warn("Skipping FINRA short-interest collection: API client credentials are not configured");return;}
        List<Security> active=active();long run=audit.start("FINRA","short-interest");int inserted=0,checked=0;List<String> errors=new ArrayList<>();
        String from=java.time.LocalDate.now(clock.withZone(java.time.ZoneId.of("America/New_York"))).minusDays(interestLookbackDays).toString();
        log.info("Starting FINRA short-interest update settlementDateFrom={} activeSecurities={}",from,active.size());
        int otcRowsIgnored=0,rowsReceived=0,listedRows=0;
        for(Security security:active){checked++;try{
            List<com.alvestx.marketdata.provider.ConsolidatedShortInterestRecord> rows=interestProvider.recentRows(security.ticker(),from);
            rowsReceived+=rows.size();
            log.info("FINRA short-interest response ticker={} settlementDateFrom={} rows={}",security.ticker(),from,rows.size());
            for(var row:rows){
                // Consolidated dataset includes OTC rows. Only rows with an explicitly listed market class are accepted.
                String marketClass=row.marketClass();if(marketClass==null||marketClass.isBlank()||marketClass.equalsIgnoreCase("OTC")){otcRowsIgnored++;continue;}
                listedRows++;
                inserted+=saveInterest(security,row,marketClass);
            }
        }catch(Exception e){String msg=safe(e);errors.add(security.ticker()+": "+msg);log.error("FINRA short-interest request failed ticker={} reason={}",security.ticker(),msg);}}
        String details=errors.isEmpty()?(inserted==0?"No new short-interest records inserted; returnedRows="+rowsReceived+", listedRows="+listedRows+", ignoredOtcOrUnclassified="+otcRowsIgnored:null):String.join("\n",errors);
        audit.finish(run,errors.isEmpty()?"SUCCEEDED":checked==errors.size()?"FAILED":"PARTIAL",checked,inserted,details);
        log.info("Finished FINRA short-interest run={} checked={} inserted={} ignoredOtcOrUnclassified={} errors={}",run,checked,inserted,otcRowsIgnored,errors.size());
    }

    private int saveVolume(Security s,com.alvestx.marketdata.provider.RegShoDailyRecord row,java.time.LocalDate date)throws Exception{
        if(!s.ticker().equalsIgnoreCase(row.ticker())||!date.equals(row.tradeDate()))throw new IllegalArgumentException("FINRA regShoDaily returned mismatched ticker or trade date");
        java.math.BigDecimal shortV=row.shortVolume(), exempt=row.shortExemptVolume(), total=row.totalVolume();
        String market=row.marketCode(),facility=row.reportingFacility();if(market==null)market="UNKNOWN";if(facility==null)facility="UNKNOWN";
        String raw=mapper.writeValueAsString(row.raw()),id=sha(s.ticker()+":"+date+":"+market+":"+facility+":"+raw);
        return jdbc.update("""
          INSERT INTO daily_short_sale_volume(security_id,provider,trading_date,market_code,reporting_facility,source_record_id,short_volume,short_exempt_volume,total_volume,short_volume_ratio,short_exempt_ratio,raw_payload)
          VALUES (?,'FINRA',?,?,?,?,?,?,?,?,?,CAST(? AS jsonb)) ON CONFLICT(provider,source_record_id) DO NOTHING
          """,s.id(),Date.valueOf(date),market,facility,id,shortV,exempt,total,ratio(shortV,total),ratio(exempt,total),raw);
    }

    private int saveInterest(Security s,com.alvestx.marketdata.provider.ConsolidatedShortInterestRecord row,String marketClass)throws Exception{
        if(!s.ticker().equalsIgnoreCase(row.ticker()))throw new IllegalArgumentException("FINRA consolidatedShortInterest returned a mismatched ticker");
        java.math.BigDecimal current=row.currentShares(),previous=row.previousShares();
        java.math.BigDecimal change=row.changeShares();
        if(change==null&&current!=null&&previous!=null)change=current.subtract(previous);
        java.math.BigDecimal changePercent=row.changePercent();
        if(changePercent==null&&change!=null&&previous!=null&&previous.signum()!=0)changePercent=change.multiply(java.math.BigDecimal.valueOf(100)).divide(previous,8,java.math.RoundingMode.HALF_UP);
        java.time.LocalDate date=row.settlementDate();String raw=mapper.writeValueAsString(row.raw()),id=sha(s.ticker()+":"+date+":"+marketClass+":"+raw);
        return jdbc.update("""
          INSERT INTO short_interest_observations(security_id,provider,settlement_date,publication_date,source_record_id,market_class_code,exchange_code,
            current_short_interest,previous_short_interest,change_shares,change_percent,average_daily_volume,days_to_cover,revision_flag,raw_payload)
          VALUES (?,'FINRA',?,NULL,?,?,?,?,?,?,?,?,?,?,CAST(? AS jsonb)) ON CONFLICT(provider,source_record_id) DO NOTHING
          """,s.id(),Date.valueOf(date),id,marketClass,row.exchangeCode(),current,
                previous,change,changePercent,row.averageDailyVolume(),row.daysToCover(),row.revisionFlag(),raw);
    }

    private Date latestReadyDate(){return Date.valueOf(EodCollectionSchedule.latestEligibleTradingDate(clock,calendar,availabilityBuffer));}
    private List<Security> active(){return jdbc.query("SELECT s.id,s.ticker FROM watchlist_items w JOIN securities s ON s.id=w.security_id WHERE w.active=true ORDER BY s.ticker",(rs,n)->new Security(rs.getLong(1),rs.getString(2)));}
    private void state(String dataset,long id,java.time.LocalDate date,String status,String error){jdbc.update("""
      INSERT INTO eod_provider_collection_state(provider,dataset,security_id,observation_date,status,error_summary,retrieved_at)
      VALUES('FINRA',?,?,?, ?,?,CASE WHEN ?='SUCCEEDED' THEN now() END)
      ON CONFLICT(provider,dataset,security_id,observation_date) DO UPDATE SET status=EXCLUDED.status,error_summary=EXCLUDED.error_summary,retrieved_at=EXCLUDED.retrieved_at
      """,dataset,id,Date.valueOf(date),status,error,status);}
    private static java.math.BigDecimal ratio(java.math.BigDecimal x,java.math.BigDecimal y){return x==null||y==null||y.signum()==0?null:x.divide(y,10,java.math.RoundingMode.HALF_UP);}
    private static java.math.BigDecimal decimal(JsonNode n,String k){return n.path(k).isMissingNode()||n.path(k).isNull()?null:n.path(k).decimalValue();}
    private static String text(JsonNode n,String k){return n.path(k).isMissingNode()||n.path(k).isNull()?null:n.path(k).asText();}
    private static String sha(String x)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(x.getBytes(StandardCharsets.UTF_8)));}
    private static String safe(Exception e){return e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();}
    private record Security(long id,String ticker){}
}
