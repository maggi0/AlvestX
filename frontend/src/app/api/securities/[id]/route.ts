import { NextResponse } from "next/server";

const apiBase = () => process.env.ALVESTX_API_BASE_URL ?? "http://localhost:8080";

type Context = { params: Promise<{ id: string }> };

export async function GET(_request: Request, context: Context) {
  const { id } = await context.params;
  try {
    const response = await fetch(`${apiBase()}/api/securities/${encodeURIComponent(id)}`, { cache: "no-store" });
    const body = await response.text();
    const contentType = response.headers.get("content-type");
    return new NextResponse(body || null, {
      status: response.status,
      headers: contentType ? { "content-type": contentType } : undefined,
    });
  } catch {
    return NextResponse.json({ message: "API is unavailable. Start the Docker Compose stack and try again." }, { status: 503 });
  }
}