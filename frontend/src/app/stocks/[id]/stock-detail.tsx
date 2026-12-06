"use client";

import { useCallback, useEffect, useState } from "react";
import { ArrowLeft, RefreshCw } from "lucide-react";

type WatchlistItem = {
  id: number; securityId: number; ticker: string; exchange: string; companyName: string; secCik: string; currency: string;
  active: boolean; latestPriceDate: string | null; latestClose: number | null; priceProvider: string | null; priceQuality: string | null;
};
type DataRow = Record<string, unknown>;
type Section = { title: string; view: string; columns: [string, string][]; empty: string };

const sections: Section[] = [
  { title: "Daily prices", view: "prices", columns: [["date", "Date"], ["open", "Open"], ["high", "High"], ["low", "Low"], ["close", "Close"], ["adjustedClose", "Adjusted close"], ["volume", "Volume"], ["currency", "Currency"], ["provider", "Source"]], empty: "No daily prices have been collected for this security." },
  { title: "Options daily summary", view: "options-summary", columns: [["observationDate", "Observation date"], ["feed", "Alpaca feed"], ["callVolume", "Call volume"], ["putVolume", "Put volume"], ["putCallVolumeRatio", "Put/call volume"], ["callOpenInterest", "Call open interest"], ["putOpenInterest", "Put open interest"], ["putCallOpenInterestRatio", "Put/call open interest"], ["premiumTraded", "Estimated premium"], ["averageCallImpliedVolatility", "Avg call IV"], ["averagePutImpliedVolatility", "Avg put IV"], ["medianCallImpliedVolatility", "Median call IV"], ["medianPutImpliedVolatility", "Median put IV"]], empty: "No end-of-day options observations have been collected. Summary totals cover selected contracts only." },
  { title: "Options expiration and strike concentration", view: "options-concentration", columns: [["observationDate", "Observation date"], ["expirationDate", "Expiration"], ["optionType", "Type"], ["strike", "Strike"], ["volume", "Volume"], ["openInterest", "Open interest"], ["feed", "Feed"]], empty: "No options concentration observations are available." },
  { title: "Options contracts", view: "options", columns: [["observationDate", "Observation date"], ["contractSymbol", "Contract"], ["optionType", "Type"], ["strike", "Strike"], ["expirationDate", "Expiration"], ["daysToExpiration", "DTE"], ["volume", "Daily volume"], ["tradeCount", "Trades"], ["vwap", "VWAP"], ["premiumTraded", "Estimated premium"], ["openInterest", "Open interest"], ["openInterestDate", "OI date"], ["openInterestChange", "OI change"], ["impliedVolatility", "IV"], ["delta", "Delta"], ["bid", "EOD bid"], ["ask", "EOD ask"], ["barTimestamp", "Bar timestamp"], ["tradeTimestamp", "Trade timestamp"], ["quoteTimestamp", "Quote timestamp"], ["retrievedAt", "Retrieved"], ["availability", "Field availability"], ["feed", "Feed"], ["provider", "Source"]], empty: "No end-of-day options observations have been collected." },
  { title: "Daily short-sale volume", view: "short-volume", columns: [["tradingDate", "Trading date"], ["market", "Market"], ["reportingFacility", "Reporting facility"], ["shortVolume", "Short volume"], ["shortExemptVolume", "Short exempt"], ["totalVolume", "Reported total"], ["shortVolumeRatio", "Short-volume ratio"], ["shortExemptRatio", "Short-exempt ratio"], ["changeFromPreviousTradingDay", "Change vs prior report"], ["rolling5DayAverage", "5-observation average"], ["provider", "Source"]], empty: "No FINRA daily short-sale-volume reports have been collected. These are facility reports, not consolidated market-wide short interest." },
  { title: "Latest reported short interest", view: "short-interest", columns: [["settlementDate", "Settlement date"], ["publicationDate", "Publication date"], ["shortInterestShares", "Short-interest shares"], ["previousShortInterestShares", "Previous shares"], ["changeShares", "Change"], ["changePercent", "Change %"], ["averageDailyVolume", "Average daily volume"], ["daysToCover", "Days to cover"], ["marketClass", "Listed market class"], ["provider", "Source"], ["retrievedAt", "Retrieved"]], empty: "No listed-market FINRA short-interest observation has been collected. Short interest is periodic and is shown by settlement date." },
  { title: "Supplementary fundamentals", view: "fundamentals", columns: [["metric", "Metric"], ["value", "Value"], ["textValue", "Text value"], ["currency", "Currency"], ["unit", "Unit"], ["observationDate", "Observed"], ["reportingPeriodEnd", "Period end"], ["provider", "Source"]], empty: "No supplementary fundamentals have been collected. FMP is optional." },
  { title: "SEC statement facts", view: "statements", columns: [["concept", "Concept"], ["value", "Value"], ["unit", "Unit"], ["currency", "Currency"], ["periodStart", "Period start"], ["reportingPeriodEnd", "Period end"], ["form", "Form"], ["publicationDate", "Filed"], ["provider", "Source"]], empty: "No SEC XBRL facts have been collected yet." },
  { title: "SEC filings", view: "filings", columns: [["form", "Form"], ["filedAt", "Filed"], ["reportingPeriodEnd", "Period end"], ["accession", "Accession"], ["provider", "Source"], ["filingUrl", "Filing"]], empty: "No SEC filings have been collected yet." },
  { title: "Insider transactions", view: "insiders", columns: [["owner", "Reporting owner"], ["transactionDate", "Transaction date"], ["security", "Security"], ["code", "Code"], ["shares", "Shares"], ["pricePerShare", "Price per share"], ["acquiredDisposed", "A/D"], ["filedAt", "Filed"]], empty: "No Form 4 transactions have been collected yet." },
];

export default function StockDetail({ id }: { id: string }) {
  const [security, setSecurity] = useState<WatchlistItem | null>(null);
  const [rows, setRows] = useState<Record<string, DataRow[]>>({});
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");

  const load = useCallback(async () => {
    setLoading(true);
    setError("");
    try {
      const response = await fetch("/api/watchlist", { cache: "no-store" });
      const items: WatchlistItem[] = await response.json();
      if (!response.ok) throw new Error("Unable to load watchlist security.");
      const match = items.find((item) => item.id === Number(id));
      if (!match) throw new Error("This security is no longer in the watchlist.");
      setSecurity(match);
      const results = await Promise.all(sections.map(async (section) => {
        const query = new URLSearchParams({ view: section.view, ticker: match.ticker, securityId: String(match.securityId), limit: "100" });
        const dataResponse = await fetch(`/api/research/data?${query}`, { cache: "no-store" });
        const data: DataRow[] = await dataResponse.json();
        if (!dataResponse.ok) throw new Error(`Unable to load ${section.title.toLowerCase()}.`);
        return [section.view, data] as const;
      }));
      setRows(Object.fromEntries(results));
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : "Unable to load collected stock data.");
    } finally {
      setLoading(false);
    }
  }, [id]);

  useEffect(() => { void load(); }, [load]);

  return <main className="stock-detail-shell">
    <header className="stock-detail-topbar"><a href="/" className="back-link"><ArrowLeft size={15}/> Back to watchlist</a><button className="icon-button" onClick={() => void load()} aria-label="Refresh stock details"><RefreshCw size={15}/></button></header>
    <div className="stock-detail-content">
      {error && <div className="watchlist-error" role="alert">{error}</div>}
      {security && <>
        <div className="stock-heading"><div><div className="eyebrow">WATCHLIST SECURITY · {security.exchange}</div><h1>{security.companyName} <span>{security.ticker}</span></h1><p>SEC CIK {security.secCik} · {security.active ? "Active collection" : "Collection paused"}</p></div><a className="secondary-button" href="/">Watchlist</a></div>
        <div className="metrics-grid stock-metrics">
          <article className="metric-card"><div className="metric-title">LATEST STORED CLOSE <span>{security.priceProvider ?? "Tiingo"}</span></div><div className={security.latestClose == null ? "muted-value" : "metric-value"}>{security.latestClose == null ? "Unavailable" : money(security.latestClose, security.currency)}</div><div className="metric-foot">{security.latestPriceDate ? `Observed ${security.latestPriceDate} · ${security.priceQuality ?? "provider reported"}` : "No price observation stored"}</div></article>
          <article className="metric-card"><div className="metric-title">SEC FILINGS <span>SEC EDGAR</span></div><div className="metric-value">{rows.filings?.length ?? "—"}</div><div className="metric-foot">{(rows.filings?.length ?? 0) === 100 ? "Latest 100 filings shown" : "Collected filings"}</div></article>
          <article className="metric-card"><div className="metric-title">STATEMENT FACTS <span>SEC XBRL</span></div><div className="metric-value">{rows.statements?.length ?? "—"}</div><div className="metric-foot">{(rows.statements?.length ?? 0) === 100 ? "Latest 100 observations shown" : "Reported facts"}</div></article>
          <article className="metric-card"><div className="metric-title">INSIDER TRANSACTIONS <span>FORM 4</span></div><div className="metric-value">{rows.insiders?.length ?? "—"}</div><div className="metric-foot">Collected transactions</div></article>
        </div>
        <div className="stock-data-note">Provider observations retain their source and reported dates. Alpaca feed is shown per observation; indicative data is not consolidated OPRA data. FINRA short-sale volume is reported by facility and should not be read as market-wide short interest. Short interest is periodic and dated by settlement date. Missing data means no observation is available; it is not treated as zero.</div>
        {sections.map((section) => <section className="panel stock-data-panel" key={section.view}>
          <div className="panel-header"><div><h2>{section.title}</h2><p>{rows[section.view]?.length === 100 ? "Showing up to 100 most recent records." : section.view === "options-summary" ? "Calculated totals cover selected contracts only. Estimated premium uses daily volume × VWAP × contract multiplier." : section.view === "short-interest" ? "The FINRA dataset response does not supply publication date; retrieval time is shown separately." : section.view === "short-volume" ? "Ratios and rolling averages are calculated per market and reporting facility. Facilities remain separate to prevent double counting." : "Values are shown as collected from the provider."}</p></div></div>
          <div className="table-wrap"><table className="stock-data-table"><thead><tr>{section.columns.map(([, label]) => <th key={label}>{label}</th>)}</tr></thead><tbody>
            {(rows[section.view] ?? []).map((row, index) => <tr key={`${String(row.accession ?? row.date ?? row.sourceRecordId ?? index)}-${index}`}>
              {section.columns.map(([key]) => <td key={key}>{key === "filingUrl" && row[key] ? <a href={String(row[key])} target="_blank" rel="noreferrer">Open filing</a> : display(row[key])}</td>)}
            </tr>)}
            {!loading && (rows[section.view] ?? []).length === 0 && <tr><td className="review-empty" colSpan={section.columns.length}>{section.empty}</td></tr>}
            {loading && (rows[section.view] ?? []).length === 0 && <tr><td className="review-empty" colSpan={section.columns.length}>Loading stored observations…</td></tr>}
          </tbody></table></div>
        </section>)}
      </>}
      {!loading && !security && !error && <div className="panel review-empty">This security was not found in your watchlist.</div>}
    </div>
  </main>;
}

function display(value: unknown) {
  if (value === undefined) return "—";
  if (value === null || value === "") return "—";
  if (typeof value === "number") return new Intl.NumberFormat("en-US", { maximumFractionDigits: 8 }).format(value);
  if (typeof value === "object") return JSON.stringify(value);
  return String(value);
}

function money(value: number, currency: string) {
  try { return new Intl.NumberFormat("en-US", { style: "currency", currency }).format(value); }
  catch { return `${value} ${currency}`; }
}
