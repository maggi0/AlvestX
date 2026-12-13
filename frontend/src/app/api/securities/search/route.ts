import { NextRequest, NextResponse } from "next/server";

const apiBase = () => process.env.ALVESTX_API_BASE_URL ?? "http://localhost:8080";

export async function GET(request: NextRequest) {
  try {
    const query = request.nextUrl.searchParams.toString();
    const response = await fetch(`${apiBase()}/api/securities/search?${query}`, { cache: "no-store" });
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