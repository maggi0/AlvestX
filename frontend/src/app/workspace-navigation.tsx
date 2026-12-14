import { BarChart3, LayoutDashboard, Search } from "lucide-react";

const sections = [
  { title: "Workspace", links: [
    { name: "Dashboard", icon: LayoutDashboard, href: "/", id: "dashboard" },
    { name: "Stock screener", icon: Search, href: "/screener", id: "screener" },
  ] },
  { title: "Research", links: [
    { name: "Strategy lab", icon: BarChart3, href: "/strategies", id: "strategies" },
    { name: "Collected data", icon: BarChart3, href: "/#data-review", id: "data" },
  ] },
];

export default function WorkspaceNavigation({ active }: { active: string }) {
  return <nav>{sections.map((section) => <section key={section.title}>
    <p className="nav-label">{section.title}</p>
    {section.links.map(({ name, icon: Icon, href, id }) => <a key={id} className={`nav-link ${id === active ? "active" : ""}`} href={href}>
      <Icon size={17}/>{name}
    </a>)}
  </section>)}</nav>;
}