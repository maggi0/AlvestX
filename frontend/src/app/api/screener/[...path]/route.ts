import { NextRequest, NextResponse } from "next/server";

const apiBase = () => process.env.ALVESTX_API_BASE_URL ?? "http://localhost:8080";
const getPaths = new Set(["metrics", "summary", "presets", "saved-screens"]);
const postPaths = new Set(["query", "export", "compare", "saved-screens"]);

type Context = { params: Promise<{ path: string[] }> };

export async function GET(request: NextRequest, context: Context) {
  return proxy(request, context, "GET");
}

export async function POST(request: NextRequest, context: Context) {
  return proxy(request, context, "POST");
}

export async function PUT(request: NextRequest, context: Context) {
  return proxy(request, context, "PUT");
}

export async function DELETE(request: NextRequest, context: Context) {
  return proxy(request, context, "DELETE");
}

async function proxy(request: NextRequest, context: Context, method: "GET" | "POST" | "PUT" | "DELETE") {
  const { path } = await context.params;
  const operation = path[0] ?? "";
  const savedScreenItemPath = path.length === 2 && path[0] === "saved-screens" && /^\d+$/.test(path[1]);
  const simplePath = path.length === 1;
  const allowed = method === "GET" ? simplePath && getPaths.has(operation)
    : method === "POST" ? simplePath && postPaths.has(operation)
      : (method === "PUT" || method === "DELETE") && savedScreenItemPath;
  if (!allowed) {
    return NextResponse.json({ message: "Screener endpoint not found." }, { status: 404 });
  }

  try {
    const query = request.nextUrl.searchParams.toString();
    const response = await fetch(`${apiBase()}/api/screener/${path.join("/")}${query ? `?${query}` : ""}`, {
      method,
      headers: method === "POST" || method === "PUT" ? { "content-type": request.headers.get("content-type") ?? "application/json" } : undefined,
      body: method === "POST" || method === "PUT" ? await request.text() : undefined,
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