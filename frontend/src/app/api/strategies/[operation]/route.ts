import { NextRequest, NextResponse } from "next/server";

const apiBase = () => process.env.ALVESTX_API_BASE_URL ?? "http://localhost:8080";

type Context = { params: Promise<{ operation: string }> };

export async function GET(request: NextRequest, context: Context) {
  const { operation } = await context.params;
  if (operation !== "coverage" && operation !== "metrics") return NextResponse.json({ message: "Strategy endpoint not found." }, { status: 404 });
  return proxy(request, operation, "GET");
}

export async function POST(request: NextRequest, context: Context) {
  const { operation } = await context.params;
  if (operation !== "compare") return NextResponse.json({ message: "Strategy endpoint not found." }, { status: 404 });
  return proxy(request, operation, "POST");
}

async function proxy(request: NextRequest, operation: string, method: "GET" | "POST") {
  try {
    const response = await fetch(`${apiBase()}/api/strategies/${operation}`, {
      method,
      headers: method === "POST" ? { "content-type": "application/json" } : undefined,
      body: method === "POST" ? await request.text() : undefined,
      cache: "no-store",
    });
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