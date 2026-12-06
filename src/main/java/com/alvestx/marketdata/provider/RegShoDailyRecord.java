package com.alvestx.marketdata.provider;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.LocalDate;

/** Typed projection of the fields published by FINRA's regShoDaily dataset. */
public record RegShoDailyRecord(LocalDate tradeDate,String ticker,BigDecimal shortVolume,
        BigDecimal shortExemptVolume,BigDecimal totalVolume,String marketCode,String reportingFacility,JsonNode raw) {
    public static RegShoDailyRecord from(JsonNode row) {
        String symbol=text(row,"securitiesInformationProcessorSymbolIdentifier");
        String date=text(row,"tradeReportDate");
        if(symbol==null||symbol.isBlank()||date==null||date.isBlank())throw new IllegalArgumentException("FINRA regShoDaily record is missing ticker or tradeReportDate");
        return new RegShoDailyRecord(LocalDate.parse(date),symbol,decimal(row,"shortParQuantity"),decimal(row,"shortExemptParQuantity"),
                decimal(row,"totalParQuantity"),text(row,"marketCode"),text(row,"reportingFacilityCode"),row.deepCopy());
    }
    private static String text(JsonNode row,String field){return row.path(field).isMissingNode()||row.path(field).isNull()?null:row.path(field).asText();}
    private static BigDecimal decimal(JsonNode row,String field){JsonNode value=row.path(field);if(value.isMissingNode()||value.isNull())return null;try{return value.isNumber()?value.decimalValue():new BigDecimal(value.asText());}catch(NumberFormatException e){throw new IllegalArgumentException("FINRA regShoDaily field is not numeric: "+field);}}
}
