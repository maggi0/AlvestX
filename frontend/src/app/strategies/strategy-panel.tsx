"use client";

import { Plus, Play, Trash2 } from "lucide-react";
import { useEffect, useState } from "react";
import "./strategy-builder.css";

type Operator = "GT" | "GTE" | "LT" | "LTE" | "EQ" | "BETWEEN";
type Condition = { metric: string; operator: Operator; value: number; valueTo?: number };
type Strategy = { name: string; conditionOperator: "AND" | "OR"; conditions: Condition[]; holdingSessions: number };
type Metric = { id: string; label: string; category: string; unit: string; available: boolean; description: string };
type Coverage = { contractObservations: number; securitiesWithOptions: number; activeUniverseSecurities: number; observationDates: number; firstObservationDate: string | null; latestObservationDate: string | null; securitiesWithPrices: number };
type Result = { name: string; conditions: Condition[]; conditionOperator: "AND" | "OR"; holdingSessions: number; completedSignals: number; securities: number; averageUnderlyingReturnPercent: number | null; medianUnderlyingReturnPercent: number | null; winRatePercent: number | null; firstSignalDate: string | null; latestSignalDate: string | null };
type Comparison = { results: Result[]; coverage: Coverage; methodology: string };

const initialStrategies: Strategy[] = [
  { name: "Price trend + momentum", conditionOperator: "AND", holdingSessions: 5, conditions: [
    { metric: "price.return_5d_percent", operator: "GT", value: 0 },
    { metric: "technical.sma20_distance_percent", operator: "GT", value: 0 },
  ] },
  { name: "Call OI increase", conditionOperator: "AND", holdingSessions: 5, conditions: [
    { metric: "options.call_oi_change_percent", operator: "GTE", value: 20 },
  ] },
  { name: "Reported insider buying", conditionOperator: "AND", holdingSessions: 5, conditions: [
    { metric: "insider.reported_purchases_30d", operator: "GTE", value: 1 },
  ] },
];

const operators: { value: Operator; label: string }[] = [
  { value: "GT", label: ">" }, { value: "GTE", label: "≥" }, { value: "LT", label: "<" },
  { value: "LTE", label: "≤" }, { value: "EQ", label: "=" }, { value: "BETWEEN", label: "Between" },
];

export default function StrategyPanel() {
  const [strategies, setStrategies] = useState(initialStrategies);
  const [metrics, setMetrics] = useState<Metric[]>([]);
  const [coverage, setCoverage] = useState<Coverage | null>(null);
  const [comparison, setComparison] = useState<Comparison | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");

  useEffect(() => {
    let active = true;
    Promise.all([
      fetch("/api/strategies/coverage", { cache: "no-store" }).then(async (response) => {
        if (!response.ok) throw new Error("Coverage is temporarily unavailable.");
        return response.json() as Promise<Coverage>;
      }),
      fetch("/api/strategies/metrics", { cache: "no-store" }).then(async (response) => {
        if (!response.ok) throw new Error("Strategy metrics are temporarily unavailable.");
        return response.json() as Promise<Metric[]>;
      }),
    ]).then(([coverageData, metricData]) => {
      if (active) { setCoverage(coverageData); setMetrics(metricData); }
    }).catch((reason) => {
      if (active) setError(reason instanceof Error ? reason.message : "Could not load collected-data coverage.");
    });
    return () => { active = false; };
  }, []);

  function updateStrategy(index: number, patch: Partial<Strategy>) {
    setStrategies((current) => current.map((strategy, item) => item === index ? { ...strategy, ...patch } : strategy));
  }

  function updateCondition(strategyIndex: number, conditionIndex: number, patch: Partial<Condition>) {
    setStrategies((current) => current.map((strategy, item) => item === strategyIndex ? {
      ...strategy, conditions: strategy.conditions.map((condition, conditionItem) => conditionItem === conditionIndex ? { ...condition, ...patch } : condition),
    } : strategy));
  }

  async function compare() {
    setLoading(true);
    setError("");
    try {
      const response = await fetch("/api/strategies/compare", {
        method: "POST", headers: { "content-type": "application/json" },
        body: JSON.stringify({ strategies }),
      });
      const data = await response.json();
      if (!response.ok) throw new Error(data.message ?? "Unable to compare strategies.");
      setComparison(data);
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : "Unable to compare strategies.");
    } finally { setLoading(false); }
  }

  function describeCondition(condition: Condition) {
    const metric = metrics.find((item) => item.id === condition.metric);
    const operator = operators.find((item) => item.value === condition.operator)?.label ?? condition.operator;
    const value = condition.operator === "BETWEEN" ? `${format(condition.value)} – ${format(condition.valueTo ?? 0)}` : format(condition.value);
    return `${metric?.label ?? condition.metric} ${operator} ${value}${metric?.unit === "%" ? "%" : metric?.unit === "ratio" ? "×" : ""}`;
  }

  return <>
    <div className="page-heading strategy-page-heading"><div><div className="eyebrow">HISTORICAL SIGNAL RESEARCH</div><h1>Strategy lab</h1><p>Combine archived price, technical, options, and reported insider observations into historical signal rules.</p></div></div>
    <section className="metrics-grid strategy-coverage-grid">
      <article className="metric-card"><div className="metric-title">OPTION OI RECORDS <span>ALPACA</span></div><div className="metric-value">{coverage?.contractObservations.toLocaleString() ?? "—"}</div><div className="metric-foot">Date-stamped selected-contract observations</div></article>
      <article className="metric-card"><div className="metric-title">SEC UNIVERSE COVERED <span>OPTIONS</span></div><div className="metric-value">{coverage ? `${coverage.securitiesWithOptions.toLocaleString()} / ${coverage.activeUniverseSecurities.toLocaleString()}` : "—"}</div><div className="metric-foot">Only securities with archived observations are eligible for those rules</div></article>
      <article className="metric-card"><div className="metric-title">ARCHIVED PRICE COVERAGE <span>DAILY</span></div><div className="metric-value">{coverage?.securitiesWithPrices.toLocaleString() ?? "—"}</div><div className="metric-foot">Price observations across {coverage?.observationDates.toLocaleString() ?? "—"} distinct OI dates</div></article>
    </section>
    <div className="strategy-disclaimer">Research-only signal comparison. Rules evaluate only observations available by each signal date; missing inputs remain unavailable and cannot satisfy a condition. Options metrics cover selected contracts, insider metrics count reported Form 4 codes, and market sentiment is not yet collected. Returns are unadjusted subsequent underlying-share returns, not options P&amp;L, a live portfolio, or investment advice. No orders are placed.</div>
    <section className="panel strategy-builder">
      <div className="panel-header"><div><h2>Build and compare rules</h2><p>Add conditions from collected datasets, combine them with AND or OR, and compare the resulting historical signals.</p></div><button className="primary-button" onClick={() => void compare()} disabled={loading || strategies.length < 2 || metrics.length === 0}><Play size={14}/>{loading ? "Comparing…" : "Compare strategies"}</button></div>
      {strategies.map((strategy, strategyIndex) => <article className="strategy-card" key={strategyIndex}>
        <div className="strategy-card-heading">
          <label><span>STRATEGY NAME</span><input maxLength={80} value={strategy.name} onChange={(event) => updateStrategy(strategyIndex, { name: event.target.value })}/></label>
          <label><span>COMBINE CONDITIONS</span><select value={strategy.conditionOperator} onChange={(event) => updateStrategy(strategyIndex, { conditionOperator: event.target.value as "AND" | "OR" })}><option value="AND">Match all (AND)</option><option value="OR">Match any (OR)</option></select></label>
          <label><span>HOLDING SESSIONS</span><input type="number" min="1" max="60" value={strategy.holdingSessions} onChange={(event) => updateStrategy(strategyIndex, { holdingSessions: Number(event.target.value) })}/></label>
          <button type="button" className="screener-remove" aria-label={`Remove ${strategy.name}`} disabled={strategies.length <= 2} onClick={() => setStrategies((current) => current.filter((_, item) => item !== strategyIndex))}><Trash2 size={15}/></button>
        </div>
        <div className="strategy-conditions">
          {strategy.conditions.map((condition, conditionIndex) => <div className="strategy-condition" key={conditionIndex}>
            <label><span>DATA METRIC</span><select value={condition.metric} onChange={(event) => updateCondition(strategyIndex, conditionIndex, { metric: event.target.value })}>
              {Array.from(new Set(metrics.map((metric) => metric.category))).map((category) => <optgroup key={category} label={category}>
                {metrics.filter((metric) => metric.category === category).map((metric) => <option key={metric.id} value={metric.id} disabled={!metric.available} title={metric.description}>{metric.label}{metric.available ? "" : " · not collected"}</option>)}
              </optgroup>)}
            </select></label>
            <label><span>OPERATOR</span><select value={condition.operator} onChange={(event) => {
              const operator = event.target.value as Operator;
              updateCondition(strategyIndex, conditionIndex, { operator, valueTo: operator === "BETWEEN" ? condition.value : undefined });
            }}>{operators.map((operator) => <option key={operator.value} value={operator.value}>{operator.label}</option>)}</select></label>
            <label><span>{condition.operator === "BETWEEN" ? "FROM" : `VALUE${metrics.find((metric) => metric.id === condition.metric)?.unit === "%" ? " (%)" : ""}`}</span><input type="number" step="any" value={condition.value} onChange={(event) => updateCondition(strategyIndex, conditionIndex, { value: Number(event.target.value) })}/></label>
            {condition.operator === "BETWEEN" && <label><span>TO</span><input type="number" step="any" value={condition.valueTo ?? condition.value} onChange={(event) => updateCondition(strategyIndex, conditionIndex, { valueTo: Number(event.target.value) })}/></label>}
            <button type="button" className="screener-remove" aria-label="Remove condition" disabled={strategy.conditions.length <= 1} onClick={() => updateStrategy(strategyIndex, { conditions: strategy.conditions.filter((_, item) => item !== conditionIndex) })}><Trash2 size={14}/></button>
          </div>)}
          <button type="button" className="text-button strategy-add-condition" disabled={strategy.conditions.length >= 8} onClick={() => updateStrategy(strategyIndex, { conditions: [...strategy.conditions, { metric: "price.return_1d_percent", operator: "GT", value: 0 }] })}><Plus size={13}/>Add condition</button>
        </div>
      </article>)}
      <button type="button" className="secondary-button strategy-add" disabled={strategies.length >= 6} onClick={() => setStrategies((current) => [...current, { name: `Strategy ${current.length + 1}`, conditionOperator: "AND", holdingSessions: 5, conditions: [{ metric: "price.return_1d_percent", operator: "GT", value: 0 }] }])}><Plus size={14}/>Add comparison</button>
      {error && <div className="watchlist-error" role="alert">{error}</div>}
    </section>
    {comparison && <section className="panel strategy-results">
      <div className="panel-header"><div><h2>Historical comparison</h2><p>{comparison.methodology}</p></div></div>
      <div className="table-wrap"><table className="stock-data-table"><thead><tr><th>Strategy</th><th>Signal conditions</th><th>Hold</th><th>Completed signals</th><th>Symbols</th><th>Average share return</th><th>Median share return</th><th>Positive outcomes</th><th>Signal dates</th></tr></thead><tbody>
        {comparison.results.map((result) => <tr key={result.name}><td>{result.name}</td><td>{result.conditions.map(describeCondition).join(` ${result.conditionOperator} `)}</td><td>{result.holdingSessions} sessions</td><td>{result.completedSignals.toLocaleString()}</td><td>{result.securities.toLocaleString()}</td><td>{percent(result.averageUnderlyingReturnPercent)}</td><td>{percent(result.medianUnderlyingReturnPercent)}</td><td>{percent(result.winRatePercent)}</td><td>{result.firstSignalDate ? `${result.firstSignalDate} – ${result.latestSignalDate}` : "—"}</td></tr>)}
        {!comparison.results.some((result) => result.completedSignals > 0) && <tr><td className="review-empty" colSpan={9}>No completed signals match these rules and stored data. Missing or sparse observations are not treated as zero.</td></tr>}
      </tbody></table></div>
      <p className="strategy-footnote">Signal outcomes may overlap and are not combined into a portfolio return. A historical signal requires subsequent stored daily prices for the full holding period; incomplete outcomes are excluded. Results are not a daily-updating portfolio or options P&amp;L.</p>
    </section>}
  </>;
}

function format(value: number) { return new Intl.NumberFormat("en-US", { maximumFractionDigits: 2 }).format(value); }
function percent(value: number | null) { return value == null ? "N/A" : `${format(value)}%`; }