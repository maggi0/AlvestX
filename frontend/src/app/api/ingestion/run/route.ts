import { NextResponse } from "next/server";

const apiBase = () => process.env.ALVESTX_API_BASE_URL ?? "http://localhost:8080";

export async function POST() {
  try {
    const response = await fetch(`${apiBase()}/api/ingestion/run`, { method: "POST", cache: "no-store" });
    return new NextResponse(await response.text(), {
      status: response.status,
      headers: { "content-type": "application/json" },
    });
  } catch {
    return NextResponse.json({ message: "API is unavailable. Start the Docker Compose stack and try again." }, { status: 503 });
  }
}
