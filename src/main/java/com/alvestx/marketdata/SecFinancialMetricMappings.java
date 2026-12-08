package com.alvestx.marketdata;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "providers.sec.financial-metrics")
public class SecFinancialMetricMappings {
    private Map<String, String> concepts = new LinkedHashMap<>();

    public Map<String, String> getConcepts() { return concepts; }

    public void setConcepts(Map<String, String> concepts) {
        this.concepts = concepts == null ? new LinkedHashMap<>() : new LinkedHashMap<>(concepts);
    }
}