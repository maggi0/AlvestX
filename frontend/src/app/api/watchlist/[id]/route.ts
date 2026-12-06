import { NextRequest, NextResponse } from "next/server";

const apiBase = () => process.env.ALVESTX_API_BASE_URL ?? "http://localhost:8080";

type Context = { params: Promise<{ id: string }> };

export async function PATCH(request: NextRequest, context: Context) {
  const { id } = await context.params;
  return proxy(request, `${apiBase()}/api/watchlist/${encodeURIComponent(id)}`, "PATCH");
}

export async function DELETE(request: NextRequest, context: Context) {
  const { id } = await context.params;
  return proxy(request, `${apiBase()}/api/watchlist/${encodeURIComponent(id)}`, "DELETE");
}

async function proxy(request: NextRequest, url: string, method: "PATCH" | "DELETE") {
  try {
    const response = await fetch(url, {
      method,
      headers: method === "PATCH" ? { "content-type": "application/json" } : undefined,
      body: method === "PATCH" ? await request.text() : undefined,
      cache: "no-store",
    });
    const body = await response.text();
    return new NextResponse(body || null, { status: response.status, headers: body ? { "content-type": "application/json" } : undefined });
  } catch {
    return NextResponse.json({ message: "API is unavailable. Start the Docker Compose stack and try again." }, { status: 503 });
  }
}
