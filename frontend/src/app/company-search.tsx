"use client";

import { Search } from "lucide-react";
import { useEffect, useRef, useState } from "react";

type SearchResult = { securityId: number; ticker: string; exchange: string; companyName: string; secCik: string };

export default function CompanySearch() {
  const [query, setQuery] = useState("");
  const [results, setResults] = useState<SearchResult[]>([]);
  const [open, setOpen] = useState(false);
  const [highlighted, setHighlighted] = useState(0);
  const requestId = useRef(0);

  useEffect(() => {
    const normalized = query.trim();
    if (normalized.length < 1) {
      setResults([]);
      setOpen(false);
      return;
    }
    const id = ++requestId.current;
    const timer = window.setTimeout(async () => {
      try {
        const response = await fetch(`/api/securities/search?q=${encodeURIComponent(normalized)}&limit=8`, { cache: "no-store" });
        const data: unknown = await response.json();
        if (id === requestId.current) {
          setResults(response.ok && Array.isArray(data) ? data as SearchResult[] : []);
          setHighlighted(0);
          setOpen(true);
        }
      } catch {
        if (id === requestId.current) setResults([]);
      }
    }, 180);
    return () => window.clearTimeout(timer);
  }, [query]);

  function navigateTo(result: SearchResult | undefined) {
    if (result) window.location.assign(`/stocks/${result.securityId}`);
  }

  return <div className="company-search" onBlur={(event) => {
    if (!event.currentTarget.contains(event.relatedTarget as Node | null)) setOpen(false);
  }}>
    <label className="company-search-input"><Search size={16}/><input aria-label="Search company ticker or name" value={query}
      onChange={(event) => setQuery(event.target.value)} onFocus={() => results.length > 0 && setOpen(true)}
      onKeyDown={(event) => {
        if (event.key === "ArrowDown" && results.length) { event.preventDefault(); setHighlighted((index) => (index + 1) % results.length); }
        if (event.key === "ArrowUp" && results.length) { event.preventDefault(); setHighlighted((index) => (index + results.length - 1) % results.length); }
        if (event.key === "Enter") { event.preventDefault(); navigateTo(results[highlighted]); }
        if (event.key === "Escape") setOpen(false);
      }} placeholder="Find a ticker or company…"/></label>
    {open && <div className="company-search-results" role="listbox" aria-label="Matching companies">
      {results.map((result, index) => <a key={result.securityId} href={`/stocks/${result.securityId}`} role="option"
        aria-selected={highlighted === index} className={highlighted === index ? "highlighted" : ""}
        onMouseEnter={() => setHighlighted(index)}>
        <span className="company-search-ticker">{result.ticker}<small>{result.exchange}</small></span>
        <span className="company-search-name">{result.companyName}<small>CIK {result.secCik}</small></span>
      </a>)}
      {!results.length && <p>No matching SEC-mapped listings.</p>}
    </div>}
  </div>;
}