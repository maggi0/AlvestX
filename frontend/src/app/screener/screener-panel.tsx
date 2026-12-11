"use client";

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { ReactNode } from "react";
import { Download, Plus, Play, Trash2 } from "lucide-react";

type Metric = { id: string; label: string; category: string; unit: string; description: string; operators: string[]; companiesWithData: number };
type Coverage = { activeCompanies: number; activeSecurities: number; companiesWithFinancialData: number; lastSuccessfulUpdate: string | null; ingestionStatus: string | null; lastAttempt: string | null; entriesProcessed?: number; companiesProcessed?: number; factsInserted?: number };
type Condition = { metric: string; operator: string; value?: number; valueTo?: number; values?: number[]; valueText?: string; valuesText?: string[] };
type FilterGroup = { operator: "AND" | "OR"; conditions: FilterNode[] };
type FilterNode = Condition | FilterGroup;
type Sort = { metric: string; direction: "ASC" | "DESC" };
type ScreenRow = { companyId: number; cik: string; companyName: string; securityId: number; ticker: string; exchange: string; metricsUpdatedAt: string | null; metrics: string };
type MetricValue = { value: number | string | null; valueExact: string | null; unit: string; currency: string | null; periodEnd: string; periodType: string; filingDate: string | null; sourceUrl: string | null; formula: string | null; provider: string };

const defaultColumns = ["income.revenue", "ratios.revenue_yoy_growth", "ratios.gross_margin", "cashflow.free_cash_flow", "options.call_open_interest", "options.put_open_interest", "options.put_call_open_interest_ratio"];

export default function ScreenerPanel() {
  const [metrics, setMetrics] = useState<Metric[]>([]);
  const [coverage, setCoverage] = useState<Coverage | null>(null);
  const [filters, setFilters] = useState<FilterGroup>({ operator: "AND", conditions: [] });
  const [search, setSearch] = useState("");
  const [sort, setSort] = useState<Sort>({ metric: "ratios.revenue_yoy_growth", direction: "DESC" });
  const [page, setPage] = useState(0);
  const [size, setSize] = useState(25);
  const [total, setTotal] = useState(0);
  const [results, setResults] = useState<ScreenRow[]>([]);
  const [visibleColumns, setVisibleColumns] = useState<string[]>(defaultColumns);
  const [loading, setLoading] = useState(true);
  const [exporting, setExporting] = useState(false);
  const [error, setError] = useState("");
  const [message, setMessage] = useState("");
  const [addingTicker, setAddingTicker] = useState<string | null>(null);
  const initialQuery = useRef(false);

  const groupedMetrics = useMemo(() => metrics.reduce<Record<string, Metric[]>>((groups, metric) => {
    (groups[metric.category] ??= []).push(metric);
    return groups;
  }, {}), [metrics]);

  const runScreen = useCallback(async (nextPage = 0, sortOverride: Sort = sort) => {
    setLoading(true);
    setError("");
    setMessage("");
    const activeFilters = pruneEmptyGroups(filters);
    const body = { search, filters: activeFilters.conditions.length ? activeFilters : undefined, sort: sortOverride, page: nextPage, size };
    try {
      const response = await fetch("/api/screener/query", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) });
      const result = await response.json();
      if (!response.ok) throw new Error(result.message ?? result.detail ?? "Unable to run this screen.");
      setResults(result.results ?? []);
      setTotal(result.total ?? 0);
      setPage(result.page ?? nextPage);
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : "Unable to run this screen.");
    } finally { setLoading(false); }
  }, [filters, search, size, sort]);

  useEffect(() => {
    let active = true;
    const refreshMetadata = async () => {
      try {
        const [metricsResponse, summaryResponse] = await Promise.all([
          fetch("/api/screener/metrics", { cache: "no-store" }),
          fetch("/api/screener/summary", { cache: "no-store" }),
        ]);
        if (!metricsResponse.ok || !summaryResponse.ok) throw new Error("Unable to load screener metadata.");
        const [registry, summary] = await Promise.all([metricsResponse.json(), summaryResponse.json()]);
        if (active) {
          setMetrics(registry);
          setCoverage(summary);
        }
      } catch {
        if (active) setError("Unable to load screener metadata.");
      }
    };
    void refreshMetadata();
    const timer = window.setInterval(() => void refreshMetadata(), 15000);
    return () => { active = false; window.clearInterval(timer); };
  }, []);

  useEffect(() => {
    if (metrics.length && !initialQuery.current) {
      initialQuery.current = true;
      void runScreen(0);
    }
  }, [metrics, runScreen]);

  async function exportCsv() {
    setExporting(true);
    setError("");
    try {
      const response = await fetch("/api/screener/export", { method: "POST", headers: { "content-type": "application/json" },
        body: JSON.stringify({ search, filters: pruneEmptyGroups(filters).conditions.length ? pruneEmptyGroups(filters) : undefined, sort, page: 0, size: 10000 }) });
      if (!response.ok) throw new Error("Unable to export these results.");
      const url = URL.createObjectURL(await response.blob());
      const anchor = document.createElement("a");
      anchor.href = url;
      anchor.download = "alvestx-screener.csv";
      anchor.click();
      URL.revokeObjectURL(url);
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Unable to export results."); }
    finally { setExporting(false); }
  }

  async function addToWatchlist(row: ScreenRow) {
    setAddingTicker(row.ticker);
    setMessage("");
    try {
      const response = await fetch("/api/watchlist", { method: "POST", headers: { "content-type": "application/json" },
        body: JSON.stringify({ ticker: row.ticker, exchange: row.exchange }) });
      const result = await response.json();
      if (!response.ok) throw new Error(result.message ?? result.detail ?? `Could not add ${row.ticker}.`);
      setMessage(`${row.ticker} added to your watchlist. Market-wide discovery and ingestion are unchanged.`);
    } catch (reason) { setMessage(reason instanceof Error ? reason.message : `Could not add ${row.ticker}.`); }
    finally { setAddingTicker(null); }
  }

  function updateNode(path: number[], change: (node: FilterNode) => FilterNode) {
    setFilters((current) => editNode(current, path, change) as FilterGroup);
  }
  function addCondition(path: number[]) {
    updateNode(path, (node) => isGroup(node) ? { ...node, conditions: [...node.conditions, newCondition(metrics)] } : node);
  }
  function addGroup(path: number[]) {
    updateNode(path, (node) => isGroup(node) ? { ...node, conditions: [...node.conditions, { operator: "AND", conditions: [] }] } : node);
  }
  function removeNode(path: number[]) {
    if (!path.length) return;
    const parentPath = path.slice(0, -1);
    const childIndex = path[path.length - 1];
    updateNode(parentPath, (node) => isGroup(node) ? { ...node, conditions: node.conditions.filter((_, index) => index !== childIndex) } : node);
  }

  function addQuickFilter(metricId: string) {
    const metric = metrics.find((item) => item.id === metricId);
    if (!metric) return;
    setFilters((current) => ({ ...current, conditions: [...current.conditions, {
      metric: metricId, operator: metric.operators.includes("GT") ? "GT" : metric.operators[0],
    }] }));
  }

  function renderGroup(group: FilterGroup, path: number[], root = false): ReactNode {
    return <div className={`screener-filter-group ${root ? "root-filter-group" : "nested-filter-group"}`} key={path.join("-") || "root"}>
      <div className="screener-group-heading"><label><span>Combine with</span><select value={group.operator} onChange={(event) => updateNode(path, (node) => isGroup(node) ? { ...node, operator: event.target.value as "AND" | "OR" } : node)}><option>AND</option><option>OR</option></select></label>
        <div><button type="button" className="secondary-button" onClick={() => addCondition(path)}><Plus size={13}/>Condition</button><button type="button" className="secondary-button" onClick={() => addGroup(path)}><Plus size={13}/>Group</button></div>
      </div>
      {group.conditions.map((node, index) => {
        const nodePath = [...path, index];
        return isGroup(node) ? <div className="screener-nested-wrap" key={nodePath.join("-")}>{renderGroup(node, nodePath)}<button type="button" className="screener-remove" onClick={() => removeNode(nodePath)} aria-label="Remove filter group"><Trash2 size={13}/></button></div>
          : renderCondition(node, nodePath, metrics, groupedMetrics, (patch) => updateNode(nodePath, (current) => isGroup(current) ? current : { ...current, ...patch }), () => removeNode(nodePath));
      })}
      {!group.conditions.length && <p className="screener-empty-group">Add a condition or nested group. Empty groups are ignored when running a screen.</p>}
    </div>;
  }

  const selectedMetrics = metrics.filter((metric) => visibleColumns.includes(metric.id));

  return <>
    <div className="page-heading screener-page-heading"><div><div className="eyebrow">SEC COMPANY UNIVERSE · FINANCIAL RESEARCH</div><h1>Stock Screener</h1><p>Discover SEC-mapped companies beyond your watchlist. Results use precomputed financial metrics; missing data is unavailable, not zero.</p></div></div>
    <div className="metrics-grid screener-summary-grid">
      <SummaryCard label="SEC COMPANIES" value={coverage?.activeCompanies} foot={`${coverage?.activeSecurities ?? 0} active ticker listings`}/>
      <SummaryCard label="WITH FINANCIAL DATA" value={coverage?.companiesWithFinancialData} foot="Companies with normalized SEC metrics"/>
      <SummaryCard label="LAST SUCCESSFUL UPDATE" value={coverage?.lastSuccessfulUpdate ? new Date(coverage.lastSuccessfulUpdate).toLocaleString() : "—"} foot={`Latest job: ${coverage?.ingestionStatus ?? "not run"}`}/>
    </div>
    {coverage?.ingestionStatus === "RUNNING" && <div className="run-trigger-message" role="status">{coverage.companiesProcessed == null || coverage.factsInserted == null ? "The SEC market-wide import is running; progress details are unavailable from this API version." : `The SEC market-wide import is running: ${coverage.companiesProcessed.toLocaleString()} companies processed and ${coverage.factsInserted.toLocaleString()} raw facts stored.`} Normalized metric coverage updates as processing continues.</div>}
    <section className="panel screener-panel">
      <div className="panel-header"><div><h2>Screen criteria</h2><p>Build nested AND/OR groups using the currently available, source-backed metrics.</p></div><button className="primary-button" onClick={() => void runScreen(0)} disabled={loading}><Play size={14}/>{loading ? "Screening…" : "Run screen"}</button></div>
      <div className="screener-search-row"><label className="screener-search"><span>SEARCH TICKER OR COMPANY</span><input value={search} onChange={(event) => setSearch(event.target.value)} onKeyDown={(event) => { if (event.key === "Enter") void runScreen(0); }} placeholder="Ticker or company name"/></label>
        <label><span>RESULTS PER PAGE</span><select value={size} onChange={(event) => { const next = Number(event.target.value); setSize(next); }}><option value={25}>25</option><option value={50}>50</option><option value={100}>100</option></select></label>
      </div>
      <div className="screener-quick-filters"><span>QUICK ADD</span>{[["income.revenue", "Revenue"], ["ratios.revenue_yoy_growth", "Revenue growth"], ["ratios.gross_margin", "Gross margin"], ["cashflow.free_cash_flow", "Free cash flow"], ["options.call_open_interest_change_percent", "Call OI change"]].map(([metricId, label]) => <button key={metricId} type="button" onClick={() => addQuickFilter(metricId)} disabled={!metrics.some((metric) => metric.id === metricId)}><Plus size={12}/>{label}</button>)}</div>
      <div className="screener-filter-builder">{renderGroup(filters, [], true)}</div>
      <div className="screener-actions"><button className="secondary-button" onClick={() => setFilters({ operator: "AND", conditions: [] })}>Reset filters</button><span>Percent filters use percentage points, e.g. `20` means 20%.</span></div>
    </section>
    <section className="panel screener-results-panel">
      <div className="panel-header"><div><h2>Results <span className="screener-result-count">{total.toLocaleString()}</span></h2><p>SEC filing dates and period metadata remain available on each company detail page. Market prices and valuation metrics are unavailable until a market-data source covers this universe.</p></div><button className="secondary-button" onClick={() => void exportCsv()} disabled={exporting || total === 0}><Download size={14}/>{exporting ? "Preparing…" : "Export CSV"}</button></div>
      {error && <div className="watchlist-error" role="alert">{error}</div>}{message && <div className="run-trigger-message" role="status">{message}</div>}
      <details className="screener-column-picker"><summary>Choose columns · {selectedMetrics.length} selected</summary><div className="screener-column-options">{metrics.filter((metric) => metric.unit !== "text").map((metric) => <label key={metric.id} title={`${metric.companiesWithData.toLocaleString()} companies currently have this metric`}><input type="checkbox" checked={visibleColumns.includes(metric.id)} onChange={() => setVisibleColumns((current) => current.includes(metric.id) ? current.filter((id) => id !== metric.id) : [...current, metric.id])}/>{metric.label} · {metric.companiesWithData.toLocaleString()}</label>)}</div></details>
      <div className="table-wrap"><table className="stock-data-table screener-results-table"><thead><tr><th><button onClick={() => { const next = { metric: "company.ticker", direction: sort.metric === "company.ticker" && sort.direction === "ASC" ? "DESC" : "ASC" } as Sort; setSort(next); void runScreen(0, next); }}>Ticker</button></th><th>Company</th><th>Exchange</th>
        {selectedMetrics.map((metric) => <th key={metric.id}><button onClick={() => { const next = { metric: metric.id, direction: sort.metric === metric.id && sort.direction === "ASC" ? "DESC" : "ASC" } as Sort; setSort(next); void runScreen(0, next); }}>{metric.label}{sort.metric === metric.id ? (sort.direction === "ASC" ? " ↑" : " ↓") : ""}</button></th>)}<th>Market data</th><th>Watchlist</th>
      </tr></thead><tbody>
        {results.map((row) => {
          const rowMetrics = parseMetrics(row.metrics);
          return <tr key={row.securityId}><td><a className="screener-ticker-link" href={`/stocks/${row.securityId}`}>{row.ticker}</a></td><td>{row.companyName}</td><td>{row.exchange}</td>
            {selectedMetrics.map((metric) => <td key={metric.id} title={rowMetrics[metric.id]?.formula ?? undefined}>{formatMetric(rowMetrics[metric.id], metric)}</td>)}
            <td className="unavailable">Unavailable</td><td><button className="screener-add-button" onClick={() => void addToWatchlist(row)} disabled={addingTicker === row.ticker || row.exchange === "UNKNOWN"} title={row.exchange === "UNKNOWN" ? "The SEC mapping has no exchange suitable for watchlist collection." : undefined}>{addingTicker === row.ticker ? "Adding…" : "Add"}</button></td>
          </tr>;
        })}
        {!loading && !results.length && <tr><td className="review-empty" colSpan={selectedMetrics.length + 5}>No companies match this screen, or the SEC universe has not been ingested yet. Missing values are not interpreted as zero.</td></tr>}
        {loading && !results.length && <tr><td className="review-empty" colSpan={selectedMetrics.length + 5}>Loading precomputed company metrics…</td></tr>}
      </tbody></table></div>
      <div className="screener-pagination"><span>Page {page + 1} · {total.toLocaleString()} listings</span><div><button className="secondary-button" disabled={page === 0 || loading} onClick={() => void runScreen(page - 1)}>Previous</button><button className="secondary-button" disabled={(page + 1) * size >= total || loading} onClick={() => void runScreen(page + 1)}>Next</button></div></div>
    </section>
    <p className="screener-freshness-note">Financial values come from SEC CompanyFacts and may be historical, incomplete, or restated. This is a research tool; it does not execute trades. Forward estimates, market capitalization, valuation multiples, insider activity, and 13F ownership are not currently available in the market-wide screener.</p>
  </>;
}

function renderCondition(condition: Condition, path: number[], metrics: Metric[], groups: Record<string, Metric[]>, update: (patch: Partial<Condition>) => void, remove: () => void) {
  const metric = metrics.find((item) => item.id === condition.metric) ?? metrics[0];
  const isText = metric?.unit === "text";
  const updateMetric = (id: string) => {
    const next = metrics.find((item) => item.id === id);
    update({ metric: id, operator: next?.operators.includes("GT") ? "GT" : next?.operators[0] ?? "EQ", value: undefined, valueTo: undefined, values: undefined, valueText: undefined, valuesText: undefined });
  };
  return <div className="screener-condition" key={path.join("-")}>
    <select aria-label="Metric" value={condition.metric} onChange={(event) => updateMetric(event.target.value)}>{Object.entries(groups).map(([category, items]) => <optgroup key={category} label={category}>{items.map((item) => <option key={item.id} value={item.id}>{item.label} · {item.companiesWithData.toLocaleString()}</option>)}</optgroup>)}</select>
    <select aria-label="Operator" value={condition.operator} onChange={(event) => update({ operator: event.target.value })}>{metric?.operators.map((operator) => <option key={operator}>{operator}</option>)}</select>
    {condition.operator === "IS_NULL" ? <span className="screener-no-value">Find companies with unavailable values</span> : isText
      ? condition.operator === "IN" ? <input aria-label="Values" placeholder="Comma-separated values" value={(condition.valuesText ?? []).join(", ")} onChange={(event) => update({ valuesText: event.target.value.split(",").map((value) => value.trim()).filter(Boolean) })}/>
        : <input aria-label="Value" placeholder="Value" value={condition.valueText ?? ""} onChange={(event) => update({ valueText: event.target.value })}/>
      : condition.operator === "BETWEEN" ? <><input aria-label="Minimum" type="number" step="any" value={condition.value ?? ""} onChange={(event) => update({ value: event.target.value === "" ? undefined : Number(event.target.value) })}/><span>to</span><input aria-label="Maximum" type="number" step="any" value={condition.valueTo ?? ""} onChange={(event) => update({ valueTo: event.target.value === "" ? undefined : Number(event.target.value) })}/></>
        : condition.operator === "IN" ? <input aria-label="Values" placeholder="Comma-separated values" value={(condition.values ?? []).join(", ")} onChange={(event) => update({ values: event.target.value.split(",").map(Number).filter(Number.isFinite) })}/>
          : <input aria-label="Value" type="number" step="any" value={condition.value ?? ""} onChange={(event) => update({ value: event.target.value === "" ? undefined : Number(event.target.value) })}/>}
    <button className="screener-remove" onClick={remove} aria-label="Remove condition"><Trash2 size={14}/></button>
  </div>;
}

function newCondition(metrics: Metric[]): Condition {
  const metric = metrics.find((item) => item.id === "income.revenue") ?? metrics.find((item) => item.unit !== "text") ?? metrics[0];
  return { metric: metric?.id ?? "company.exchange", operator: metric?.operators.includes("GT") ? "GT" : metric?.operators[0] ?? "EQ" };
}

function isGroup(node: FilterNode): node is FilterGroup { return "conditions" in node && !("metric" in node); }

function pruneEmptyGroups(group: FilterGroup): FilterGroup {
  return { ...group, conditions: group.conditions.map((node) => isGroup(node) ? pruneEmptyGroups(node) : node)
    .filter((node) => !isGroup(node) || node.conditions.length > 0) };
}

function editNode(node: FilterNode, path: number[], change: (node: FilterNode) => FilterNode): FilterNode {
  if (!path.length) return change(node);
  if (!isGroup(node)) return node;
  const [index, ...rest] = path;
  return { ...node, conditions: node.conditions.map((child, childIndex) => childIndex === index ? editNode(child, rest, change) : child) };
}

function parseMetrics(value: string): Record<string, MetricValue> {
  try { return JSON.parse(value || "{}"); } catch { return {}; }
}

function formatMetric(value: MetricValue | undefined, metric: Metric) {
  if (!value || value.valueExact == null) return <span className="unavailable">N/A</span>;
  if (metric.unit === "percent") return `${(Number(value.valueExact) * 100).toFixed(2)}%`;
  const formatted = formatExact(value.valueExact);
  if (metric.unit === "currency") return `${value.currency ?? value.unit} ${formatted}`;
  return formatted;
}

function formatExact(value: string) {
  const [whole, fraction] = value.split(".");
  const grouped = whole.replace(/\B(?=(\d{3})+(?!\d))/g, ",");
  const trimmedFraction = fraction?.replace(/0+$/, "");
  return trimmedFraction ? `${grouped}.${trimmedFraction}` : grouped;
}

function SummaryCard({ label, value, foot }: { label: string; value: number | string | undefined; foot: string }) {
  return <article className="metric-card"><div className="metric-title">{label}<span>SEC EDGAR</span></div><div className="metric-value">{value == null ? "—" : typeof value === "number" ? value.toLocaleString() : value}</div><div className="metric-foot">{foot}</div></article>;
}