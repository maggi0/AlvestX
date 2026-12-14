import { ChevronDown, ShieldCheck } from "lucide-react";
import WatchlistPanel from "./watchlist-panel";
import DataReviewPanel from "./data-review-panel";
import CompanySearch from "./company-search";
import WorkspaceNavigation from "./workspace-navigation";

export default function Home() {
  return <main className="app-shell">
    <aside className="sidebar">
      <a className="brand" href="/"><span className="brand-mark">A</span><span>alvest<span className="brand-x">X</span><small>INVESTMENT INTELLIGENCE</small></span></a>
      <div className="workspace-switch"><span className="workspace-icon">P</span><span>Personal workspace<small>Research environment</small></span><ChevronDown size={15}/></div>
      <WorkspaceNavigation active="dashboard"/>
      <div className="sidebar-bottom"><div className="profile"><div className="avatar">AX</div><span>Researcher<small>Personal account</small></span><ChevronDown size={15}/></div></div>
    </aside>
    <section className="main-area">
      <header className="topbar"><div className="breadcrumb">Workspace <span>/</span> <b>Dashboard</b></div><div className="top-actions"><CompanySearch/><span className="market-status"><i/> US equity schedule</span></div></header>
      <div className="content">
        <div className="page-heading"><div><div className="eyebrow">FOCUSED DAILY COLLECTION</div><h1>Your research desk</h1><p>Manage the companies whose filings and end-of-day data you collect.</p></div></div>
        <div className="notice"><span className="notice-icon"><ShieldCheck size={17}/></span><span><b>Provider data stays traceable.</b> Prices are unavailable until Tiingo is configured and a collection completes. FMP is optional; missing provider data is shown as unavailable.</span></div>
        <WatchlistPanel />
        <DataReviewPanel />
        <section className="panel activity-panel ingestion-note"><div className="panel-header"><div><h2>Collection schedule</h2><p>Only active watchlist securities are polled.</p></div></div><div className="schedule-list"><div><span className="schedule-mark sec-mark">SEC</span><span><b>SEC EDGAR</b><small>Submissions polling runs on the configured interval. No API key required.</small></span></div><div><span className="schedule-mark tiingo-mark">EOD</span><span><b>Tiingo</b><small>Daily prices are collected after 8:30 PM US Eastern on trading days, respecting the configured request budget.</small></span></div><div><span className="schedule-mark fmp-mark">FMP</span><span><b>Financial Modeling Prep</b><small>Supplementary endpoints run only when an API key and endpoint list are configured.</small></span></div></div><div className="activity-note"><span className="dot"/> AI research agents are not enabled.</div></section>
        <footer>ALVESTX <span>·</span> Investment research, grounded in data. <a href="#">Data sources & methodology</a></footer>
      </div>
    </section>
  </main>;
}
