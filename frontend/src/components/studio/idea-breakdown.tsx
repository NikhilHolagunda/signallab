"use client";

import * as React from "react";
import Link from "next/link";
import { useParams, useRouter } from "next/navigation";
import { AlertTriangle, ArrowLeft, ExternalLink, Film, Loader2, RotateCw, Sparkles } from "lucide-react";

import { Notice } from "@/components/studio/studio-home";
import { Button } from "@/components/ui/button";
import { api, ApiError } from "@/lib/api";
import type { NodeDetail, VideoBreakdown } from "@/lib/types";

function clock(seconds: number): string {
  const s = Math.round(seconds);
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
}

/** One saved video: how it is made (breakdown), its notes, and a button to script your own. */
export function IdeaBreakdown() {
  const { id } = useParams<{ id: string }>();
  const router = useRouter();
  const [idea, setIdea] = React.useState<NodeDetail | null>(null);
  const [error, setError] = React.useState<string | null>(null);
  const [making, setMaking] = React.useState(false);
  const [reload, setReload] = React.useState(0);

  React.useEffect(() => {
    let cancelled = false;
    let timer: ReturnType<typeof setTimeout>;
    const load = async () => {
      try {
        const n = await api.node(id);
        if (cancelled) return;
        setIdea(n);
        if (n.status === "queued" || n.status === "processing") timer = setTimeout(load, 3000);
      } catch (e) {
        if (!cancelled) setError(e instanceof ApiError ? e.message : "Couldn't load this idea");
      }
    };
    void load();
    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [id, reload]);

  const retry = async () => {
    await api.retryReel(id).catch(() => undefined);
    setReload((r) => r + 1);
  };

  const makeScript = async () => {
    setMaking(true);
    setError(null);
    try {
      const s = await api.createScript([id], "", "");
      router.push(`/studio/scripts/${encodeURIComponent(s.id)}`);
    } catch (e) {
      setError(e instanceof ApiError ? e.message : "Couldn't make the script");
      setMaking(false);
    }
  };

  if (!idea) {
    return (
      <div className="flex flex-col gap-4">
        <BackLink />
        {error ? <Notice tone="bad">{error}</Notice> : <Loader2 className="size-5 animate-spin text-muted" />}
      </div>
    );
  }

  const working = idea.status === "queued" || idea.status === "processing";
  const b = idea.data.breakdown;
  const ext = idea.data.extraction;

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-col gap-3">
        <BackLink />
        <h1 className="text-2xl font-semibold tracking-tight sm:text-3xl">{idea.title}</h1>
        <div className="flex flex-wrap gap-2">
          {idea.status === "done" && (
            <Button variant="pink" onClick={() => void makeScript()} disabled={making}>
              {making ? <Loader2 className="animate-spin" /> : <Sparkles />}
              {making ? "Writing your script…" : "Make video script from this"}
            </Button>
          )}
          {idea.url && (
            <Button asChild variant="glass">
              <a href={idea.url} target="_blank" rel="noreferrer">
                <ExternalLink /> Open the original
              </a>
            </Button>
          )}
        </div>
        {making && <p className="text-xs text-dim">A local AI can take a minute or two. Keep this page open.</p>}
        {error && <Notice tone="bad">{error}</Notice>}
      </div>

      {working && (
        <div className="glass flex items-start gap-3 rounded-2xl p-4">
          <Loader2 className="mt-0.5 size-5 shrink-0 animate-spin text-cyan" />
          <div>
            <p className="font-medium">Watching the video…</p>
            <p className="mt-1 text-sm text-muted">
              Listening to the speech and looking at the pictures. On a normal PC this can take 5 to 15 minutes. You can
              leave this page and come back.
            </p>
          </div>
        </div>
      )}

      {idea.status === "failed" && (
        <div className="flex flex-col gap-2">
          <Notice tone="bad">
            <AlertTriangle className="mr-1.5 inline size-4" />
            {idea.errorMessage || "Something went wrong"}
          </Notice>
          <Button variant="danger" onClick={() => void retry()} className="self-start">
            <RotateCw /> Try again
          </Button>
        </div>
      )}

      {b && <Breakdown b={b} onRetry={() => void retry()} />}

      {idea.status === "done" && !b && idea.url && (
        <Notice tone="info">
          This video was saved before SignalLab could watch videos. Press Try again to get its breakdown.{" "}
          <button type="button" className="text-cyan underline" onClick={() => void retry()}>
            Try again
          </button>
        </Notice>
      )}

      {ext && (idea.summary || ext.concepts.length > 0 || ext.steps.length > 0) && (
        <section className="glass rounded-2xl p-4 sm:p-5">
          <h2 className="text-lg font-semibold">What it teaches</h2>
          {idea.summary && <p className="mt-2 text-sm leading-relaxed text-fg/90">{idea.summary}</p>}
          {ext.concepts.length > 0 && (
            <ul className="mt-3 flex flex-col gap-1 text-sm">
              {ext.concepts.map((c) => (
                <li key={c.name}>
                  <span className="font-medium text-cyan">{c.name}</span>
                  {c.explanation && <span className="text-muted"> — {c.explanation}</span>}
                </li>
              ))}
            </ul>
          )}
          {ext.steps.length > 0 && (
            <ol className="mt-3 list-decimal pl-5 text-sm text-fg/90">
              {ext.steps.map((s, i) => (
                <li key={i}>{s}</li>
              ))}
            </ol>
          )}
        </section>
      )}

      {idea.data.transcript && (
        <details className="glass rounded-2xl p-4 sm:p-5">
          <summary className="cursor-pointer text-lg font-semibold">Everything that was said</summary>
          <p className="mt-3 whitespace-pre-wrap text-sm leading-relaxed text-muted">{idea.data.transcript}</p>
        </details>
      )}
    </div>
  );
}

function Breakdown({ b, onRetry }: { b: VideoBreakdown; onRetry: () => void }) {
  const facts: [string, string][] = [
    ["Type of video", b.videoType],
    ["Format", b.format],
    ["Animation and editing", b.animationStyle],
    ["Look", b.visualStyle],
    ["Pace", b.pace],
    ["Hook (first seconds)", b.hook],
  ];
  return (
    <>
      {!b.visualsChecked && (
        <Notice tone="info">
          SignalLab only listened to this video. It didn&apos;t look at the pictures because the free picture AI is not
          on your PC yet. To add it, open PowerShell and run{" "}
          <code className="font-mono text-fg">ollama pull qwen3-vl:4b</code>, then{" "}
          <button type="button" className="text-cyan underline" onClick={onRetry}>
            try again
          </button>
          .
        </Notice>
      )}
      <section className="glass rounded-2xl p-4 sm:p-5">
        <h2 className="flex items-center gap-2 text-lg font-semibold">
          <Film className="size-5 text-cyan" /> Video breakdown
        </h2>
        <dl className="mt-3 grid gap-3 sm:grid-cols-2">
          {facts
            .filter(([, v]) => v && v.trim())
            .map(([k, v]) => (
              <div key={k} className="rounded-xl border border-line bg-black/20 p-3">
                <dt className="label">{k}</dt>
                <dd className="mt-1 text-sm text-fg/90">{v}</dd>
              </div>
            ))}
        </dl>
      </section>

      {b.scenes.length > 0 && (
        <section className="glass rounded-2xl p-4 sm:p-5">
          <h2 className="text-lg font-semibold">Scene by scene</h2>
          <ol className="mt-3 flex flex-col gap-3">
            {b.scenes.map((s, i) => (
              <li key={i} className="flex gap-3 rounded-xl border border-line bg-black/20 p-3">
                {s.thumb && (
                  // eslint-disable-next-line @next/next/no-img-element
                  <img
                    src={`data:image/jpeg;base64,${s.thumb}`}
                    alt={`Picture at ${clock(s.start)}`}
                    className="h-28 w-auto shrink-0 rounded-lg border border-line object-cover"
                  />
                )}
                <div className="min-w-0 text-sm">
                  <p className="font-mono text-xs text-cyan">{clock(s.start)}</p>
                  {s.shows && <p className="mt-1 text-fg/90">{s.shows}</p>}
                  {s.onScreenText && (
                    <p className="mt-1 text-muted">
                      Text on screen: <span className="text-fg">“{s.onScreenText}”</span>
                    </p>
                  )}
                  {s.said && <p className="mt-1 text-muted">Said: “{s.said}”</p>}
                </div>
              </li>
            ))}
          </ol>
        </section>
      )}

      {(b.whyItWorks.length > 0 || b.makeYourOwn.length > 0) && (
        <div className="grid gap-4 md:grid-cols-2">
          {b.whyItWorks.length > 0 && (
            <section className="glass rounded-2xl p-4 sm:p-5">
              <h2 className="text-lg font-semibold">Why it works</h2>
              <ul className="mt-2 list-disc pl-5 text-sm text-fg/90">
                {b.whyItWorks.map((w, i) => (
                  <li key={i}>{w}</li>
                ))}
              </ul>
            </section>
          )}
          {b.makeYourOwn.length > 0 && (
            <section className="glass rounded-2xl p-4 sm:p-5">
              <h2 className="text-lg font-semibold">Make your own like this</h2>
              <ol className="mt-2 list-decimal pl-5 text-sm text-fg/90">
                {b.makeYourOwn.map((w, i) => (
                  <li key={i}>{w}</li>
                ))}
              </ol>
            </section>
          )}
        </div>
      )}
      <p className="text-xs text-dim">
        Described by {b.writtenBy}
        {b.visionModel ? `, pictures checked by ${b.visionModel}` : ""}.
      </p>
    </>
  );
}

function BackLink() {
  return (
    <Link href="/studio" className="inline-flex items-center gap-2 text-sm text-muted hover:text-fg">
      <ArrowLeft className="size-4" /> Back to studio
    </Link>
  );
}
