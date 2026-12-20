package dev.signallab.script;

import dev.signallab.script.ScriptWriter.ScriptSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The free video maker's script format (youtube-pipeline/make_video.py): settings on top, then one
 * beat per {@code ---} block with {@code scene:} and {@code say:} lines. This class checks AI drafts
 * against that format and builds a plain draft when no AI is available.
 */
final class ScriptFormat {

    static final Set<String> SCENES = Set.of("title", "chat", "bullets", "code", "fix", "end");
    static final String HEADER = "voice: bm_george\nspeed: 1.0\n";

    private static final Pattern FENCE = Pattern.compile("^```[a-zA-Z]*\\s*$", Pattern.MULTILINE);
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?])\\s+");
    private static final int MIN_BEATS = 2;
    private static final int MAX_CODE_LINES = 8;

    private ScriptFormat() {}

    /**
     * Tidies an AI draft and checks every beat has a known scene and something to say.
     *
     * @return the script ready to save, or {@code null} if it doesn't follow the format
     */
    static String clean(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = FENCE.matcher(raw.replace("\r\n", "\n")).replaceAll("").strip();
        String[] blocks = ("\n" + text).split("\n---[ \t]*(?=\n|$)");
        int beats = 0;
        for (int i = 1; i < blocks.length; i++) {
            String block = blocks[i];
            if (block.isBlank()) {
                continue;
            }
            String scene = field(block, "scene");
            String say = field(block, "say");
            if (say == null || say.isBlank()) {
                return null;
            }
            if (scene != null && !SCENES.contains(scene.toLowerCase(Locale.ROOT))) {
                return null;
            }
            beats++;
        }
        if (beats < MIN_BEATS) {
            return null;
        }
        String head = blocks[0].strip();
        boolean hasSettings = field(head, "voice") != null;
        return (hasSettings ? "" : HEADER) + text + "\n";
    }

    /** A plain, always-valid script built straight from the saved notes. */
    static String fallback(String title, List<ScriptSource> sources) {
        StringBuilder out = new StringBuilder();
        out.append("# Made by SignalLab from your saved ideas. Edit anything you like,\n");
        out.append("# then run: .\\make-video.ps1 scripts\\<this file>.txt\n");
        for (ScriptSource s : sources) {
            if (s.style() != null && !s.style().isBlank()) {
                out.append("#\n# Style of \"")
                        .append(oneLine(clip(s.title(), 60)))
                        .append("\":\n");
                s.style()
                        .lines()
                        .limit(6)
                        .forEach(l -> out.append("#   ").append(l.strip()).append('\n'));
            }
        }
        out.append('\n');
        out.append(HEADER);

        String hook = sources.size() == 1
                ? firstSentences(sources.getFirst().summary(), 1)
                : "Here are " + sources.size() + " things I learned recently, in under two minutes.";
        beat(out, "title");
        line(out, "heading", title);
        line(out, "sub", sources.size() == 1 ? "A quick tech tip" : sources.size() + " ideas in one short video");
        line(out, "say", hook.isBlank() ? title + "." : hook);

        for (ScriptSource s : sources) {
            beat(out, "bullets");
            line(out, "heading", clip(s.title(), 60));
            List<String> points = !s.concepts().isEmpty() ? s.concepts() : s.steps();
            for (String p : points.stream().limit(3).toList()) {
                out.append("- ").append(oneLine(clip(p, 70))).append('\n');
            }
            String say = firstSentences(s.summary(), 2);
            line(out, "say", say.isBlank() ? "Next up: " + s.title() + "." : say);

            if (s.code() != null && !s.code().isBlank()) {
                List<String> codeLines = s.code().strip().lines().toList();
                if (codeLines.size() <= MAX_CODE_LINES) {
                    beat(out, "code");
                    line(out, "heading", "The code");
                    out.append("code: ")
                            .append(codeLines.getFirst().stripTrailing())
                            .append('\n');
                    for (String c : codeLines.subList(1, codeLines.size())) {
                        out.append("  ").append(c.stripTrailing()).append('\n');
                    }
                    line(out, "say", "Here is the code, so you can try it yourself.");
                }
            }
        }

        beat(out, "end");
        line(out, "heading", "Thanks for watching");
        for (ScriptSource s : sources.stream().limit(3).toList()) {
            out.append("- ").append(oneLine(clip(s.title(), 60))).append('\n');
        }
        line(out, "say", "That's it for today. Which one will you try first? Thanks for watching.");
        return out.toString();
    }

    /** First value of {@code key:} in a block, or null. */
    private static String field(String block, String key) {
        for (String line : block.split("\n")) {
            if (line.startsWith(" ") || line.startsWith("\t")) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).strip().equalsIgnoreCase(key)) {
                return line.substring(colon + 1).strip();
            }
        }
        return null;
    }

    private static void beat(StringBuilder out, String scene) {
        out.append("\n---\nscene: ").append(scene).append('\n');
    }

    private static void line(StringBuilder out, String key, String value) {
        out.append(key).append(": ").append(oneLine(value)).append('\n');
    }

    private static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").strip();
    }

    private static String firstSentences(String text, int count) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String[] parts = SENTENCE_END.split(oneLine(text));
        return String.join(" ", List.of(parts).subList(0, Math.min(count, parts.length)));
    }

    private static String clip(String s, int max) {
        String one = oneLine(s);
        return one.length() <= max ? one : one.substring(0, max - 1).stripTrailing() + "…";
    }

    /** Copies of the inputs with nulls replaced, so the builders never see null lists. */
    static ScriptSource safe(ScriptSource s) {
        return new ScriptSource(
                s.title() == null ? "" : s.title(),
                s.summary() == null ? "" : s.summary(),
                s.concepts() == null ? List.of() : new ArrayList<>(s.concepts()),
                s.steps() == null ? List.of() : new ArrayList<>(s.steps()),
                s.code(),
                s.transcript(),
                s.style() == null ? "" : s.style());
    }
}
