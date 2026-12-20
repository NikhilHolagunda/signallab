"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { Clapperboard, LogOut, Orbit } from "lucide-react";

import { useAuth } from "@/components/providers/auth-provider";
import { Button } from "@/components/ui/button";
import { cn } from "@/lib/utils";

export function StudioHeader() {
  const { logout } = useAuth();
  const pathname = usePathname();
  const onStudio = pathname === "/studio";
  return (
    <header className="flex flex-wrap items-center gap-3 py-5">
      <Link href="/" className="font-display text-2xl font-bold tracking-tight">
        SIGNAL<span className="text-cyan">/</span>LAB
      </Link>
      <nav className="ml-auto flex items-center gap-2">
        <Button asChild variant={onStudio ? "neon" : "ghost"} size="sm">
          <Link href="/studio" className={cn(onStudio && "pointer-events-none")}>
            <Clapperboard /> Studio
          </Link>
        </Button>
        <Button asChild variant="ghost" size="sm">
          <Link href="/app">
            <Orbit /> 3D map
          </Link>
        </Button>
        <Button variant="ghost" size="sm" onClick={() => void logout()} aria-label="Sign out">
          <LogOut />
        </Button>
      </nav>
    </header>
  );
}
