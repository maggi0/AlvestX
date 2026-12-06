import type { Metadata } from "next";
import "./globals.css";

export const metadata: Metadata = {
  title: "AlvestX | Investment Intelligence",
  description: "Evidence-led investment research and portfolio intelligence.",
};

export default function RootLayout({ children }: Readonly<{ children: React.ReactNode }>) {
  return <html lang="en"><body>{children}</body></html>;
}
