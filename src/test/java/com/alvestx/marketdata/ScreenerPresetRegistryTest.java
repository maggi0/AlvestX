package com.alvestx.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ScreenerPresetRegistryTest {
    @Test
    void exposesNamedPresetsAndOnlyEnablesCriteriaBackedByCurrentMetrics() {
        ScreenerMetricRegistry metrics = new ScreenerMetricRegistry();
        ScreenerFilterCompiler compiler = new ScreenerFilterCompiler(metrics);
        var presets = new ScreenerPresetRegistry().all();

        assertThat(presets).hasSize(10);
        assertThat(presets).extracting(ScreenerPresetRegistry.Preset::name).containsExactly(
                "High Growth + Improving Margins", "Profitable Small Caps", "High FCF Yield",
                "Strong Balance Sheet + Growth", "Insider Buying", "Low Valuation + Positive Growth",
                "High Revenue Growth + Low Dilution", "Founder-Led Growth Companies",
                "Improving Profitability", "Emerging Technology Companies");
        assertThat(presets).filteredOn(ScreenerPresetRegistry.Preset::available).hasSize(2);
        presets.stream().filter(ScreenerPresetRegistry.Preset::available)
                .forEach(preset -> assertThat(compiler.compile(preset.definition().filters()).sql()).isNotBlank());
        assertThat(presets).filteredOn(preset -> !preset.available())
                .allSatisfy(preset -> assertThat(preset.unavailableReason()).isNotBlank());
    }
}