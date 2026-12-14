"use client";

import { ChevronLeft, ChevronRight, ExternalLink, Plus, Play, Trash2 } from "lucide-react";
import { useEffect, useState } from "react";
import "./strategy-builder.css";
import "./strategy-discovery.css";

type Operator = "GT" | "GTE" | "LT" | "LTE" | "EQ" | "BETWEEN";
type Condition = { metric: string; operator: Operator; value: number; valueTo?: number };
type Strategy = { name: string; conditionOperator: "AND" | "OR"; conditions: Condition[]; holdingSessions: number };
type Metric = { id: string; label: string; category: string; unit: string; available: boolean; description: string };
type Coverage = { contractObservations: number; securitiesWithOptions: number; activeUniverseSecurities: number; observationDates: number; firstObservationDate: string | null; latestObservationDate: string | null; securitiesWithPrices: number };
type Candidate = { securityId: number; ticker: string; exchange: string; companyName: string; currency: string | null; signalDate: string; latestClose: number; signalValues: Record<string, number | null> };
type Result = { name: string; conditions: Condition[]; conditionOperator: "AND" | "OR"; holdingSessions: number; completedSignals: number; securities: number; averageUnderlyingReturnPercent: number | null; medianUnderlyingReturnPercent: number | null; winRatePercent: number | null; firstSignalDate: string | null; latestSignalDate: string | null; qualifyingStockCount: number; candidatePage: number; candidatePageSize: number; qualifyingStocks: Candidate[] };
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
  const [selectedMatchStrategy, setSelectedMatchStrategy] = useState("");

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
    setComparison(null);
    setStrategies((current) => current.map((strategy, item) => item === index ? { ...strategy, ...patch } : strategy));
  }

  function updateCondition(strategyIndex: number, conditionIndex: number, patch: Partial<Condition>) {
    setComparison(null);
    setStrategies((current) => current.map((strategy, item) => item === strategyIndex ? {
      ...strategy, conditions: strategy.conditions.map((condition, conditionItem) => conditionItem === conditionIndex ? { ...condition, ...patch } : condition),
    } : strategy));
  }

  async function compare(page = 0, preferredStrategyName?: string) {
    setLoading(true);
    setError("");
    try {
      const response = await fetch("/api/strategies/compare", {
        method: "POST", headers: { "content-type": "application/json" },
        body: JSON.stringify({ strategies, candidatePage: page, candidatePageSize: 25 }),
      });
      const data = await response.json();
      if (!response.ok) throw new Error(data.message ?? "Unable to compare strategies.");
      setComparison(data);
      setSelectedMatchStrategy((current) => preferredStrategyName ?? (data.results?.some((result: Result) => result.name === current)
        ? current : data.results?.[0]?.name ?? ""));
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

  function clearResults() {
    setComparison(null);
  }

  const selectedResult = comparison?.results.find((result) => result.name === selectedMatchStrategy) ?? comparison?.results[0] ?? null;

  return <>
    <div className="page-heading strategy-page-heading"><div><div className="eyebrow">STOCK DISCOVERY + SIGNAL RESEARCH</div><h1>Strategy lab</h1><p>Find securities that match your rules using their latest collected data, then compare historical outcomes separately.</p></div></div>
    <nav className="strategy-quick-nav" aria-label="Strategy Lab sections">
      <a href="#strategy-builder">Build rules</a><a href="#qualifying-stocks">Matching stocks</a><a href="#historical-comparison">Historical comparison</a><a href="/screener">Stock screener <ExternalLink size={12}/></a>
    </nav>
    <section className="metrics-grid strategy-coverage-grid">
      <article className="metric-card"><div className="metric-title">OPTION OI RECORDS <span>ALPACA</span></div><div className="metric-value">{coverage?.contractObservations.toLocaleString() ?? "—"}</div><div className="metric-foot">Date-stamped selected-contract observations</div></article>
      <article className="metric-card"><div className="metric-title">SEC UNIVERSE COVERED <span>OPTIONS</span></div><div className="metric-value">{coverage ? `${coverage.securitiesWithOptions.toLocaleString()} / ${coverage.activeUniverseSecurities.toLocaleString()}` : "—"}</div><div className="metric-foot">Only securities with archived observations are eligible for those rules</div></article>
      <article className="metric-card"><div className="metric-title">ARCHIVED PRICE COVERAGE <span>DAILY</span></div><div className="metric-value">{coverage?.securitiesWithPrices.toLocaleString() ?? "—"}</div><div className="metric-foot">Price observations across {coverage?.observationDates.toLocaleString() ?? "—"} distinct OI dates</div></article>
    </section>
    <div className="strategy-disclaimer">Research-only discovery. Matches use each security’s latest available stored signal date, which can be older than today; the date is shown for every result. Missing inputs remain unavailable and cannot satisfy a condition. Historical returns are underlying-share returns, not options P&amp;L, a live portfolio, or investment advice. No orders are placed.</div>
    <section className="panel strategy-builder" id="strategy-builder">
      <div className="panel-header"><div><h2>Define your strategies</h2><p>Combine collected price, technical, options and reported-insider metrics with AND or OR.</p></div><button className="primary-button" onClick={() => void compare()} disabled={loading || strategies.length < 2 || metrics.length === 0}><Play size={14}/>{loading ? "Finding stocks…" : "Find stocks & compare"}</button></div>
      {strategies.map((strategy, strategyIndex) => <article className="strategy-card" key={strategyIndex}>
        <div className="strategy-card-heading">
          <label><span>STRATEGY NAME</span><input maxLength={80} value={strategy.name} onChange={(event) => updateStrategy(strategyIndex, { name: event.target.value })}/></label>
          <label><span>COMBINE CONDITIONS</span><select value={strategy.conditionOperator} onChange={(event) => updateStrategy(strategyIndex, { conditionOperator: event.target.value as "AND" | "OR" })}><option value="AND">Match all (AND)</option><option value="OR">Match any (OR)</option></select></label>
          <label><span>HOLDING SESSIONS</span><input type="number" min="1" max="60" value={strategy.holdingSessions} onChange={(event) => updateStrategy(strategyIndex, { holdingSessions: Number(event.target.value) })}/></label>
          <button type="button" className="screener-remove" aria-label={`Remove ${strategy.name}`} disabled={strategies.length <= 2} onClick={() => { clearResults(); setStrategies((current) => current.filter((_, item) => item !== strategyIndex)); }}><Trash2 size={15}/></button>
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
      <button type="button" className="secondary-button strategy-add" disabled={strategies.length >= 6} onClick={() => { clearResults(); setStrategies((current) => [...current, { name: `Strategy ${current.length + 1}`, conditionOperator: "AND", holdingSessions: 5, conditions: [{ metric: "price.return_1d_percent", operator: "GT", value: 0 }] }]); }}><Plus size={14}/>Add strategy</button>
      {error && <div className="watchlist-error" role="alert">{error}</div>}
    </section>
    {comparison && <>
      <section className="panel strategy-results strategy-discovery-results" id="qualifying-stocks">
        <div className="panel-header"><div><h2>Stocks matching your strategies</h2><p>Each symbol is evaluated on its latest collected signal date. A match is a screening result, not a recommendation.</p></div></div>
        <div className="strategy-match-tabs" role="tablist" aria-label="Strategy matches">
          {comparison.results.map((result) => <button key={result.name} type="button" role="tab" aria-selected={selectedResult?.name === result.name} className={selectedResult?.name === result.name ? "selected" : ""} onClick={() => { setSelectedMatchStrategy(result.name); if (result.candidatePage !== 0) void compare(0, result.name); }}>
            {result.name}<span>{result.qualifyingStockCount.toLocaleString()}</span>
          </button>)}
        </div>
        {selectedResult && <>
          <div className="strategy-match-summary"><strong>{selectedResult.qualifyingStockCount.toLocaleString()} matching {selectedResult.qualifyingStockCount === 1 ? "stock" : "stocks"}</strong><span>{selectedResult.conditions.map(describeCondition).join(` ${selectedResult.conditionOperator} `)}</span></div>
          <div className="table-wrap"><table className="stock-data-table strategy-candidate-table"><thead><tr><th>Ticker</th><th>Exchange</th><th>Company</th><th>Latest signal date</th><th>Last archived close</th>{selectedResult.conditions.map((condition, index) => <th key={`${condition.metric}-${index}`}>{metrics.find((metric) => metric.id === condition.metric)?.label ?? condition.metric}</th>)}</tr></thead><tbody>
            {selectedResult.qualifyingStocks.map((candidate) => <tr key={candidate.securityId}>
              <td><a className="strategy-candidate-ticker" href={`/stocks/${candidate.securityId}`}>{candidate.ticker}</a></td><td>{candidate.exchange}</td><td>{candidate.companyName}</td><td>{candidate.signalDate}</td>
              <td>{displayPrice(candidate.latestClose, candidate.currency)}</td>
              {selectedResult.conditions.map((condition, index) => <td key={`${condition.metric}-${index}`}>{displayMetric(candidate.signalValues[condition.metric], metrics.find((metric) => metric.id === condition.metric)?.unit)}</td>)}
            </tr>)}
            {!selectedResult.qualifyingStocks.length && <tr><td className="review-empty" colSpan={5 + selectedResult.conditions.length}>{selectedResult.qualifyingStockCount === 0 ? "No stocks currently match this strategy using their latest available stored signal data." : "No stocks are on this page. Use the previous-page control to view matches."}</td></tr>}
          </tbody></table></div>
          <div className="strategy-pagination"><span>{selectedResult.qualifyingStockCount === 0 ? "No matches" : `Showing ${selectedResult.candidatePage * selectedResult.candidatePageSize + 1}–${Math.min((selectedResult.candidatePage + 1) * selectedResult.candidatePageSize, selectedResult.qualifyingStockCount)} of ${selectedResult.qualifyingStockCount.toLocaleString()}`}</span><div><button type="button" className="secondary-button" disabled={loading || selectedResult.candidatePage === 0} onClick={() => void compare(selectedResult.candidatePage - 1)}><ChevronLeft size={14}/>Previous</button><button type="button" className="secondary-button" disabled={loading || (selectedResult.candidatePage + 1) * selectedResult.candidatePageSize >= selectedResult.qualifyingStockCount} onClick={() => void compare(selectedResult.candidatePage + 1)}>Next<ChevronRight size={14}/></button></div></div>
        </>}
      </section>
      <section className="panel strategy-results" id="historical-comparison">
        <div className="panel-header"><div><h2>Historical outcomes</h2><p>{comparison.methodology}</p></div></div>
        <div className="table-wrap"><table className="stock-data-table"><thead><tr><th>Strategy</th><th>Signal conditions</th><th>Hold</th><th>Completed signals</th><th>Symbols</th><th>Average share return</th><th>Median share return</th><th>Positive outcomes</th><th>Signal dates</th></tr></thead><tbody>
          {comparison.results.map((result) => <tr key={result.name}><td>{result.name}</td><td>{result.conditions.map(describeCondition).join(` ${result.conditionOperator} `)}</td><td>{result.holdingSessions} sessions</td><td>{result.completedSignals.toLocaleString()}</td><td>{result.securities.toLocaleString()}</td><td>{percent(result.averageUnderlyingReturnPercent)}</td><td>{percent(result.medianUnderlyingReturnPercent)}</td><td>{percent(result.winRatePercent)}</td><td>{result.firstSignalDate ? `${result.firstSignalDate} – ${result.latestSignalDate}` : "—"}</td></tr>)}
          {!comparison.results.some((result) => result.completedSignals > 0) && <tr><td className="review-empty" colSpan={9}>There are no completed holding-period outcomes yet. Check the matching-stocks section above for current rule matches; future prices are required before a historical return can be calculated.</td></tr>}
        </tbody></table></div>
        <p className="strategy-footnote">Signal outcomes may overlap and are not combined into a portfolio return. A historical signal requires subsequent stored daily prices for the full holding period; incomplete outcomes are excluded. Results are not a daily-updating portfolio or options P&amp;L.</p>
      </section>
    </>}
  </>;
}

function format(value: number) { return new Intl.NumberFormat("en-US", { maximumFractionDigits: 2 }).format(value); }
function percent(value: number | null) { return value == null ? "N/A" : `${format(value)}%`; }
function displayMetric(value: number | null | undefined, unit?: string) {
  if (value == null) return "N/A";
  return `${format(value)}${unit === "%" ? "%" : unit === "ratio" ? "×" : ""}`;
}
function displayPrice(value: number, currency: string | null) {
  if (!currency) return `${format(value)} (currency unavailable)`;
  try { return new Intl.NumberFormat("en-US", { style: "currency", currency }).format(value); }
  catch { return `${format(value)} ${currency}`; }
}