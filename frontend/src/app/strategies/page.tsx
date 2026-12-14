import { ChevronDown } from "lucide-react";
import CompanySearch from "../company-search";
import WorkspaceNavigation from "../workspace-navigation";
import StrategyPanel from "./strategy-panel";
import "./strategies.css";

export default function StrategiesPage() {
  return <main className="app-shell">
    <aside className="sidebar">
      <a className="brand" href="/"><span className="brand-mark">A</span><span>alvest<span className="brand-x">X</span><small>INVESTMENT INTELLIGENCE</small></span></a>
      <div className="workspace-switch"><span className="workspace-icon">P</span><span>Personal workspace<small>Research environment</small></span><ChevronDown size={15}/></div>
      <WorkspaceNavigation active="strategies"/>
      <div className="sidebar-bottom"><div className="profile"><div className="avatar">AX</div><span>Researcher<small>Personal account</small></span><ChevronDown size={15}/></div></div>
    </aside>
    <section className="main-area"><header className="topbar"><div className="breadcrumb">Research <span>/</span> <b>Strategy lab</b></div><div className="top-actions"><CompanySearch/><span className="market-status"><i/> Historical data · research only</span></div></header>
      <div className="content"><StrategyPanel/><footer>ALVESTX <span>·</span> Investment research, grounded in data. <a href="/">Data sources &amp; methodology</a></footer></div>
    </section>
  </main>;
}