package com.alvestx.marketdata;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Deterministic near-the-money selection with at least one call and put when both are available. */
public final class OptionContractSelector {
    private OptionContractSelector() { }
    public static List<JsonNode> select(List<JsonNode> contracts,double underlying,LocalDate date,int minDte,int maxDte,double strikeBand,int maxContracts) {
        if(underlying<=0 || maxContracts<=0) return List.of();
        Comparator<JsonNode> rank=Comparator.comparingDouble((JsonNode c)->Math.abs(decimal(c.path("strike_price"))-underlying)/underlying)
                .thenComparing((JsonNode c)->-c.path("open_interest").asLong(0));
        List<JsonNode> inWindow=contracts.stream().filter(c->c.path("expiration_date").isTextual()&&validNumber(c.path("strike_price")))
                .filter(c -> decimal(c.path("strike_price")) > 0)
                .filter(c->{long dte=ChronoUnit.DAYS.between(date,LocalDate.parse(c.path("expiration_date").asText()));return dte>=minDte&&dte<=maxDte;})
                .toList();
        List<JsonNode> eligible=inWindow.stream().filter(c->Math.abs(decimal(c.path("strike_price"))-underlying)/underlying<=strikeBand).sorted(rank).toList();
        List<JsonNode> selected=new ArrayList<>();
        for(String type:List.of("call","put")) eligible.stream().filter(c->type.equalsIgnoreCase(c.path("type").asText()))
                .findFirst().ifPresent(selected::add);
        // Keep one capacity slot for unusually large open interest outside the normal moneyness band when it exists.
        if(maxContracts>=3){long typicalOi=eligible.stream().mapToLong(c->c.path("open_interest").asLong(0)).max().orElse(0);
            inWindow.stream().filter(c->Math.abs(decimal(c.path("strike_price"))-underlying)/underlying>strikeBand)
                    .filter(c->c.path("open_interest").asLong(0)>=Math.max(100,typicalOi/4)).max(Comparator.comparingLong(c->c.path("open_interest").asLong(0)))
                    .ifPresent(selected::add);}
        eligible.stream().filter(c->!selected.contains(c)).limit(Math.max(0,maxContracts-selected.size())).forEach(selected::add);
        return selected.stream().limit(maxContracts).toList();
    }

    private static double decimal(JsonNode value) {
        if (value == null || value.isNull()) return Double.NaN;
        try { return value.isNumber() ? value.doubleValue() : Double.parseDouble(value.asText()); }
        catch (NumberFormatException ignored) { return Double.NaN; }
    }
    private static boolean validNumber(JsonNode value) { return Double.isFinite(decimal(value)); }
}
