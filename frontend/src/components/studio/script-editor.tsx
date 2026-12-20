"use client";

import * as React from "react";
import Link from "next/link";
import { useParams, useRouter } from "next/navigation";
import { ArrowLeft, Download, Loader2, Save, Trash2 } from "lucide-react";

import { Notice } from "@/components/studio/studio-home";
import { Button } from "@/components/ui/button";
import { Input, Textarea } from "@/components/ui/input";
import { api, ApiError } from "@/lib/api";
import type { ScriptDetail } from "@/lib/types";

/** Same rule as the backend's download name: a short, safe slug. */
export function scriptFileName(title: string): string {
  const slug = title
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, "-")
    .replace(/^-+|-+$/g, "")
    .slice(0, 50)
    .replace(/-+$/, "");
  return `${slug || "video-script"}.txt`;
}

export function ScriptEditor() {
  const { id } = useParams<{ id: string }>();
  const router = useRouter();
  const [script, setScript] = React.useState<ScriptDetail | null>(null);
  const [title, setTitle] = React.useState("");
  const [body, setBody] = React.useState("");
  const [saving, setSaving] = React.useState(false);
  const [message, setMessage] = React.useState<{ tone: "good" | "bad"; text: string } | null>(null);

  React.useEffect(() => {
    api.script(id).then(
      (s) => {
        setScript(s);
        setTitle(s.title);
        setBody(s.body);
      },
      (e) => setMessage({ tone: "bad", text: e instanceof ApiError ? e.message : "Couldn't load the script" }),
    );
  }, [id]);

  const changed = script !== null && (title !== script.title || body !== script.body);

  const save = async () => {
    setSaving(true);
    setMessage(null);
    try {
      const s = await api.updateScript(id, title.trim() || "Video script", body);
      setScript(s);
      setTitle(s.title);
      setMessage({ tone: "good", text: "Saved." });
    } catch (e) {
      setMessage({ tone: "bad", text: e instanceof ApiError ? e.message : "Couldn't save" });
    } finally {
      setSaving(false);
    }
  };

  // Downloads what is in the editor right now, saved or not.
  const download = () => {
    const url = URL.createObjectURL(new Blob([body], { type: "text/plain;charset=utf-8" }));
    const a = document.createElement("a");
    a.href = url;
    a.download = scriptFileName(title);
    a.click();
    URL.revokeObjectURL(url);
  };

  const remove = async () => {
    await api.deleteScript(id).catch(() => undefined);
    router.push("/studio");
  };

  if (!script) {
    return (
      <div className="flex flex-col gap-4">
        <BackLink />
        {message ? <Notice tone="bad">{message.text}</Notice> : <Loader2 className="size-5 animate-spin text-muted" />}
      </div>
    );
  }

  return (
    <div className="grid gap-6 lg:grid-cols-[1.6fr_1fr]">
      <section className="flex flex-col gap-3">
        <BackLink />
        <Input
          value={title}
          onChange={(e) => setTitle(e.target.value)}
          aria-label="Script title"
          maxLength={300}
          className="h-12 font-sans text-lg font-semibold"
        />
        {script.degraded && (
          <Notice tone="info">
            No AI was available, so this is a simple starter script built from your notes. Start Ollama (or add an API
            key) and make it again for a better one, or just edit it here.
          </Notice>
        )}
        <Textarea
          value={body}
          onChange={(e) => setBody(e.target.value)}
          aria-label="Script"
          spellCheck
          className="min-h-[60dvh] leading-relaxed"
        />
        <div className="flex flex-wrap gap-2">
          <Button variant="neon" onClick={() => void save()} disabled={!changed || saving}>
            {saving ? <Loader2 className="animate-spin" /> : <Save />} Save changes
          </Button>
          <Button variant="pink" onClick={download}>
            <Download /> Download .txt
          </Button>
          <Button variant="danger" onClick={() => void remove()} className="ml-auto">
            <Trash2 /> Delete
          </Button>
        </div>
        {message && <Notice tone={message.tone}>{message.text}</Notice>}
      </section>

      <aside className="flex flex-col gap-4 lg:pt-10">
        <div className="glass rounded-2xl p-4 sm:p-5">
          <h2 className="text-lg font-semibold">Turn it into a video</h2>
          <ol className="mt-3 flex list-decimal flex-col gap-2 pl-5 text-sm text-muted">
            <li>
              Press <span className="text-fg">Download .txt</span>.
            </li>
            <li>
              Move the file into your <code className="font-mono text-fg">youtube-pipeline\scripts</code> folder.
            </li>
            <li>
              In PowerShell, in the <code className="font-mono text-fg">youtube-pipeline</code> folder, run:
              <pre className="mt-1 overflow-x-auto rounded-lg bg-black/40 p-2 font-mono text-xs text-fg">
                .\make-video.ps1 scripts\{scriptFileName(title)}
              </pre>
            </li>
            <li>The MP4 appears in the output folder.</li>
          </ol>
        </div>
        <div className="glass rounded-2xl p-4 sm:p-5">
          <h2 className="text-lg font-semibold">How the script works</h2>
          <ul className="mt-3 flex flex-col gap-1.5 text-sm text-muted">
            <li>
              Each part starts with a <code className="font-mono text-fg">---</code> line.
            </li>
            <li>
              <code className="font-mono text-fg">say:</code> is what the voice reads.
            </li>
            <li>
              <code className="font-mono text-fg">scene:</code> is the slide: title, bullets, code, fix, chat or end.
            </li>
            <li>
              Lines starting with <code className="font-mono text-fg">- </code> are bullet points.
            </li>
            <li>
              Lines starting with <code className="font-mono text-fg">#</code> are notes for you (like{" "}
              <code className="font-mono text-fg"># show:</code>, what to put on screen). They are not read aloud.
            </li>
          </ul>
        </div>
        <div className="glass rounded-2xl p-4 sm:p-5">
          <h2 className="text-lg font-semibold">Made from</h2>
          <ul className="mt-2 flex flex-col gap-1 text-sm">
            {script.sources.map((s) => (
              <li key={s.id} className="truncate">
                <Link href={`/studio/ideas/${encodeURIComponent(s.id)}`} className="text-muted hover:text-cyan">
                  {s.title}
                </Link>
              </li>
            ))}
          </ul>
          <p className="mt-3 text-xs text-dim">
            Written by {script.provider === "template" ? "the starter template" : script.provider}
            {script.model ? ` (${script.model})` : ""}.
          </p>
        </div>
      </aside>
    </div>
  );
}

function BackLink() {
  return (
    <Link href="/studio" className="inline-flex items-center gap-2 text-sm text-muted hover:text-fg">
      <ArrowLeft className="size-4" /> Back to studio
    </Link>
  );
}
