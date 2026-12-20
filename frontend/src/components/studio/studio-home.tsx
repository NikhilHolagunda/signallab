"use client";

import * as React from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import {
  AlertTriangle,
  Check,
  Clapperboard,
  FileText,
  Link2,
  Loader2,
  NotebookPen,
  RotateCw,
  Trash2,
} from "lucide-react";

import { Button } from "@/components/ui/button";
import { Input, Textarea } from "@/components/ui/input";
import { api, ApiError } from "@/lib/api";
import type { NodeSummary, ScriptSummary } from "@/lib/types";
import { cn, timeAgo } from "@/lib/utils";

const MAX_PICK = 5;
const POLL_MS = 4000;

/**
 * The studio home: save ideas (video links or pasted notes), tick 1-5 of them and turn
 * them into a video script for the free video maker.
 */
export function StudioHome() {
  const router = useRouter();
  const [ideas, setIdeas] = React.useState<NodeSummary[] | null>(null);
  const [scripts, setScripts] = React.useState<ScriptSummary[] | null>(null);
  const [picked, setPicked] = React.useState<string[]>([]);
  const [error, setError] = React.useState<string | null>(null);

  const loadIdeas = React.useCallback(async () => {
    try {
      setIdeas(await api.reels());
    } catch (e) {
      setError(e instanceof ApiError ? e.message : "Couldn't load your ideas");
    }
  }, []);

  React.useEffect(() => {
    void loadIdeas();
    api.scripts().then(setScripts, () => setScripts([]));
  }, [loadIdeas]);

  // While anything is still being processed, check again every few seconds.
  const busy = ideas?.some((i) => i.status === "queued" || i.status === "processing") ?? false;
  React.useEffect(() => {
    if (!busy) return;
    const t = setInterval(() => void loadIdeas(), POLL_MS);
    return () => clearInterval(t);
  }, [busy, loadIdeas]);

  const toggle = (id: string) =>
    setPicked((p) => (p.includes(id) ? p.filter((x) => x !== id) : p.length < MAX_PICK ? [...p, id] : p));

  const remove = async (id: string) => {
    await api.deleteNode(id).catch(() => undefined);
    setPicked((p) => p.filter((x) => x !== id));
    void loadIdeas();
  };

  const retry = async (id: string) => {
    await api.retryReel(id).catch((e) => setError(e instanceof ApiError ? e.message : "Retry failed"));
    void loadIdeas();
  };

  return (
    <div className="grid gap-6 lg:grid-cols-[1.4fr_1fr]">
      <section className="flex flex-col gap-4">
        <Intro />
        <AddIdea onAdded={loadIdeas} />
        {error && <Notice tone="bad">{error}</Notice>}
        <div className="glass rounded-2xl p-4 sm:p-5">
          <div className="mb-3 flex items-baseline justify-between">
            <h2 className="text-lg font-semibold">My ideas</h2>
            <span className="text-xs text-dim">Tick up to {MAX_PICK} to make a video script</span>
          </div>
          {ideas === null ? (
            <Loading />
          ) : ideas.length === 0 ? (
            <p className="py-6 text-center text-sm text-muted">
              No ideas yet. Paste a video link or some notes above.
            </p>
          ) : (
            <ul className="flex flex-col gap-2">
              {ideas.map((idea) => (
                <IdeaRow
                  key={idea.id}
                  idea={idea}
                  picked={picked.includes(idea.id)}
                  canPick={picked.length < MAX_PICK}
                  onToggle={() => toggle(idea.id)}
                  onRetry={() => void retry(idea.id)}
                  onDelete={() => void remove(idea.id)}
                />
              ))}
            </ul>
          )}
        </div>
      </section>

      <aside className="flex flex-col gap-4">
        <MakeScript
          picked={picked}
          ideas={ideas ?? []}
          onCreated={(id) => router.push(`/studio/scripts/${encodeURIComponent(id)}`)}
        />
        <ScriptsList scripts={scripts} />
      </aside>
    </div>
  );
}

function Intro() {
  return (
    <div className="pt-2">
      <h1 className="text-3xl font-semibold tracking-tight">Video idea studio</h1>
      <ol className="mt-3 grid gap-1 text-sm text-muted sm:grid-cols-3">
        <li>
          <span className="text-cyan">1.</span> Save a video link or your notes
        </li>
        <li>
          <span className="text-cyan">2.</span> Tick the ideas you want to talk about
        </li>
        <li>
          <span className="text-cyan">3.</span> Press <em>Make video script</em>
        </li>
      </ol>
    </div>
  );
}

function AddIdea({ onAdded }: { onAdded: () => Promise<void> }) {
  const [mode, setMode] = React.useState<"link" | "text">("link");
  const [url, setUrl] = React.useState("");
  const [title, setTitle] = React.useState("");
  const [text, setText] = React.useState("");
  const [busy, setBusy] = React.useState(false);
  const [message, setMessage] = React.useState<{ tone: "good" | "bad"; text: string } | null>(null);

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setMessage(null);
    try {
      const res = mode === "link" ? await api.addReel(url.trim()) : await api.addText(title.trim(), text);
      setMessage({
        tone: "good",
        text: res.duplicate ? "You already saved this one." : "Saved. Notes will appear in a minute or two.",
      });
      setUrl("");
      setTitle("");
      setText("");
      await onAdded();
    } catch (err) {
      setMessage({ tone: "bad", text: err instanceof ApiError ? err.message : "Couldn't save that" });
    } finally {
      setBusy(false);
    }
  };

  return (
    <form onSubmit={submit} className="glass rounded-2xl p-4 sm:p-5">
      <div className="mb-3 flex gap-2">
        <Button
          type="button"
          size="sm"
          variant={mode === "link" ? "neon" : "ghost"}
          onClick={() => setMode("link")}
        >
          <Link2 /> Video link
        </Button>
        <Button
          type="button"
          size="sm"
          variant={mode === "text" ? "neon" : "ghost"}
          onClick={() => setMode("text")}
        >
          <NotebookPen /> Paste notes
        </Button>
      </div>
      {mode === "link" ? (
        <div className="flex flex-col gap-2 sm:flex-row">
          <Input
            value={url}
            onChange={(e) => setUrl(e.target.value)}
            placeholder="https://www.youtube.com/watch?v=…  (YouTube, TikTok or Instagram)"
            aria-label="Video link"
            required
          />
          <Button type="submit" variant="neon" disabled={busy || !url.trim()} className="h-10">
            {busy ? <Loader2 className="animate-spin" /> : null} Save idea
          </Button>
        </div>
      ) : (
        <div className="flex flex-col gap-2">
          <Input
            value={title}
            onChange={(e) => setTitle(e.target.value)}
            placeholder="Title (optional)"
            aria-label="Title"
            maxLength={300}
            className="font-sans"
          />
          <Textarea
            value={text}
            onChange={(e) => setText(e.target.value)}
            placeholder="Paste notes, a blog post or a video transcript (at least 8 words)"
            aria-label="Notes"
            className="min-h-32 font-sans"
            required
          />
          <Button type="submit" variant="neon" disabled={busy || !text.trim()} className="self-end">
            {busy ? <Loader2 className="animate-spin" /> : null} Save idea
          </Button>
        </div>
      )}
      {mode === "link" && (
        <p className="mt-2 text-xs text-dim">
          YouTube and TikTok work straight away. Instagram needs a cookies file (see the README).
        </p>
      )}
      {message && (
        <Notice tone={message.tone} className="mt-3">
          {message.text}
        </Notice>
      )}
    </form>
  );
}

function IdeaRow({
  idea,
  picked,
  canPick,
  onToggle,
  onRetry,
  onDelete,
}: {
  idea: NodeSummary;
  picked: boolean;
  canPick: boolean;
  onToggle: () => void;
  onRetry: () => void;
  onDelete: () => void;
}) {
  const ready = idea.status === "done";
  const working = idea.status === "queued" || idea.status === "processing";
  return (
    <li
      className={cn(
        "flex items-start gap-3 rounded-xl border border-line bg-black/20 px-3 py-2.5 transition",
        picked && "border-neon-cyan/50 bg-neon-cyan/5",
      )}
    >
      <button
        type="button"
        role="checkbox"
        aria-checked={picked}
        aria-label={`Pick ${idea.title}`}
        disabled={!ready || (!picked && !canPick)}
        onClick={onToggle}
        className={cn(
          "mt-0.5 grid size-5 shrink-0 place-items-center rounded-md border transition",
          picked ? "border-neon-cyan bg-neon-cyan text-black" : "border-line-strong",
          "disabled:cursor-not-allowed disabled:opacity-30",
        )}
      >
        {picked && <Check className="size-3.5" />}
      </button>
      <div className="min-w-0 flex-1">
        <Link
          href={`/studio/ideas/${encodeURIComponent(idea.id)}`}
          className="block truncate text-sm font-medium hover:text-cyan"
          title="Open the video breakdown"
        >
          {idea.title}
        </Link>
        <div className="mt-0.5 flex flex-wrap items-center gap-x-2 text-xs text-dim">
          <span>{idea.url ? new URL(idea.url).hostname.replace(/^www\./, "") : "pasted notes"}</span>
          <span>·</span>
          <span>{timeAgo(idea.createdAt)}</span>
          {working && (
            <span className="inline-flex items-center gap-1 text-cyan">
              <Loader2 className="size-3 animate-spin" /> watching the video
            </span>
          )}
        </div>
        {idea.status === "failed" && (
          <p className="mt-1 flex items-start gap-1.5 text-xs text-rose-300">
            <AlertTriangle className="mt-0.5 size-3.5 shrink-0" />
            {idea.errorMessage || "Something went wrong"}
          </p>
        )}
      </div>
      {idea.status === "failed" && (
        <Button variant="ghost" size="icon" onClick={onRetry} aria-label="Try again">
          <RotateCw />
        </Button>
      )}
      <Button variant="ghost" size="icon" onClick={onDelete} aria-label={`Delete ${idea.title}`}>
        <Trash2 />
      </Button>
    </li>
  );
}

function MakeScript({
  picked,
  ideas,
  onCreated,
}: {
  picked: string[];
  ideas: NodeSummary[];
  onCreated: (id: string) => void;
}) {
  const [title, setTitle] = React.useState("");
  const [angle, setAngle] = React.useState("");
  const [busy, setBusy] = React.useState(false);
  const [error, setError] = React.useState<string | null>(null);
  const names = picked.map((id) => ideas.find((i) => i.id === id)?.title).filter(Boolean);

  const make = async () => {
    setBusy(true);
    setError(null);
    try {
      const script = await api.createScript(picked, title.trim(), angle.trim());
      onCreated(script.id);
    } catch (e) {
      setError(e instanceof ApiError ? e.message : "Couldn't write the script");
      setBusy(false);
    }
  };

  return (
    <div className="glass hairline-top rounded-2xl p-4 sm:p-5">
      <h2 className="flex items-center gap-2 text-lg font-semibold">
        <Clapperboard className="size-5 text-cyan" /> Make video script
      </h2>
      {picked.length === 0 ? (
        <p className="mt-2 text-sm text-muted">Tick 1 to {MAX_PICK} ideas on the left to start.</p>
      ) : (
        <ul className="mt-2 list-inside list-disc text-sm text-muted">
          {names.map((n) => (
            <li key={n} className="truncate">
              {n}
            </li>
          ))}
        </ul>
      )}
      <div className="mt-3 flex flex-col gap-2">
        <Input
          value={title}
          onChange={(e) => setTitle(e.target.value)}
          placeholder="Video title (optional)"
          aria-label="Video title"
          maxLength={120}
          className="font-sans"
        />
        <Input
          value={angle}
          onChange={(e) => setAngle(e.target.value)}
          placeholder="Who is it for? e.g. total beginners (optional)"
          aria-label="Angle or audience"
          maxLength={500}
          className="font-sans"
        />
        <Button variant="neon" disabled={picked.length === 0 || busy} onClick={() => void make()} className="h-10">
          {busy ? (
            <>
              <Loader2 className="animate-spin" /> Writing… this can take a minute or two
            </>
          ) : (
            <>Make video script</>
          )}
        </Button>
        {error && <Notice tone="bad">{error}</Notice>}
      </div>
    </div>
  );
}

function ScriptsList({ scripts }: { scripts: ScriptSummary[] | null }) {
  return (
    <div className="glass rounded-2xl p-4 sm:p-5">
      <h2 className="mb-3 text-lg font-semibold">My scripts</h2>
      {scripts === null ? (
        <Loading />
      ) : scripts.length === 0 ? (
        <p className="text-sm text-muted">Your scripts will show up here.</p>
      ) : (
        <ul className="flex flex-col gap-1">
          {scripts.map((s) => (
            <li key={s.id}>
              <Link
                href={`/studio/scripts/${encodeURIComponent(s.id)}`}
                className="flex items-center gap-2 rounded-lg px-2 py-2 text-sm transition hover:bg-white/5"
              >
                <FileText className="size-4 shrink-0 text-cyan" />
                <span className="truncate">{s.title}</span>
                <span className="ml-auto shrink-0 text-xs text-dim">{timeAgo(s.createdAt)}</span>
              </Link>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

function Loading() {
  return (
    <div className="flex justify-center py-6 text-muted">
      <Loader2 className="size-5 animate-spin" />
    </div>
  );
}

export function Notice({
  tone,
  children,
  className,
}: {
  tone: "good" | "bad" | "info";
  children: React.ReactNode;
  className?: string;
}) {
  return (
    <p
      className={cn(
        "rounded-lg border px-3 py-2 text-sm",
        tone === "good" && "border-neon-lime/30 bg-neon-lime/5 text-lime-200",
        tone === "bad" && "border-rose-400/30 bg-rose-500/5 text-rose-200",
        tone === "info" && "border-line bg-white/5 text-muted",
        className,
      )}
    >
      {children}
    </p>
  );
}
