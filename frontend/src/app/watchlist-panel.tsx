"use client";

import { FormEvent, useCallback, useEffect, useState } from "react";
import { Plus, RefreshCw, Trash2 } from "lucide-react";

type WatchlistItem = {
  id: number;
  securityId: number;
  ticker: string;
  exchange: string;
  companyName: string;
  secCik: string;
  currency: string;
  active: boolean;
  latestPriceDate: string | null;
  latestClose: number | null;
  priceProvider: string | null;
  priceFeed: string | null;
  priceQuality: string | null;
};

export default function WatchlistPanel() {
  const [items, setItems] = useState<WatchlistItem[]>([]);
  const [ticker, setTicker] = useState("");
  const [exchange, setExchange] = useState("");
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);

  const reload = useCallback(async () => {
    setLoading(true);
    try {
      const response = await fetch("/api/watchlist", { cache: "no-store" });
      const body = await response.json();
      if (!response.ok) throw new Error(body.message ?? body.detail ?? "Unable to load watchlist.");
      setItems(body);
      setError("");
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : "Unable to load watchlist.");
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => { void reload(); }, [reload]);

  async function addTicker(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setSaving(true);
    setError("");
    try {
      const response = await fetch("/api/watchlist", {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ ticker: ticker.trim(), exchange: exchange.trim() || null }),
      });
      const body = await response.json();
      if (!response.ok) throw new Error(body.message ?? body.detail ?? "Could not add ticker.");
      setTicker("");
      setExchange("");
      await reload();
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : "Could not add ticker.");
    } finally {
      setSaving(false);
    }
  }

  async function setActive(item: WatchlistItem) {
    await changeItem(item.id, "PATCH", { active: !item.active });
  }

  async function remove(item: WatchlistItem) {
    await changeItem(item.id, "DELETE");
  }

  async function changeItem(id: number, method: "PATCH" | "DELETE", body?: object) {
    setError("");
    try {
      const response = await fetch(`/api/watchlist/${id}`, {
        method,
        headers: body ? { "content-type": "application/json" } : undefined,
        body: body ? JSON.stringify(body) : undefined,
      });
      if (!response.ok) {
        const detail = await response.json().catch(() => ({}));
        throw new Error(detail.message ?? detail.detail ?? "Could not update watchlist.");
      }
      await reload();
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : "Could not update watchlist.");
    }
  }

  const activeCount = items.filter((item) => item.active).length;

  return <section className="panel watchlist-panel">
    <div className="panel-header">
      <div><h2>Watchlist</h2><p>{activeCount} active securities · updates are limited to this list</p></div>
      <button className="icon-button" onClick={() => void reload()} aria-label="Refresh watchlist"><RefreshCw size={15}/></button>
    </div>
    <form className="watchlist-form" onSubmit={addTicker}>
      <label><span>Ticker</span><input value={ticker} onChange={(event) => setTicker(event.target.value.toUpperCase())} placeholder="e.g. AAPL" required maxLength={20}/></label>
      <label><span>Exchange (optional if unique)</span><input value={exchange} onChange={(event) => setExchange(event.target.value)} placeholder="e.g. Nasdaq" maxLength={40}/></label>
      <button className="primary-button" disabled={saving}><Plus size={15}/>{saving ? "Adding…" : "Add ticker"}</button>
    </form>
    {error && <div className="watchlist-error" role="alert">{error}</div>}
    <div className="table-wrap">
      <table><thead><tr><th>COMPANY</th><th>EXCHANGE</th><th>LATEST EOD PRICE</th><th>STATE</th><th>ACTIONS</th></tr></thead>
        <tbody>
          {items.map((item) => <tr key={item.id} className={!item.active ? "inactive-row" : ""}>
            <td><a className="company-detail-link" href={`/stocks/${item.securityId}`}><div className="company-cell"><span className="ticker-icon">{item.ticker.slice(0, 1)}</span><span><b>{item.ticker}</b><small>{item.companyName} · CIK {item.secCik}</small></span></div></a></td>
            <td>{item.exchange}</td>
            <td className="price">{item.latestClose == null ? <span className="unavailable">Not collected</span> : <><b>{new Intl.NumberFormat("en-US", { style: "currency", currency: item.currency }).format(item.latestClose)}</b><small className="price-date">{item.latestPriceDate} · {item.priceProvider}{item.priceFeed ? ` · ${item.priceFeed.toUpperCase()}` : ""}</small></>}</td>
            <td><span className={`watchlist-state ${item.active ? "is-active" : "is-paused"}`}>{item.active ? "Active" : "Paused"}</span></td>
            <td><div className="watchlist-actions"><button onClick={() => void setActive(item)}>{item.active ? "Deactivate" : "Activate"}</button><button className="remove-action" aria-label={`Remove ${item.ticker}`} onClick={() => void remove(item)}><Trash2 size={14}/></button></div></td>
          </tr>)}
          {!loading && items.length === 0 && <tr><td className="watchlist-empty" colSpan={5}>Your watchlist is empty. Add a ticker to start collecting SEC filings and daily market data.</td></tr>}
          {loading && items.length === 0 && <tr><td className="watchlist-empty" colSpan={5}>Loading watchlist…</td></tr>}
        </tbody>
      </table>
    </div>
    <div className="panel-footer">Prices are provider-reported EOD observations. Alpaca Basic prices use IEX-only data, not consolidated US-market coverage; SEC filings are linked to the issuer CIK.</div>
  </section>;
}
