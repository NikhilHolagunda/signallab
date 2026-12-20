import type { Metadata } from "next";

import { RequireAuth } from "@/components/providers/auth-provider";
import { StudioHeader } from "@/components/studio/studio-header";

export const metadata: Metadata = { title: "Studio" };

/** Protected shell for the video idea studio: a plain 2D page, no 3D scene. */
export default function StudioLayout({ children }: { children: React.ReactNode }) {
  return (
    <RequireAuth>
      <div className="mx-auto min-h-dvh max-w-6xl px-4 pb-16 sm:px-6">
        <StudioHeader />
        {children}
      </div>
    </RequireAuth>
  );
}
