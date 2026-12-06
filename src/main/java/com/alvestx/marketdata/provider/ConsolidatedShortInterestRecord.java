package com.alvestx.marketdata.provider;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.LocalDate;

/** Typed projection of FINRA consolidated short-interest fields, including source revisions. */
public record ConsolidatedShortInterestRecord(LocalDate settlementDate,String ticker,String issueName,String marketClass,
        String exchangeCode,BigDecimal currentShares,BigDecimal previousShares,BigDecimal averageDailyVolume,
        BigDecimal daysToCover,BigDecimal changePercent,BigDecimal changeShares,String revisionFlag,JsonNode raw) {
    public static ConsolidatedShortInterestRecord from(JsonNode row) {
        String symbol=text(row,"symbolCode"),date=text(row,"settlementDate");
        if(symbol==null||symbol.isBlank()||date==null||date.isBlank())throw new IllegalArgumentException("FINRA consolidatedShortInterest record is missing symbolCode or settlementDate");
        return new ConsolidatedShortInterestRecord(LocalDate.parse(date),symbol,text(row,"issueName"),text(row,"marketClassCode"),
                text(row,"issuerServicesGroupExchangeCode"),decimal(row,"currentShortPositionQuantity"),decimal(row,"previousShortPositionQuantity"),
                decimal(row,"averageDailyVolumeQuantity"),decimal(row,"daysToCoverQuantity"),decimal(row,"changePercent"),
                decimal(row,"changePreviousNumber"),text(row,"revisionFlag"),row.deepCopy());
    }
    private static String text(JsonNode row,String field){return row.path(field).isMissingNode()||row.path(field).isNull()?null:row.path(field).asText();}
    private static BigDecimal decimal(JsonNode row,String field){JsonNode value=row.path(field);if(value.isMissingNode()||value.isNull())return null;try{return value.isNumber()?value.decimalValue():new BigDecimal(value.asText());}catch(NumberFormatException e){throw new IllegalArgumentException("FINRA consolidatedShortInterest field is not numeric: "+field);}}
}
