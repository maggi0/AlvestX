import StockDetail from "./stock-detail";

export default async function StockPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  return <StockDetail id={id} />;
}
