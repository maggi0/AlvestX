package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class OptionContractSelectorTest {
    private final ObjectMapper mapper=new ObjectMapper();
    @Test void selectsBothSidesNearUnderlyingAndHonorsDteAndCapacity() throws Exception {
        List<com.fasterxml.jackson.databind.JsonNode> contracts=List.of(
          contract("C-near","call",101,"2027-01-15",5),contract("P-near","put",99,"2027-01-15",4),
          contract("C-far","call",140,"2027-01-15",99),contract("P-soon","put",100,"2026-12-08",20));
        var selected=OptionContractSelector.select(contracts,100,LocalDate.of(2026,12,6),7,90,0.2,2);
        assertThat(selected).extracting(n->n.path("symbol").asText()).containsExactlyInAnyOrder("C-near","P-near");
    }
    @Test void acceptsAlpacaStrikePricesEncodedAsStrings() throws Exception {
        List<com.fasterxml.jackson.databind.JsonNode> contracts=List.of(
          mapper.readTree("{\"symbol\":\"AAPL270115C00100000\",\"expiration_date\":\"2027-01-15\",\"strike_price\":\"100\",\"type\":\"call\",\"open_interest\":\"250\"}"),
          mapper.readTree("{\"symbol\":\"AAPL270115P00100000\",\"expiration_date\":\"2027-01-15\",\"strike_price\":\"100\",\"type\":\"put\",\"open_interest\":\"300\"}"));
        var selected=OptionContractSelector.select(contracts,100.0,LocalDate.parse("2026-12-04"),7,90,0.2,80);
        assertThat(selected).hasSize(2);
    }
    private com.fasterxml.jackson.databind.JsonNode contract(String symbol,String type,double strike,String expiration,int oi)throws Exception{
        return mapper.readTree("{\"symbol\":\""+symbol+"\",\"type\":\""+type+"\",\"strike_price\":"+strike+",\"expiration_date\":\""+expiration+"\",\"open_interest\":"+oi+"}");
    }
}
