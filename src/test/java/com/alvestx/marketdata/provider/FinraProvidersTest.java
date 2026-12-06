package com.alvestx.marketdata.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

class FinraProvidersTest {
    private final ObjectMapper mapper=new ObjectMapper();
    @Test void shortSaleVolumeUsesRegShoDailyAndKeepsFacilityRows() throws Exception {
        ProviderHttp http=mock(ProviderHttp.class);
        when(http.post(eq("FINRA"),contains("oauth2/access_token"),eq("oauth-token"),anyMap(),isNull()))
                .thenReturn(mapper.readTree("{\"access_token\":\"token\",\"expires_in\":3600}"));
        when(http.get(eq("FINRA"),contains("metadata/group/otcMarket/name/regShoDaily"),eq("metadata-regShoDaily"),anyMap()))
                .thenReturn(mapper.readTree("{\"fields\":[{\"name\":\"tradeReportDate\"},{\"name\":\"securitiesInformationProcessorSymbolIdentifier\"},{\"name\":\"shortParQuantity\"},{\"name\":\"shortExemptParQuantity\"},{\"name\":\"totalParQuantity\"},{\"name\":\"marketCode\"},{\"name\":\"reportingFacilityCode\"}]}"));
        JsonNode rowsPayload=mapper.readTree("[{\"tradeReportDate\":\"2026-12-04\",\"securitiesInformationProcessorSymbolIdentifier\":\"AAPL\",\"reportingFacilityCode\":\"ADF\",\"shortParQuantity\":100,\"totalParQuantity\":200},{\"tradeReportDate\":\"2026-12-04\",\"securitiesInformationProcessorSymbolIdentifier\":\"AAPL\",\"reportingFacilityCode\":\"TRF\",\"shortParQuantity\":30,\"totalParQuantity\":80}]");
        when(http.postDetailed(eq("FINRA"),contains("regShoDaily"),eq("query-regShoDaily"),anyMap(),any(),eq("AAPL")))
                .thenAnswer(call->{@SuppressWarnings("unchecked") Map<String,Object> body=(Map<String,Object>)call.getArgument(4);JsonNode page=((Number)body.get("offset")).intValue()==0?rowsPayload:mapper.readTree("[]");return new ProviderHttp.ProviderResponse(page,new HttpHeaders(),200,4,page.toString().length(),"test-id",1);});
        FinraQueryClient client=new FinraQueryClient(http,"client","secret","https://api.finra.org","https://ews.fip.finra.org/fip/rest/ews/oauth2/access_token","auto","1");
        var rows=new FinraShortSaleVolumeProvider(client).dailyRows("AAPL","2026-12-04");
        assertThat(rows).hasSize(2);
        assertThat(rows).extracting(RegShoDailyRecord::reportingFacility).containsExactly("ADF","TRF");
        verify(http).postDetailed(eq("FINRA"),contains("regShoDaily"),eq("query-regShoDaily"),argThat((Map<String,String> h)->h.get("Authorization").equals("Bearer token")&&h.get("Data-Version").equals("1")),any(),eq("AAPL"));
    }

    @Test void shortInterestQueriesConsolidatedDatasetWithSettlementWindow() throws Exception {
        ProviderHttp http=mock(ProviderHttp.class);
        when(http.post(eq("FINRA"),contains("oauth2/access_token"),eq("oauth-token"),anyMap(),isNull()))
                .thenReturn(mapper.readTree("{\"access_token\":\"token\",\"expires_in\":3600}"));
        when(http.get(eq("FINRA"),contains("metadata/group/otcMarket/name/consolidatedShortInterest"),eq("metadata-consolidatedShortInterest"),anyMap()))
                .thenReturn(mapper.readTree("{\"fields\":[{\"name\":\"accountingYearMonthNumber\"},{\"name\":\"symbolCode\"},{\"name\":\"marketClassCode\"},{\"name\":\"currentShortPositionQuantity\"},{\"name\":\"previousShortPositionQuantity\"},{\"name\":\"averageDailyVolumeQuantity\"},{\"name\":\"daysToCoverQuantity\"},{\"name\":\"revisionFlag\"},{\"name\":\"changePercent\"},{\"name\":\"changePreviousNumber\"},{\"name\":\"settlementDate\"},{\"name\":\"issuerServicesGroupExchangeCode\"},{\"name\":\"issueName\"}]}"));
        JsonNode response=mapper.readTree("[{\"symbolCode\":\"AAPL\",\"marketClassCode\":\"NNM\",\"settlementDate\":\"2026-11-30\",\"currentShortPositionQuantity\":50}]");
        when(http.postDetailed(eq("FINRA"),contains("consolidatedShortInterest"),eq("query-consolidatedShortInterest"),anyMap(),any(),eq("AAPL")))
                .thenAnswer(call->{@SuppressWarnings("unchecked") Map<String,Object> body=(Map<String,Object>)call.getArgument(4);JsonNode page=((Number)body.get("offset")).intValue()==0?response:mapper.readTree("[]");return new ProviderHttp.ProviderResponse(page,new HttpHeaders(),200,4,page.toString().length(),"test-id",1);});
        var rows=new FinraShortInterestProvider(new FinraQueryClient(http,"client","secret","https://api.finra.org","https://auth","auto","1"))
                .recentRows("AAPL","2026-08-01");
        assertThat(rows.getFirst().currentShares()).isEqualByComparingTo("50");
        verify(http).postDetailed(eq("FINRA"),contains("consolidatedShortInterest"),eq("query-consolidatedShortInterest"),anyMap(),argThat(body->{
            @SuppressWarnings("unchecked") Map<String,Object> request=(Map<String,Object>)body;
            @SuppressWarnings("unchecked") List<Map<String,Object>> filters=(List<Map<String,Object>>)request.get("compareFilters");
            return filters.stream().anyMatch(f->f.get("fieldName").equals("settlementDate")&&f.get("compareType").equals("greater"));
        }),eq("AAPL"));
    }
}
