"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { ArrowLeft, RefreshCw } from "lucide-react";
import CompanySearch from "../../company-search";
import "../../screener/screener.css";
import "./stock-detail.css";
import "./stock-history.css";

type WatchlistItem = {
  id: number; securityId: number; ticker: string; exchange: string; companyName: string; secCik: string; currency: string | null;
  inSecUniverse: boolean; watchlistItemId: number | null; active: boolean;
  latestPriceDate: string | null; latestClose: number | null; priceProvider: string | null; priceFeed: string | null; priceQuality: string | null;
};
type DataRow = Record<string, unknown>;
type HistoryDate = { date: string; datasets: string[] };
type Section = { title: string; view: string; columns: [string, string][]; empty: string };

const sections: Section[] = [
  { title: "Daily prices", view: "prices", columns: [["date", "Date"], ["open", "Open"], ["high", "High"], ["low", "Low"], ["close", "Close"], ["adjustedClose", "Adjusted close"], ["volume", "Volume"], ["currency", "Currency"], ["provider", "Source"], ["marketDataFeed", "Market-data feed"]], empty: "No daily prices have been collected for this security." },
  { title: "Options daily summary", view: "options-summary", columns: [["observationDate", "Observation date"], ["feed", "Alpaca feed"], ["callVolume", "Call volume"], ["putVolume", "Put volume"], ["putCallVolumeRatio", "Put/call volume"], ["callOpenInterest", "Call open interest"], ["putOpenInterest", "Put open interest"], ["putCallOpenInterestRatio", "Put/call open interest"], ["premiumTraded", "Estimated premium"], ["averageCallImpliedVolatility", "Avg call IV"], ["averagePutImpliedVolatility", "Avg put IV"], ["medianCallImpliedVolatility", "Median call IV"], ["medianPutImpliedVolatility", "Median put IV"]], empty: "No end-of-day options observations have been collected. Summary totals cover selected contracts only." },
  { title: "Selected options contracts", view: "option-contracts", columns: [["contractSymbol", "Contract"], ["optionType", "Type"], ["strike", "Strike"], ["expirationDate", "Expiration"], ["status", "Status"], ["exerciseStyle", "Exercise style"], ["multiplier", "Multiplier"], ["openInterest", "Open interest"], ["openInterestDate", "OI date"], ["metadataRetrievedAt", "Metadata retrieved"], ["provider", "Source"]], empty: "No selected option-contract metadata has been collected. The contract list is limited to Alpaca contracts that pass the configured expiration and strike filters." },
  { title: "Options expiration and strike concentration", view: "options-concentration", columns: [["observationDate", "Observation date"], ["expirationDate", "Expiration"], ["optionType", "Type"], ["strike", "Strike"], ["volume", "Volume"], ["openInterest", "Open interest"], ["feed", "Feed"]], empty: "No options concentration observations are available." },
  { title: "Options contract observations", view: "options", columns: [["observationDate", "Observation date"], ["contractSymbol", "Contract"], ["optionType", "Type"], ["strike", "Strike"], ["expirationDate", "Expiration"], ["daysToExpiration", "DTE"], ["volume", "Daily volume"], ["tradeCount", "Trades"], ["vwap", "VWAP"], ["premiumTraded", "Estimated premium"], ["openInterest", "Open interest"], ["openInterestDate", "OI date"], ["openInterestChange", "OI change"], ["impliedVolatility", "IV"], ["delta", "Delta"], ["bid", "EOD bid"], ["ask", "EOD ask"], ["barTimestamp", "Bar timestamp"], ["tradeTimestamp", "Trade timestamp"], ["quoteTimestamp", "Quote timestamp"], ["retrievedAt", "Retrieved"], ["availability", "Field availability"], ["feed", "Feed"], ["provider", "Source"]], empty: "No end-of-day options observations have been collected." },
  { title: "Supplementary fundamentals", view: "fundamentals", columns: [["metric", "Metric"], ["value", "Value"], ["textValue", "Text value"], ["currency", "Currency"], ["unit", "Unit"], ["observationDate", "Observed"], ["reportingPeriodEnd", "Period end"], ["provider", "Source"]], empty: "No supplementary fundamentals have been collected. FMP is optional." },
  { title: "Raw SEC XBRL facts (advanced explorer)", view: "statements", columns: [["concept", "Concept"], ["value", "Value"], ["unit", "Unit"], ["currency", "Currency"], ["periodStart", "Period start"], ["reportingPeriodEnd", "Period end"], ["form", "Form"], ["publicationDate", "Filed"], ["provider", "Source"]], empty: "No raw SEC XBRL facts have been collected yet." },
  { title: "SEC filings", view: "filings", columns: [["form", "Form"], ["filedAt", "Filed"], ["reportingPeriodEnd", "Period end"], ["accession", "Accession"], ["provider", "Source"], ["filingUrl", "Filing"]], empty: "No SEC filings have been collected yet." },
  { title: "Insider transactions", view: "insiders", columns: [["owner", "Reporting owner"], ["transactionDate", "Transaction date"], ["security", "Security"], ["code", "Code"], ["shares", "Shares"], ["pricePerShare", "Price per share"], ["acquiredDisposed", "A/D"], ["filedAt", "Filed"]], empty: "No Form 4 transactions have been collected yet." },
];

const financialStatements = [
  ["income", "Income statement"],
  ["balance", "Balance sheet"],
  ["cashflow", "Cash flow statement"],
  ["ratios", "Financial ratios and derived metrics"],
] as const;

const dataTabs = [
  { id: "financial-statements", label: "Financial statements", views: [] },
  { id: "prices", label: "Daily prices", views: ["prices"] },
  { id: "options", label: "Options", views: ["options-summary", "option-contracts", "options-concentration", "options"] },
  { id: "fundamentals", label: "Fundamentals", views: ["fundamentals"] },
  { id: "filings", label: "SEC filings", views: ["filings"] },
  { id: "insiders", label: "Insiders", views: ["insiders"] },
  { id: "statements", label: "Raw XBRL", views: ["statements"] },
];

export default function StockDetail({ id }: { id: string }) {
  const [security, setSecurity] = useState<WatchlistItem | null>(null);
  const [rows, setRows] = useState<Record<string, DataRow[]>>({});
  const [historyDates, setHistoryDates] = useState<HistoryDate[]>([]);
  const [asOfDate, setAsOfDate] = useState("");
  const [periodView, setPeriodView] = useState("quarterly");
  const [activeTab, setActiveTab] = useState("financial-statements");
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [watchlistMessage, setWatchlistMessage] = useState("");
  const [savingWatchlist, setSavingWatchlist] = useState(false);
  const requestSequence = useRef(0);

  const load = useCallback(async () => {
    const requestId = ++requestSequence.current;
    setLoading(true);
    setError("");
    try {
      const response = await fetch(`/api/securities/${id}`, { cache: "no-store" });
      const detail: WatchlistItem = await response.json();
      if (requestId !== requestSequence.current) return;
      setSecurity(detail);
      const match = detail;
      const historicalDate = (query: URLSearchParams) => {
        if (asOfDate) query.set("asOfDate", asOfDate);
        return query;
      };
      const activeSections = sections.filter((section) => dataTabs.find((tab) => tab.id === activeTab)?.views.includes(section.view));
      const financialDataPromise = activeTab === "financial-statements" ? (async () => {
        const query = historicalDate(new URLSearchParams({ view: "financial-statements", ticker: match.ticker,
          securityId: String(match.securityId), period: periodView, limit: "1000" }));
        const dataResponse = await fetch(`/api/research/data?${query}`, { cache: "no-store" });
        const data: DataRow[] = await dataResponse.json();
        if (!dataResponse.ok) throw new Error("Unable to load normalized SEC financial statements.");
        return data;
      })() : Promise.resolve(null);
      const [results, financialData] = await Promise.all([Promise.all(activeSections.map(async (section) => {
        const query = historicalDate(new URLSearchParams({ view: section.view, ticker: match.ticker, securityId: String(match.securityId), limit: "100" }));
        const dataResponse = await fetch(`/api/research/data?${query}`, { cache: "no-store" });
        const data: DataRow[] = await dataResponse.json();
        if (!dataResponse.ok) throw new Error(`Unable to load ${section.title.toLowerCase()}.`);
        return [section.view, data] as const;
      })), financialDataPromise]);
      if (requestId !== requestSequence.current) return;
      setRows((current) => ({ ...current, ...Object.fromEntries(results),
        ...(financialData ? { "financial-statements": financialData } : {}) }));
    } catch (reason) {
      if (requestId !== requestSequence.current) return;
      setError(reason instanceof Error ? reason.message : "Unable to load collected stock data.");
    } finally {
      if (requestId === requestSequence.current) setLoading(false);
    }
  }, [activeTab, asOfDate, id, periodView]);

  async function toggleWatchlist() {
    if (!security) return;
    setSavingWatchlist(true);
    setWatchlistMessage("");
    try {
      const response = security.watchlistItemId
        ? await fetch(`/api/watchlist/${security.watchlistItemId}`, {
            method: "PATCH", headers: { "content-type": "application/json" },
            body: JSON.stringify({ active: !security.active }),
          })
        : await fetch("/api/watchlist", {
            method: "POST", headers: { "content-type": "application/json" },
            body: JSON.stringify({ ticker: security.ticker, exchange: security.exchange }),
          });
      if (!response.ok) {
        const detail = await response.json().catch(() => ({}));
        throw new Error(detail.message ?? detail.detail ?? "Unable to update watchlist.");
      }
      setWatchlistMessage(security.watchlistItemId ? (security.active ? "Collection paused." : "Collection resumed.") : "Added to your watchlist.");
      await load();
    } catch (reason) {
      setWatchlistMessage(reason instanceof Error ? reason.message : "Unable to update watchlist.");
    } finally {
      setSavingWatchlist(false);
    }
  }

  useEffect(() => { setRows({}); }, [id]);
  useEffect(() => {
    setHistoryDates([]);
    setAsOfDate("");
  }, [id]);
  useEffect(() => {
    void load();
    return () => { requestSequence.current++; };
  }, [load]);
  useEffect(() => {
    if (!security) return;
    let active = true;
    const query = new URLSearchParams({ view: "history-dates", securityId: String(security.securityId), limit: "5000" });
    fetch(`/api/research/data?${query}`, { cache: "no-store" }).then(async (response) => {
      if (!response.ok) throw new Error("Historical availability is temporarily unavailable.");
      return response.json() as Promise<{ date: string; dataset: string }[]>;
    }).then((records) => {
      if (!active) return;
      const grouped = new Map<string, Set<string>>();
      records.forEach((record) => {
        const date = record.date.slice(0, 10);
        const datasets = grouped.get(date) ?? new Set<string>();
        datasets.add(record.dataset);
        grouped.set(date, datasets);
      });
      const dates = Array.from(grouped, ([date, datasets]) => ({ date, datasets: Array.from(datasets).sort() }));
      setHistoryDates(dates);
      setAsOfDate((current) => current || dates[0]?.date || "");
    }).catch(() => {
      if (active) setHistoryDates([]);
    });
    return () => { active = false; };
  }, [security?.securityId]);

  return <main className="stock-detail-shell">
    <header className="stock-detail-topbar"><a href="/" className="back-link"><ArrowLeft size={15}/> Back to watchlist</a><div className="stock-detail-tools"><CompanySearch/><button className="icon-button" onClick={() => void load()} aria-label="Refresh stock details"><RefreshCw size={15}/></button></div></header>
    <div className="stock-detail-content">
      {error && <div className="watchlist-error" role="alert">{error}</div>}
      {security && <>
        <div className="stock-heading"><div><div className="eyebrow">{security.inSecUniverse ? "SEC COMPANY UNIVERSE" : "SECURITY"} · {security.exchange}</div><h1>{security.companyName} <span>{security.ticker}</span></h1><p>SEC CIK {security.secCik} · {security.watchlistItemId ? (security.active ? "Active watchlist collection" : "Watchlist collection paused") : "Not in your watchlist; no watchlist collection is running"}</p></div>
          <div className="stock-heading-actions"><button className="secondary-button" onClick={() => void toggleWatchlist()} disabled={savingWatchlist || (!security.watchlistItemId && (!security.exchange || security.exchange === "UNKNOWN"))}>{savingWatchlist ? "Saving…" : security.watchlistItemId ? (security.active ? "Pause collection" : "Resume collection") : "Add to watchlist"}</button><a className="secondary-button" href="/">Dashboard</a></div>
        </div>
        {watchlistMessage && <div className="watchlist-error" role="status">{watchlistMessage}</div>}
        <div className="metrics-grid stock-metrics">
          <article className="metric-card"><div className="metric-title">LATEST STORED CLOSE <span>{security.priceProvider ?? "Unavailable"}{security.priceFeed ? ` · ${security.priceFeed.toUpperCase()}` : ""}</span></div><div className={security.latestClose == null ? "muted-value" : "metric-value"}>{security.latestClose == null ? "Unavailable" : money(security.latestClose, security.currency)}</div><div className="metric-foot">{security.latestPriceDate ? `Observed ${security.latestPriceDate} · ${security.priceQuality ?? "provider reported"}` : "No price observation stored"}</div></article>
          <article className="metric-card"><div className="metric-title">SEC FILINGS <span>SEC EDGAR</span></div><div className="metric-value">{rows.filings?.length ?? "—"}</div><div className="metric-foot">{(rows.filings?.length ?? 0) === 100 ? "Latest 100 filings shown" : "Collected filings"}</div></article>
          <article className="metric-card"><div className="metric-title">NORMALIZED FINANCIALS <span>SEC EDGAR</span></div><div className="metric-value">{rows["financial-statements"]?.length ?? "—"}</div><div className="metric-foot">Canonical SEC metrics and calculated observations</div></article>
          <article className="metric-card"><div className="metric-title">INSIDER TRANSACTIONS <span>FORM 4</span></div><div className="metric-value">{rows.insiders?.length ?? "—"}</div><div className="metric-foot">Collected transactions</div></article>
        </div>
        <nav className="stock-section-tabs" aria-label="Company data sections">{dataTabs.map((tab) => <button key={tab.id} type="button" className={activeTab === tab.id ? "active" : ""} onClick={() => setActiveTab(tab.id)}>{tab.label}</button>)}</nav>
        <section className="stock-history-control panel" aria-label="Historical data selection">
          <div><strong>Collected data history</strong><p>Choose an archived date to view records available on or before that date. Latest gathered data is selected by default.</p></div>
          <label><span>DATA AS OF</span><select value={asOfDate} onChange={(event) => setAsOfDate(event.target.value)} disabled={historyDates.length === 0}>
            {historyDates.length === 0 && <option value="">No dated history available</option>}
            {historyDates.map((item) => <option key={item.date} value={item.date}>{item.date} · {item.datasets.join(", ")}</option>)}
          </select></label>
        </section>
        <div className="stock-data-note">Provider observations retain source and reported dates. Options cover only selected contracts; the selected list is not the full chain. Missing data is unknown, not zero.</div>
        {activeTab === "financial-statements" && <section className="panel stock-data-panel">
          <div className="panel-header"><div><h2>SEC financial research</h2><p>Canonical metrics are mapped from SEC CompanyFacts. Calculated values show their formula; reported facts remain available in the advanced XBRL explorer below. Only reported or calculated metrics with valid source inputs are listed; unreported or unmapped metrics are unavailable, not zero.</p></div>
            <label className="ticker-filter"><span>PERIOD</span><select value={periodView} onChange={(event) => setPeriodView(event.target.value)}>
              <option value="quarterly">Quarterly · latest 8</option><option value="annual">Annual · latest 3</option><option value="ttm">Trailing 12 months</option>
            </select></label>
          </div>
          {financialStatements.map(([statement, title]) => {
            const statementRows = (rows["financial-statements"] ?? []).filter((row) => row.statement === statement);
            return <div key={statement}>
              <h3>{title}</h3>
              <div className="table-wrap"><table className="stock-data-table"><thead><tr>
                <th>Metric</th><th>Value</th><th>Unit / currency</th><th>Reporting period</th><th>Filed</th><th>Source</th><th>Calculation / quality</th>
              </tr></thead><tbody>
                {statementRows.map((row, index) => <tr key={`${String(row.metric)}-${String(row.periodEnd)}-${String(row.accession)}-${index}`}>
                  <td>{display(row.metricLabel)}</td>
                  <td>{row.quality === "CONFLICTING_MAPPING" ? "Unavailable · conflicting SEC facts" : display(row.valueExact ?? row.value)}</td>
                  <td>{row.currency && row.unit !== row.currency ? `${display(row.currency)} · ${display(row.unit)}` : display(row.currency ?? row.unit)}</td>
                  <td>{row.periodStart ? `${display(row.periodStart)} – ` : "As of "}{display(row.periodEnd)} · {display(row.periodType)}</td>
                  <td>{display(row.filingDate)} · {display(row.form)}</td>
                  <td>{row.sourceUrl ? <a href={String(row.sourceUrl)} target="_blank" rel="noreferrer">Open SEC filing</a> : display(row.accession)}</td>
                  <td>{row.quality === "CONFLICTING_MAPPING" ? "Multiple mapped SEC facts disagree; inspect raw facts." : row.formula ? `Calculated: ${String(row.formula)}` : `Reported ${display(row.taxonomy)}:${display(row.concept)}`}</td>
                </tr>)}
                {!loading && statementRows.length === 0 && <tr><td className="review-empty" colSpan={7}>No SEC observations are available for this statement and period. Missing values are unknown, not zero.</td></tr>}
                {loading && statementRows.length === 0 && <tr><td className="review-empty" colSpan={7}>Loading SEC financial observations…</td></tr>}
              </tbody></table></div>
            </div>;
          })}
        </section>}
        {sections.filter((section) => dataTabs.find((tab) => tab.id === activeTab)?.views.includes(section.view)).map((section) => <details className="panel stock-data-panel stock-data-details" key={section.view} open={section.view === "options-summary"}>
          <summary><strong>{section.title}</strong><span>{(rows[section.view] ?? []).length.toLocaleString()} records</span></summary>
          <p className="stock-section-note">{section.view === "option-contracts" ? "This is the latest contract metadata, not a historical snapshot. Other views are limited to data collected on or before the selected date." : rows[section.view]?.length === 100 ? "Showing up to 100 records available on or before the selected date." : section.view === "options-summary" ? "Calculated totals cover selected contracts only. Estimated premium uses daily volume × VWAP × contract multiplier." : "Values are shown as collected from the provider, as of the selected date."}</p>
          <div className="table-wrap"><table className="stock-data-table"><thead><tr>{section.columns.map(([, label]) => <th key={label}>{label}</th>)}</tr></thead><tbody>
            {(rows[section.view] ?? []).map((row, index) => <tr key={`${String(row.accession ?? row.date ?? row.sourceRecordId ?? index)}-${index}`}>
              {section.columns.map(([key]) => <td key={key}>{key === "filingUrl" && row[key] ? <a href={String(row[key])} target="_blank" rel="noreferrer">Open filing</a> : display(row[key])}</td>)}
            </tr>)}
            {!loading && (rows[section.view] ?? []).length === 0 && <tr><td className="review-empty" colSpan={section.columns.length}>{section.empty}</td></tr>}
            {loading && (rows[section.view] ?? []).length === 0 && <tr><td className="review-empty" colSpan={section.columns.length}>Loading stored observations…</td></tr>}
          </tbody></table></div>
        </details>)}
      </>}
      {!loading && !security && !error && <div className="panel review-empty">This security was not found in your watchlist.</div>}
    </div>
  </main>;
}

function display(value: unknown) {
  if (value === undefined) return "—";
  if (value === null || value === "") return "—";
  if (value === "not_reported") return "Not reported by Alpaca";
  if (typeof value === "number") return new Intl.NumberFormat("en-US", { maximumFractionDigits: 8 }).format(value);
  if (typeof value === "object") return JSON.stringify(value);
  return String(value);
}

function money(value: number, currency: string | null) {
  if (!currency) return `${display(value)} (currency unavailable)`;
  try { return new Intl.NumberFormat("en-US", { style: "currency", currency }).format(value); }
  catch { return `${value} ${currency}`; }
}
