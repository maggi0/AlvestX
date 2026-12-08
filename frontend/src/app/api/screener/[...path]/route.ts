import { NextRequest, NextResponse } from "next/server";

const apiBase = () => process.env.ALVESTX_API_BASE_URL ?? "http://localhost:8080";
const getPaths = new Set(["metrics", "summary"]);
const postPaths = new Set(["query", "export"]);

type Context = { params: Promise<{ path: string[] }> };

export async function GET(request: NextRequest, context: Context) {
  return proxy(request, context, "GET");
}

export async function POST(request: NextRequest, context: Context) {
  return proxy(request, context, "POST");
}

async function proxy(request: NextRequest, context: Context, method: "GET" | "POST") {
  const { path } = await context.params;
  const operation = path.length === 1 ? path[0] : "";
  if ((method === "GET" && !getPaths.has(operation)) || (method === "POST" && !postPaths.has(operation))) {
    return NextResponse.json({ message: "Screener endpoint not found." }, { status: 404 });
  }

  try {
    const query = request.nextUrl.searchParams.toString();
    const response = await fetch(`${apiBase()}/api/screener/${operation}${query ? `?${query}` : ""}`, {
      method,
      headers: method === "POST" ? { "content-type": request.headers.get("content-type") ?? "application/json" } : undefined,
      body: method === "POST" ? await request.text() : undefined,
      cache: "no-store",
    });
    const body = await response.text();
    const headers = new Headers();
    const contentType = response.headers.get("content-type");
    const disposition = response.headers.get("content-disposition");
    if (contentType) headers.set("content-type", contentType);
    if (disposition) headers.set("content-disposition", disposition);
    return new NextResponse(body || null, { status: response.status, headers });
  } catch {
    return NextResponse.json({ message: "API is unavailable. Start the Docker Compose stack and try again." }, { status: 503 });
  }
}