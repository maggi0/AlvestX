import { ChevronDown } from "lucide-react";
import "./screener.css";
import "./screener-ux.css";
import ScreenerPanel from "./screener-panel";
import CompanySearch from "../company-search";
import WorkspaceNavigation from "../workspace-navigation";

export default function ScreenerPage() {
  return <main className="app-shell">
    <aside className="sidebar">
      <a className="brand" href="/"><span className="brand-mark">A</span><span>alvest<span className="brand-x">X</span><small>INVESTMENT INTELLIGENCE</small></span></a>
      <div className="workspace-switch"><span className="workspace-icon">P</span><span>Personal workspace<small>Research environment</small></span><ChevronDown size={15}/></div>
      <WorkspaceNavigation active="screener"/>
      <div className="sidebar-bottom"><div className="profile"><div className="avatar">AX</div><span>Researcher<small>Personal account</small></span><ChevronDown size={15}/></div></div>
    </aside>
    <section className="main-area"><header className="topbar"><div className="breadcrumb">Workspace <span>/</span> <b>Stock Screener</b></div><div className="top-actions"><CompanySearch/><span className="market-status"><i/> SEC universe · research only</span></div></header>
      <div className="content"><ScreenerPanel/><footer>ALVESTX <span>·</span> Investment research, grounded in data. <a href="/">Data sources & methodology</a></footer></div>
    </section>
  </main>;
}