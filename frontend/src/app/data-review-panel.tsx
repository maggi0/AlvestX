"use client";

import { useCallback, useEffect, useState } from "react";
import { RefreshCw } from "lucide-react";

type WatchlistItem = { id: number; ticker: string; companyName: string; active: boolean };
type Row = Record<string, string | number | null>;
type View = "prices" | "filings" | "statements" | "fundamentals" | "insiders" | "ownership" | "conflicts" | "runs";

const views: { id: View; label: string; description: string; columns: { key: string; label: string }[] }[] = [
  { id: "prices", label: "Daily prices", description: "Tiingo end of day prices and corporate actions.", columns: [
    { key: "ticker", label: "TICKER" }, { key: "date", label: "DATE" }, { key: "close", label: "CLOSE" },
    { key: "adjustedClose", label: "ADJUSTED CLOSE" }, { key: "volume", label: "VOLUME" },
    { key: "dividendPerShare", label: "DIVIDEND / SHARE" }, { key: "splitFactor", label: "SPLIT" },
    { key: "currency", label: "CURRENCY" }, { key: "provider", label: "SOURCE" }, { key: "retrievedAt", label: "RETRIEVED" },
  ] },
  { id: "filings", label: "SEC filings", description: "Recent filings collected from the watched issuer’s SEC submissions.", columns: [
    { key: "ticker", label: "TICKER" }, { key: "form", label: "FORM" }, { key: "filedAt", label: "FILED" },
    { key: "reportingPeriodEnd", label: "PERIOD END" }, { key: "accession", label: "ACCESSION" },
    { key: "provider", label: "SOURCE" }, { key: "filingUrl", label: "DOCUMENT" },
  ] },
  { id: "statements", label: "SEC statements", description: "Company Facts XBRL values, with the SEC concept, unit, period, and filing provenance.", columns: [
    { key: "ticker", label: "TICKER" }, { key: "concept", label: "CONCEPT" }, { key: "value", label: "VALUE" },
    { key: "unit", label: "UNIT" }, { key: "periodStart", label: "PERIOD START" },
    { key: "reportingPeriodEnd", label: "PERIOD END" }, { key: "fiscalYear", label: "FY" },
    { key: "fiscalPeriod", label: "PERIOD" }, { key: "form", label: "FORM" }, { key: "publicationDate", label: "PUBLISHED" },
    { key: "accession", label: "ACCESSION" }, { key: "filingUrl", label: "FILING" }, { key: "quality", label: "QUALITY" },
  ] },
  { id: "fundamentals", label: "FMP metrics", description: "Supplementary metrics returned by the FMP endpoints configured for your subscription.", columns: [
    { key: "ticker", label: "TICKER" }, { key: "metric", label: "METRIC" }, { key: "value", label: "VALUE" },
    { key: "textValue", label: "TEXT" }, { key: "currency", label: "CURRENCY" }, { key: "unit", label: "UNIT" },
    { key: "observationDate", label: "OBSERVED" }, { key: "publicationDate", label: "PUBLISHED" },
    { key: "reportingPeriodEnd", label: "PERIOD END" }, { key: "endpoint", label: "ENDPOINT" },
    { key: "provider", label: "SOURCE" }, { key: "quality", label: "QUALITY" },
  ] },
  { id: "insiders", label: "Insider activity", description: "Non-derivative transaction rows parsed from new Form 4 filings.", columns: [
    { key: "ticker", label: "TICKER" }, { key: "owner", label: "REPORTING OWNER" }, { key: "transactionDate", label: "TRADE DATE" },
    { key: "security", label: "SECURITY" }, { key: "code", label: "CODE" }, { key: "shares", label: "SHARES" },
    { key: "pricePerShare", label: "PRICE / SHARE" }, { key: "acquiredDisposed", label: "A / D" },
    { key: "filedAt", label: "FILED" }, { key: "accession", label: "ACCESSION" },
  ] },
  { id: "ownership", label: "13F disclosures", description: "Manager-reported 13F positions found by the current SEC collection path. These are point-in-time filings, not current holdings.", columns: [
    { key: "manager", label: "MANAGER" }, { key: "issuer", label: "ISSUER" }, { key: "cusip", label: "CUSIP" },
    { key: "shares", label: "SHARES" }, { key: "sharesUnit", label: "SHARE TYPE" }, { key: "valueUsd", label: "VALUE (USD)" },
    { key: "reportingPeriodEnd", label: "AS OF" }, { key: "filedAt", label: "FILED" }, { key: "accession", label: "ACCESSION" },
  ] },
  { id: "conflicts", label: "Source conflicts", description: "Directly comparable SEC and FMP statement values flagged as materially different.", columns: [
    { key: "ticker", label: "TICKER" }, { key: "metric", label: "METRIC" }, { key: "reportingPeriodEnd", label: "PERIOD END" },
    { key: "providerA", label: "SOURCE A" }, { key: "valueA", label: "VALUE A" },
    { key: "providerB", label: "SOURCE B" }, { key: "valueB", label: "VALUE B" }, { key: "currency", label: "CURRENCY" },
  ] },
  { id: "runs", label: "Collection runs", description: "Recent provider job outcomes, including errors and skipped optional-provider runs.", columns: [
    { key: "provider", label: "PROVIDER" }, { key: "jobName", label: "JOB" }, { key: "status", label: "STATUS" },
    { key: "startedAt", label: "STARTED" }, { key: "finishedAt", label: "FINISHED" },
    { key: "securitiesChecked", label: "SECURITIES" }, { key: "recordsInserted", label: "RECORDS SAVED" }, { key: "errorSummary", label: "DETAIL / ERRORS" },
  ] },
];

export default function DataReviewPanel() {
  const [watchlist, setWatchlist] = useState<WatchlistItem[]>([]);
  const [view, setView] = useState<View>("prices");
  const [ticker, setTicker] = useState("");
  const [rows, setRows] = useState<Row[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [actionMessage, setActionMessage] = useState("");
  const [triggering, setTriggering] = useState(false);
  const config = views.find((item) => item.id === view)!;

  useEffect(() => {
    fetch("/api/watchlist", { cache: "no-store" }).then(async (response) => {
      if (response.ok) setWatchlist(await response.json());
    }).catch(() => undefined);
  }, []);

  const reload = useCallback(async () => {
    setLoading(true);
    try {
      const params = new URLSearchParams({ limit: "100" });
      if (view !== "runs") params.set("view", view);
      if (ticker && view !== "ownership" && view !== "runs") params.set("ticker", ticker);
      const endpoint = view === "runs" ? `/api/ingestion/runs?${params}` : `/api/research/data?${params}`;
      const response = await fetch(endpoint, { cache: "no-store" });
      const body = await response.json();
      if (!response.ok) throw new Error(body.message ?? body.detail ?? "Unable to load collected data.");
      setRows(body);
      setError("");
    } catch (reason) {
      setRows([]);
      setError(reason instanceof Error ? reason.message : "Unable to load collected data.");
    } finally {
      setLoading(false);
    }
  }, [ticker, view]);

  async function runCollection() {
    setTriggering(true);
    setError("");
    setActionMessage("");
    try {
      const response = await fetch("/api/ingestion/run", { method: "POST" });
      const body = await response.json();
      if (!response.ok) throw new Error(body.message ?? body.detail ?? "Unable to start collection.");
      setActionMessage(body.message ?? "Collection run queued.");
      setView("runs");
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : "Unable to start collection.");
    } finally {
      setTriggering(false);
    }
  }

  useEffect(() => { void reload(); }, [reload]);

  return <section className="panel data-review-panel" id="data-review">
    <div className="panel-header data-review-heading">
      <div><h2>Collected data</h2><p>Review saved provider observations with their reported dates and sources. Manual runs check Tiingo and Alpaca; Alpaca still waits for the configured end-of-day availability buffer.</p></div>
      <div className="data-review-actions">
        <button className="secondary-button" onClick={() => void runCollection()} disabled={triggering}>
          {triggering ? "Queueing…" : "Run collection"}
        </button>
        <button className="icon-button" onClick={() => void reload()} aria-label="Refresh collected data"><RefreshCw size={15}/></button>
      </div>
    </div>
    {actionMessage && <div className="run-trigger-message" role="status">{actionMessage}. Refresh Collection runs to check progress.</div>}
    <div className="review-controls">
      <div className="review-tabs" role="tablist" aria-label="Collected data type">
        {views.map((item) => <button key={item.id} role="tab" aria-selected={view === item.id}
          className={view === item.id ? "review-tab selected" : "review-tab"} onClick={() => setView(item.id)}>{item.label}</button>)}
      </div>
      <label className="ticker-filter"><span>{view === "ownership" ? "DISCLOSURES" : view === "runs" ? "SCOPE" : "SECURITY"}</span><select value={view === "ownership" || view === "runs" ? "" : ticker} disabled={view === "ownership" || view === "runs"} onChange={(event) => setTicker(event.target.value)}>
        <option value="">{view === "ownership" ? "All collected 13F rows" : view === "runs" ? "All provider jobs" : "All collected securities"}</option>{view !== "ownership" && view !== "runs" && watchlist.map((item) => <option key={item.id} value={item.ticker}>{item.ticker}{item.active ? " · active" : " · paused"}</option>)}
      </select></label>
    </div>
    <div className="review-caption"><span>{config.description}</span><span>{rows.length} {rows.length === 100 ? "or more " : ""}records</span></div>
    {error && <div className="watchlist-error" role="alert">{error}</div>}
    <div className="table-wrap review-table-wrap"><table className="review-table"><thead><tr>{config.columns.map((column) => <th key={column.key}>{column.label}</th>)}</tr></thead>
      <tbody>{rows.map((row, index) => <tr key={`${String(row.accession ?? row.date ?? row.reportingPeriodEnd ?? row.observationDate ?? index)}-${index}`}>
        {config.columns.map((column) => <td key={column.key} title={row[column.key] == null ? undefined : String(row[column.key])} className={column.key === "filingUrl" ? "url-cell" : ""}>
          {column.key === "filingUrl" && row[column.key] ? <a href={String(row[column.key])} target="_blank" rel="noreferrer">Open filing</a> : format(row[column.key])}
        </td>)}
      </tr>)}
      {!loading && rows.length === 0 && <tr><td className="review-empty" colSpan={config.columns.length}>{emptyMessage(view, ticker)}</td></tr>}
      {loading && rows.length === 0 && <tr><td className="review-empty" colSpan={config.columns.length}>Loading provider observations…</td></tr>}
      </tbody></table></div>
    <div className="panel-footer">Values remain separated by provider. Missing or unavailable values are not substituted. Timestamps are retrieval times; report and observation dates identify the provider data.</div>
  </section>;
}

function format(value: string | number | null | undefined) {
  if (value === null || value === undefined || value === "") return "—";
  if (typeof value === "number") return new Intl.NumberFormat("en-US", { maximumFractionDigits: 8 }).format(value);
  return value;
}

function emptyMessage(view: View, ticker: string) {
  if (view === "ownership") return "No 13F rows have been collected. The current SEC path only sees filings made by watched issuer CIKs; manager-to-issuer discovery is not yet available.";
  if (view === "runs") return "No ingestion runs are recorded yet.";
  return `No ${views.find((item) => item.id === view)?.label.toLowerCase()} have been collected${ticker ? ` for ${ticker}` : ""}. Data appears after the relevant provider is configured and an ingestion run succeeds.`;
}
