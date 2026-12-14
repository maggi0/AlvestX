"use client";

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { ReactNode } from "react";
import { Download, Plus, Play, Trash2 } from "lucide-react";
import "./saved-screens.css";

type Metric = { id: string; label: string; category: string; unit: string; description: string; operators: string[]; companiesWithData: number };
type Coverage = { activeCompanies: number; activeSecurities: number; companiesWithFinancialData: number; lastSuccessfulUpdate: string | null; ingestionStatus: string | null; lastAttempt: string | null; entriesProcessed?: number; companiesProcessed?: number; factsInserted?: number; listingsWithIexPrices?: number; latestIexPriceDate?: string | null };
type Condition = { metric: string; operator: string; value?: number; valueTo?: number; values?: number[]; valueText?: string; valuesText?: string[] };
type FilterGroup = { operator: "AND" | "OR"; conditions: FilterNode[] };
type FilterNode = Condition | FilterGroup;
type Sort = { metric: string; direction: "ASC" | "DESC" };
type ScreenRow = { companyId: number; cik: string; companyName: string; securityId: number; ticker: string; exchange: string; metricsUpdatedAt: string | null; metrics: string };
type MetricValue = { value: number | string | null; valueExact: string | null; unit: string; currency: string | null; periodEnd: string | null; periodType?: string; filingDate: string | null; sourceUrl: string | null; formula: string | null; provider: string };
type SavedScreen = { id: number; name: string; description: string | null; definition: { search: string | null; filters: FilterGroup | null; sort: Sort | null; columns: string[] } };
type Preset = { id: string; name: string; description: string; available: boolean; unavailableReason: string | null; definition: SavedScreen["definition"] | null };

const defaultColumns = ["market.iex_eod_close", "market.iex_eod_volume", "income.revenue", "ratios.revenue_yoy_growth", "ratios.gross_margin", "cashflow.free_cash_flow", "options.call_open_interest", "options.put_open_interest", "options.put_call_open_interest_ratio"];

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
  const [savedScreens, setSavedScreens] = useState<SavedScreen[]>([]);
  const [presets, setPresets] = useState<Preset[]>([]);
  const [selectedScreenId, setSelectedScreenId] = useState("");
  const [screenName, setScreenName] = useState("");
  const [screenDescription, setScreenDescription] = useState("");
  const [savingScreen, setSavingScreen] = useState(false);
  const [selectedForComparison, setSelectedForComparison] = useState<Record<number, ScreenRow>>({});
  const [comparisonRows, setComparisonRows] = useState<ScreenRow[] | null>(null);
  const [comparing, setComparing] = useState(false);
  const initialQuery = useRef(false);

  const groupedMetrics = useMemo(() => metrics.reduce<Record<string, Metric[]>>((groups, metric) => {
    (groups[metric.category] ??= []).push(metric);
    return groups;
  }, {}), [metrics]);

  const runScreen = useCallback(async (nextPage = 0, sortOverride: Sort = sort,
    override?: Partial<SavedScreen["definition"]>) => {
    setLoading(true);
    setError("");
    setMessage("");
    const hasFilterOverride = override != null && Object.prototype.hasOwnProperty.call(override, "filters");
    const hasSearchOverride = override != null && Object.prototype.hasOwnProperty.call(override, "search");
    const activeFilterGroup = hasFilterOverride ? override?.filters : filters;
    const activeFilters = pruneEmptyGroups(activeFilterGroup ?? { operator: "AND", conditions: [] });
    const body = { search: hasSearchOverride ? override?.search ?? "" : search,
      filters: activeFilters.conditions.length ? activeFilters : undefined, sort: sortOverride, page: nextPage, size };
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
    void Promise.all([
      fetch("/api/screener/saved-screens", { cache: "no-store" }),
      fetch("/api/screener/presets", { cache: "no-store" }),
    ]).then(async ([savedResponse, presetsResponse]) => {
      if (!savedResponse.ok || !presetsResponse.ok) throw new Error("Unable to load saved screens and presets.");
      const [saved, availablePresets] = await Promise.all([savedResponse.json(), presetsResponse.json()]);
      if (active) { setSavedScreens(saved); setPresets(availablePresets); }
    }).catch(() => { if (active) setError("Unable to load saved screens and presets."); });
    return () => { active = false; };
  }, []);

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

  async function saveCurrentScreen() {
    if (!screenName.trim()) {
      setError("Enter a name before saving this screen.");
      return;
    }
    setSavingScreen(true);
    setError("");
    setMessage("");
    const activeFilters = pruneEmptyGroups(filters);
    const payload = {
      name: screenName,
      description: screenDescription,
      definition: {
        search,
        filters: activeFilters.conditions.length ? activeFilters : null,
        sort,
        columns: visibleColumns,
        exchanges: null,
        requireFinancialData: false,
        requiredMetrics: null,
      },
    };
    const selected = selectedScreenId;
    try {
      const response = await fetch(selected ? `/api/screener/saved-screens/${selected}` : "/api/screener/saved-screens", {
        method: selected ? "PUT" : "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify(payload),
      });
      const result = await response.json();
      if (!response.ok) throw new Error(result.message ?? result.detail ?? "Unable to save this screen.");
      setSavedScreens((current) => [...current.filter((item) => item.id !== result.id), result].sort((a, b) => a.name.localeCompare(b.name)));
      setSelectedScreenId(String(result.id));
      setScreenName(result.name);
      setScreenDescription(result.description ?? "");
      setMessage(selected ? "Saved screen updated." : "Screen saved on this AlvestX instance.");
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Unable to save this screen."); }
    finally { setSavingScreen(false); }
  }

  function loadSavedScreen() {
    const saved = savedScreens.find((item) => String(item.id) === selectedScreenId);
    if (!saved) return;
    const definition = saved.definition;
    const nextSort = definition.sort ?? { metric: "company.ticker", direction: "ASC" as const };
    setScreenName(saved.name);
    setScreenDescription(saved.description ?? "");
    setSearch(definition.search ?? "");
    setFilters(definition.filters ?? { operator: "AND", conditions: [] });
    setSort(nextSort);
    setVisibleColumns(definition.columns?.length ? definition.columns : defaultColumns);
    void runScreen(0, nextSort, definition);
  }

  async function deleteSavedScreen() {
    if (!selectedScreenId) return;
    setError("");
    try {
      const response = await fetch(`/api/screener/saved-screens/${selectedScreenId}`, { method: "DELETE" });
      if (!response.ok) throw new Error("Unable to delete this saved screen.");
      setSavedScreens((current) => current.filter((item) => String(item.id) !== selectedScreenId));
      setSelectedScreenId("");
      setScreenName("");
      setScreenDescription("");
      setMessage("Saved screen deleted.");
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Unable to delete this saved screen."); }
  }

  function applyPreset(preset: Preset) {
    const definition = preset.definition;
    if (!preset.available || !definition) return;
    const nextSort = definition.sort ?? { metric: "company.ticker", direction: "ASC" as const };
    setSelectedScreenId("");
    setScreenName(preset.name);
    setScreenDescription(preset.description);
    setSearch(definition.search ?? "");
    setFilters(definition.filters ?? { operator: "AND", conditions: [] });
    setSort(nextSort);
    setVisibleColumns(definition.columns?.length ? definition.columns : defaultColumns);
    setComparisonRows(null);
    void runScreen(0, nextSort, definition);
  }

  function toggleComparison(row: ScreenRow, checked: boolean) {
    if (checked && Object.keys(selectedForComparison).length >= 5) {
      setMessage("Compare up to five companies at a time.");
      return;
    }
    setSelectedForComparison((current) => {
      const next = { ...current };
      if (checked) next[row.securityId] = row;
      else delete next[row.securityId];
      return next;
    });
    setComparisonRows(null);
  }

  async function runComparison() {
    const securityIds = Object.keys(selectedForComparison).map(Number);
    if (securityIds.length < 2) return;
    setComparing(true);
    setError("");
    try {
      const response = await fetch("/api/screener/compare", { method: "POST", headers: { "content-type": "application/json" },
        body: JSON.stringify({ securityIds }) });
      const result = await response.json();
      if (!response.ok) throw new Error(result.message ?? result.detail ?? "Unable to compare companies.");
      setComparisonRows(result.companies ?? []);
    } catch (reason) { setError(reason instanceof Error ? reason.message : "Unable to compare companies."); }
    finally { setComparing(false); }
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
  const comparedMetricValues = comparisonRows?.map((row) => parseMetrics(row.metrics)) ?? [];
  const comparisonMetrics = metrics.filter((metric) => metric.unit !== "text"
    && comparedMetricValues.some((values) => values[metric.id]?.valueExact != null));
  const selectedComparisonCount = Object.keys(selectedForComparison).length;

  return <>
    <div className="page-heading screener-page-heading"><div><div className="eyebrow">SEC COMPANY UNIVERSE · FINANCIAL RESEARCH</div><h1>Stock Screener</h1><p>Discover SEC-mapped companies beyond your watchlist. Results use precomputed financial metrics; missing data is unavailable, not zero.</p></div></div>
    <div className="metrics-grid screener-summary-grid">
      <SummaryCard label="SEC COMPANIES" value={coverage?.activeCompanies} foot={`${coverage?.activeSecurities ?? 0} active ticker listings`}/>
      <SummaryCard label="WITH FINANCIAL DATA" value={coverage?.companiesWithFinancialData} foot="Companies with normalized SEC metrics"/>
      <SummaryCard label="ALPACA IEX BARS" value={coverage?.listingsWithIexPrices} foot={`Latest stored date: ${coverage?.latestIexPriceDate ?? "not collected"} · IEX-only feed`}/>
      <SummaryCard label="LAST SUCCESSFUL UPDATE" value={coverage?.lastSuccessfulUpdate ? new Date(coverage.lastSuccessfulUpdate).toLocaleString() : "—"} foot={`Latest job: ${coverage?.ingestionStatus ?? "not run"}`}/>
    </div>
    {coverage?.ingestionStatus === "RUNNING" && <div className="run-trigger-message" role="status">{coverage.companiesProcessed == null || coverage.factsInserted == null ? "The SEC market-wide import is running; progress details are unavailable from this API version." : `The SEC market-wide import is running: ${coverage.companiesProcessed.toLocaleString()} companies processed and ${coverage.factsInserted.toLocaleString()} raw facts stored.`} Normalized metric coverage updates as processing continues.</div>}
    <section className="panel saved-screens-panel">
      <div className="panel-header"><div><h2>Saved screens</h2><p>Reusable filter, sort, search, and column settings stored on this AlvestX instance.</p></div></div>
      <div className="saved-screens-controls">
        <label><span>LOAD A SCREEN</span><select value={selectedScreenId} onChange={(event) => setSelectedScreenId(event.target.value)}><option value="">Current configuration</option>{savedScreens.map((item) => <option key={item.id} value={item.id}>{item.name}</option>)}</select></label>
        <button type="button" className="secondary-button" onClick={loadSavedScreen} disabled={!selectedScreenId}>Load</button>
        <button type="button" className="secondary-button" onClick={() => { setSelectedScreenId(""); setScreenName(""); setScreenDescription(""); }}>New screen</button>
        <button type="button" className="secondary-button" onClick={() => void deleteSavedScreen()} disabled={!selectedScreenId}>Delete</button>
      </div>
      <div className="saved-screens-edit">
        <label><span>SCREEN NAME</span><input value={screenName} maxLength={100} onChange={(event) => setScreenName(event.target.value)} placeholder="e.g. Revenue growth with low dilution"/></label>
        <label><span>DESCRIPTION (OPTIONAL)</span><input value={screenDescription} maxLength={500} onChange={(event) => setScreenDescription(event.target.value)} placeholder="What this screen is intended to find"/></label>
        <button type="button" className="primary-button" onClick={() => void saveCurrentScreen()} disabled={savingScreen}>{savingScreen ? "Saving…" : selectedScreenId ? "Update screen" : "Save screen"}</button>
      </div>
    </section>
    <section className="panel screener-presets-panel">
      <div className="panel-header"><div><h2>Strategy presets</h2><p>Available presets run through the same validated screener and return current stored data, not fixed result lists.</p></div></div>
      <div className="screener-preset-grid">{presets.map((preset) => <article className={`screener-preset-card ${preset.available ? "" : "is-unavailable"}`} key={preset.id}>
        <h3>{preset.name}</h3><p>{preset.description}</p>{preset.unavailableReason && <small>{preset.unavailableReason}</small>}
        <button type="button" className="secondary-button" disabled={!preset.available} title={preset.unavailableReason ?? undefined} onClick={() => applyPreset(preset)}>{preset.available ? "Use preset" : "Data unavailable"}</button>
      </article>)}</div>
    </section>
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
      <div className="panel-header"><div><h2>Results <span className="screener-result-count">{total.toLocaleString()}</span></h2><p>Prices and volume are Alpaca Basic IEX-only daily bars, not consolidated US market values; each listing shows its observation date. No market-cap or valuation multiples are inferred.</p></div><div className="screener-result-actions"><button className="secondary-button" onClick={() => void runComparison()} disabled={comparing || selectedComparisonCount < 2}>{comparing ? "Comparing…" : `Compare ${selectedComparisonCount}`}</button><button className="secondary-button" onClick={() => void exportCsv()} disabled={exporting || total === 0}><Download size={14}/>{exporting ? "Preparing…" : "Export CSV"}</button></div></div>
      {error && <div className="watchlist-error" role="alert">{error}</div>}{message && <div className="run-trigger-message" role="status">{message}</div>}
      <details className="screener-column-picker"><summary>Choose columns · {selectedMetrics.length} selected</summary><div className="screener-column-options">{metrics.filter((metric) => metric.unit !== "text").map((metric) => <label key={metric.id} title={`${metric.companiesWithData.toLocaleString()} companies currently have this metric`}><input type="checkbox" checked={visibleColumns.includes(metric.id)} onChange={() => setVisibleColumns((current) => current.includes(metric.id) ? current.filter((id) => id !== metric.id) : [...current, metric.id])}/>{metric.label} · {metric.companiesWithData.toLocaleString()}</label>)}</div></details>
      <div className="table-wrap"><table className="stock-data-table screener-results-table"><thead><tr><th>Compare</th><th><button onClick={() => { const next = { metric: "company.ticker", direction: sort.metric === "company.ticker" && sort.direction === "ASC" ? "DESC" : "ASC" } as Sort; setSort(next); void runScreen(0, next); }}>Ticker</button></th><th>Company</th><th>Exchange</th>
        {selectedMetrics.map((metric) => <th key={metric.id}><button onClick={() => { const next = { metric: metric.id, direction: sort.metric === metric.id && sort.direction === "ASC" ? "DESC" : "ASC" } as Sort; setSort(next); void runScreen(0, next); }}>{metric.label}{sort.metric === metric.id ? (sort.direction === "ASC" ? " ↑" : " ↓") : ""}</button></th>)}<th>IEX close date</th><th>Watchlist</th>
      </tr></thead><tbody>
        {results.map((row) => {
          const rowMetrics = parseMetrics(row.metrics);
          return <tr key={row.securityId}><td><input type="checkbox" aria-label={`Select ${row.ticker} for comparison`} checked={Boolean(selectedForComparison[row.securityId])} disabled={!selectedForComparison[row.securityId] && selectedComparisonCount >= 5} onChange={(event) => toggleComparison(row, event.target.checked)}/></td><td><a className="screener-ticker-link" href={`/stocks/${row.securityId}`}>{row.ticker}</a></td><td>{row.companyName}</td><td>{row.exchange}</td>
            {selectedMetrics.map((metric) => <td key={metric.id} title={rowMetrics[metric.id]?.formula ?? undefined}>{formatMetric(rowMetrics[metric.id], metric)}</td>)}
            <td>{rowMetrics["market.iex_eod_close"]?.periodEnd ?? <span className="unavailable">N/A</span>}</td><td><button className="screener-add-button" onClick={() => void addToWatchlist(row)} disabled={addingTicker === row.ticker || row.exchange === "UNKNOWN"} title={row.exchange === "UNKNOWN" ? "The SEC mapping has no exchange suitable for watchlist collection." : undefined}>{addingTicker === row.ticker ? "Adding…" : "Add"}</button></td>
          </tr>;
        })}
        {!loading && !results.length && <tr><td className="review-empty" colSpan={selectedMetrics.length + 6}>No companies match this screen, or the SEC universe has not been ingested yet. Missing values are not interpreted as zero.</td></tr>}
        {loading && !results.length && <tr><td className="review-empty" colSpan={selectedMetrics.length + 6}>Loading precomputed company metrics…</td></tr>}
      </tbody></table></div>
      <div className="screener-pagination"><span>Page {page + 1} · {total.toLocaleString()} listings</span><div><button className="secondary-button" disabled={page === 0 || loading} onClick={() => void runScreen(page - 1)}>Previous</button><button className="secondary-button" disabled={(page + 1) * size >= total || loading} onClick={() => void runScreen(page + 1)}>Next</button></div></div>
    </section>
    {comparisonRows && <section className="panel screener-comparison-panel">
      <div className="panel-header"><div><h2>Company comparison</h2><p>Each value retains its reported period, currency/unit, and filing provenance. Different reporting periods or currencies are not normalized and should not be treated as directly equivalent.</p></div><button className="secondary-button" onClick={() => { setComparisonRows(null); setSelectedForComparison({}); }}>Clear comparison</button></div>
      <div className="table-wrap"><table className="stock-data-table screener-comparison-table"><thead><tr><th>Metric</th>{comparisonRows.map((company) => <th key={company.securityId}><a className="screener-ticker-link" href={`/stocks/${company.securityId}`}>{company.ticker}</a><small>{company.companyName}</small></th>)}</tr></thead><tbody>
        {comparisonMetrics.map((metric) => <tr key={metric.id}><th>{metric.label}<small>{metric.category}</small></th>{comparisonRows.map((company, index) => {
          const value = comparedMetricValues[index]?.[metric.id];
          return <td key={company.securityId}>{formatMetric(value, metric)}<small>{value?.periodEnd ? `${value.periodType ?? "Observed"} · ${value.periodEnd}${value.currency ? ` · ${value.currency}` : ` · ${value.unit}`}` : "No observation"}</small>{value?.sourceUrl && <a href={value.sourceUrl} target="_blank" rel="noreferrer">Source filing</a>}</td>;
        })}</tr>)}
        {!comparisonMetrics.length && <tr><td className="review-empty" colSpan={comparisonRows.length + 1}>No comparable stored metric values are available for these companies.</td></tr>}
      </tbody></table></div>
    </section>}
    <p className="screener-freshness-note">Financial values come from SEC CompanyFacts and may be historical, incomplete, or restated. Alpaca Basic prices and volume use IEX-only observations and are not consolidated market data. Market capitalization, valuation multiples, insider activity, and 13F ownership are unavailable. This is a research tool; it does not execute trades.</p>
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