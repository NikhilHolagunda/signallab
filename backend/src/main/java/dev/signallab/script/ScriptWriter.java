package dev.signallab.script;

import dev.signallab.ingest.LlmClient;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Asks the LLM for a video script in the free video maker's format. */
@Component
public class ScriptWriter {

    /**
     * One saved idea, as the script writer sees it.
     *
     * @param style how the original video is made (type, animation, pace, scenes), or empty
     */
    public record ScriptSource(
            String title,
            String summary,
            List<String> concepts,
            List<String> steps,
            String code,
            String transcript,
            String style) {

        public ScriptSource(
                String title,
                String summary,
                List<String> concepts,
                List<String> steps,
                String code,
                String transcript) {
            this(title, summary, concepts, steps, code, transcript, "");
        }
    }

    public record ScriptRequest(String title, String angle, List<ScriptSource> sources) {}

    /** The model's draft. {@link #write} returns null when no LLM is available. */
    public record ScriptDraft(String script, String provider, String model) {}

    static final String SYSTEM = """
            You write short, friendly YouTube scripts (about 60-90 seconds) for a tech creator.
            The script is read aloud by an AI voice over simple animated slides.
            Return ONLY the script text in this exact format, nothing before or after it:

            voice: bm_george
            speed: 1.0

            ---
            scene: title
            heading: <video title, max 50 chars>
            sub: <one line on what the viewer gets>
            say: <hook, 1-2 sentences>

            ---
            scene: bullets
            heading: <short heading>
            - <point, max 8 words>
            - <point>
            - <point>
            say: <what the voice says, 1-3 sentences>

            ---
            scene: code
            heading: <short heading>
            code: <first line of code>
              <further code lines, each indented by two spaces>
            say: <1-2 sentences>

            ---
            scene: fix
            heading: <short heading>
            before: <the problem, one line>
            after: <the fix, one line>
            say: <1-2 sentences>

            ---
            scene: end
            heading: <closing line>
            - <one thing to remember>
            say: <closing, 1-2 sentences, end with "Thanks for watching.">

            Rules:
            - Use 4 to 7 beats. Start with "title" and finish with "end". Pick the other scenes that fit.
            - Every beat must have scene: and say:. Only use the scenes title, bullets, code, fix, end.
            - Use only code that appears in the notes. Skip the code scene if there is none.
            - Never invent facts, numbers or links that are not in the notes.
            - Plain spoken English, short sentences, no emojis, no markdown.
            - If an idea comes with "STYLE OF THE ORIGINAL VIDEO", copy that video's format: the same
              kind of hook, pace and order of scenes. Right under each "scene:" line add a note line
              "# show: <what to put on screen and which animation or edit to use, in that style>".
              Lines starting with # are notes for the creator and are not read aloud.""";

    private static final Pattern THINKING = Pattern.compile("(?s)<think>.*?</think>");
    private static final Pattern SCRIPT_START = Pattern.compile("(?m)^(voice:|---)");

    private final LlmClient llm;

    public ScriptWriter(LlmClient llm) {
        this.llm = llm;
    }

    /** Blocks until the model answers (a minute or two with a local model). Null when no LLM is available. */
    public ScriptDraft write(ScriptRequest request) {
        return llm.complete(SYSTEM, prompt(request), false, 0.5)
                .map(r -> new ScriptDraft(stripThinking(r.text()), r.provider(), r.model()))
                .orElse(null);
    }

    static String prompt(ScriptRequest req) {
        StringBuilder out = new StringBuilder("VIDEO TITLE: ").append(clip(req.title(), 120));
        if (req.angle() != null && !req.angle().isBlank()) {
            out.append("\nANGLE OR AUDIENCE: ").append(clip(req.angle(), 500));
        }
        int i = 1;
        for (ScriptSource s : req.sources()) {
            out.append("\n\nIDEA ").append(i++).append(": ").append(s.title());
            if (!s.summary().isBlank()) {
                out.append("\nSummary: ").append(s.summary());
            }
            if (!s.concepts().isEmpty()) {
                out.append("\nKey ideas: ").append(String.join("; ", s.concepts()));
            }
            if (!s.steps().isEmpty()) {
                out.append("\nSteps: ").append(String.join(" | ", s.steps()));
            }
            if (s.code() != null && !s.code().isBlank()) {
                out.append("\nCode:\n").append(clip(s.code(), 800));
            }
            if (s.transcript() != null && !s.transcript().isBlank()) {
                out.append("\nTranscript excerpt: ").append(clip(s.transcript(), 1500));
            }
            if (s.style() != null && !s.style().isBlank()) {
                out.append("\nSTYLE OF THE ORIGINAL VIDEO:\n").append(clip(s.style(), 2500));
            }
        }
        return out.toString();
    }

    /** Small local models sometimes "think" out loud first; keep only the script. */
    static String stripThinking(String text) {
        String t = THINKING.matcher(text).replaceAll("").strip();
        Matcher m = SCRIPT_START.matcher(t);
        return m.find() && m.start() > 0 ? t.substring(m.start()) : t;
    }

    private static String clip(String s, int max) {
        return s == null ? "" : s.length() <= max ? s : s.substring(0, max);
    }
}
