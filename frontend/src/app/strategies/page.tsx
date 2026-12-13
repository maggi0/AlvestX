import { BarChart3, BriefcaseBusiness, ChevronDown, CircleHelp, LayoutDashboard, Search, Settings2, ShieldCheck, Sparkles, Telescope } from "lucide-react";
import CompanySearch from "../company-search";
import StrategyPanel from "./strategy-panel";
import "./strategies.css";

const links = [
  { name: "Dashboard", icon: LayoutDashboard, href: "/" },
  { name: "Discover", icon: Telescope, href: "/screener" },
  { name: "Screener", icon: Search, href: "/screener" },
  { name: "Strategy lab", icon: BarChart3, href: "/strategies" },
  { name: "Collected data", icon: BarChart3, href: "/#data-review" },
  { name: "AI agents", icon: Sparkles, href: "#" },
  { name: "Portfolio", icon: BriefcaseBusiness, href: "/strategies" },
  { name: "Risk analytics", icon: ShieldCheck, href: "#" },
];

export default function StrategiesPage() {
  return <main className="app-shell">
    <aside className="sidebar">
      <a className="brand" href="/"><span className="brand-mark">A</span><span>alvest<span className="brand-x">X</span><small>INVESTMENT INTELLIGENCE</small></span></a>
      <div className="workspace-switch"><span className="workspace-icon">P</span><span>Personal workspace<small>Research environment</small></span><ChevronDown size={15}/></div>
      <nav><section><p className="nav-label">Workspace</p>{links.slice(0, 3).map(({ name, icon: Icon, href }) => <a key={name} className="nav-link" href={href}><Icon size={17}/>{name}</a>)}</section>
        <section><p className="nav-label">Research</p>{links.slice(3).map(({ name, icon: Icon, href }) => <a key={name} className={`nav-link ${name === "Strategy lab" ? "active" : ""}`} href={href}><Icon size={17}/>{name}{name === "AI agents" && <span className="soon">SOON</span>}</a>)}</section></nav>
      <div className="sidebar-bottom"><a className="nav-link" href="#"><Settings2 size={17}/>Settings</a><a className="nav-link" href="#"><CircleHelp size={17}/>Help &amp; feedback</a><div className="profile"><div className="avatar">AX</div><span>Researcher<small>Personal account</small></span><ChevronDown size={15}/></div></div>
    </aside>
    <section className="main-area"><header className="topbar"><div className="breadcrumb">Research <span>/</span> <b>Strategy lab</b></div><div className="top-actions"><CompanySearch/><span className="market-status"><i/> Historical data · research only</span></div></header>
      <div className="content"><StrategyPanel/><footer>ALVESTX <span>·</span> Investment research, grounded in data. <a href="/">Data sources &amp; methodology</a></footer></div>
    </section>
  </main>;
}