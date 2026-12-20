package dev.signallab.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.signallab.reel.IngestResult.CodeSnippet;
import dev.signallab.reel.IngestResult.Concept;
import dev.signallab.reel.IngestResult.Extraction;
import dev.signallab.reel.IngestResult.LinkRef;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Turns a model's (often messy) JSON answer into study notes, or makes plain notes without a model. */
final class ExtractionParser {

    static final String SYSTEM = """
            You turn transcripts of tech videos (reels, shorts, YouTube) or pasted notes into study notes.
            Return ONLY a JSON object, no prose, matching exactly this shape:
            {
              "title": "short descriptive title, max 80 chars",
              "summary": "3-5 sentence recap of what the video teaches",
              "concepts": [{"name": "concept", "explanation": "one sentence"}],
              "codeSnippets": [{"language": "python", "code": "...", "description": "what it does"}],
              "steps": ["ordered step the viewer should follow"],
              "links": [{"url": "https://...", "label": "what it is"}],
              "topics": ["2-6 broad lowercase topics, e.g. 'react', 'system design', 'llms'"]
            }
            Rules:
            - Only include code that is actually shown or dictated; make it runnable when the intent is clear.
            - Only include links that are explicitly mentioned. Never invent URLs.
            - Use empty arrays when something is absent.
            - If the transcript is thin, lean on the caption and on what is shown on screen.""";

    private static final Set<String> STOP = Set.of(("the a an and or but if then so to of in on for with is are"
                    + " was were be been this that it its you your we our i my me they them at by from as not no do"
                    + " does did can will just like get got use using how what why when here there about into out up"
                    + " down one two all any some more most very really also only than too")
            .split(" "));
    private static final Pattern WORD = Pattern.compile("[a-z][a-z0-9+#.-]{2,}");
    private static final Pattern HASHTAG = Pattern.compile("#(\\w{2,30})");
    private static final Pattern URL = Pattern.compile("https?://[^\\s)\"'>]+");
    private static final Pattern FENCE = Pattern.compile("^```(?:json)?\\s*|\\s*```$", Pattern.MULTILINE);
    private static final Pattern TRAILING_COMMA = Pattern.compile(",\\s*([}\\]])");

    private ExtractionParser() {}

    /** The user message for {@link #SYSTEM}. */
    static String prompt(String title, String caption, String transcript) {
        return prompt(title, caption, transcript, "");
    }

    /** As above, plus what a vision model saw on screen (shown code, captions, slides). */
    static String prompt(String title, String caption, String transcript, String onScreen) {
        List<String> parts = new ArrayList<>();
        if (title != null && !title.isBlank()) {
            parts.add("VIDEO TITLE: " + clip(title, 200));
        }
        if (caption != null && !caption.isBlank()) {
            parts.add("CAPTION:\n" + clip(caption, 2000));
        }
        String t = transcript == null || transcript.isBlank() ? "(no speech detected)" : clip(transcript, 12000);
        parts.add("TRANSCRIPT:\n" + t);
        if (onScreen != null && !onScreen.isBlank()) {
            parts.add("ON SCREEN (what the pictures show, by time):\n" + clip(onScreen, 4000));
        }
        return String.join("\n\n", parts);
    }

    /** Parses the first JSON object in the answer. Throws {@link IllegalArgumentException} if there is none. */
    static Extraction parse(ObjectMapper mapper, String raw) {
        JsonNode node = readObject(mapper, raw);
        if (node == null) {
            throw new IllegalArgumentException("no valid JSON object in model output");
        }
        return fromJson(node);
    }

    /** The first JSON object in a model's answer (fences and trailing commas forgiven), or null. */
    static JsonNode readObject(ObjectMapper mapper, String raw) {
        String text =
                FENCE.matcher(raw == null ? "" : raw.strip()).replaceAll("").strip();
        String candidate = text.startsWith("{") ? text : firstObject(text);
        if (candidate == null) {
            return null;
        }
        try {
            return mapper.readTree(candidate);
        } catch (Exception e) {
            try {
                return mapper.readTree(TRAILING_COMMA.matcher(candidate).replaceAll("$1"));
            } catch (Exception again) {
                return null;
            }
        }
    }

    /** Keyword notes when no model is available (flagged "degraded" in the UI). */
    static Extraction heuristic(String title, String caption, String transcript) {
        String cap = caption == null ? "" : caption;
        String text = (cap + " " + (transcript == null ? "" : transcript)).strip();
        String[] sentences = text.split("(?<=[.!?])\\s+");
        Map<String, Integer> freq = new HashMap<>();
        Matcher w = WORD.matcher(text.toLowerCase(Locale.ROOT));
        while (w.find()) {
            if (!STOP.contains(w.group())) {
                freq.merge(w.group(), 1, Integer::sum);
            }
        }
        List<String> keywords = freq.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(6)
                .map(Map.Entry::getKey)
                .toList();
        List<String> hashtags = new ArrayList<>();
        Matcher h = HASHTAG.matcher(cap);
        while (h.find()) {
            hashtags.add(h.group(1).toLowerCase(Locale.ROOT));
        }
        List<LinkRef> links = new ArrayList<>();
        Matcher u = URL.matcher(text);
        while (u.find()) {
            links.add(new LinkRef(u.group(), ""));
        }
        String fallbackTitle = title != null && !title.isBlank()
                ? title
                : clip(sentences.length > 0 && !sentences[0].isBlank() ? sentences[0] : "Untitled idea", 80);
        return new Extraction(
                        fallbackTitle,
                        clip(String.join(" ", Arrays.asList(sentences).subList(0, Math.min(3, sentences.length))), 600),
                        keywords.stream().limit(5).map(k -> new Concept(k, "")).toList(),
                        List.of(),
                        List.of(),
                        links,
                        (hashtags.isEmpty() ? keywords : hashtags)
                                .stream().limit(5).toList())
                .normalised();
    }

    /** Text that represents the notes for the embedding (search + "similar" links). */
    static String embedText(Extraction e) {
        String concepts = String.join(
                "; ",
                e.concepts().stream()
                        .map(c -> c.explanation().isBlank() ? c.name() : c.name() + ": " + c.explanation())
                        .toList());
        return String.join(
                ". ",
                List.of(e.title(), e.summary(), concepts, String.join(", ", e.topics())).stream()
                        .filter(s -> !s.isBlank())
                        .toList());
    }

    private static Extraction fromJson(JsonNode n) {
        List<Concept> concepts = new ArrayList<>();
        for (JsonNode c : n.path("concepts")) {
            concepts.add(
                    c.isTextual()
                            ? new Concept(c.asText(), "")
                            : new Concept(
                                    c.path("name").asText(null),
                                    c.path("explanation").asText("")));
        }
        List<CodeSnippet> code = new ArrayList<>();
        JsonNode snippets = n.has("codeSnippets") ? n.path("codeSnippets") : n.path("code_snippets");
        for (JsonNode s : snippets) {
            code.add(
                    s.isTextual()
                            ? new CodeSnippet("text", s.asText(), "")
                            : new CodeSnippet(
                                    s.path("language").asText("text"),
                                    s.path("code").asText(null),
                                    s.path("description").asText("")));
        }
        List<String> steps = new ArrayList<>();
        n.path("steps").forEach(s -> steps.add(s.asText()));
        List<LinkRef> links = new ArrayList<>();
        for (JsonNode l : n.path("links")) {
            links.add(
                    l.isTextual()
                            ? new LinkRef(l.asText(), "")
                            : new LinkRef(
                                    l.path("url").asText(null), l.path("label").asText("")));
        }
        Set<String> topics = new LinkedHashSet<>();
        JsonNode t = n.path("topics");
        List<String> rawTopics = new ArrayList<>();
        if (t.isTextual()) {
            rawTopics.addAll(Arrays.asList(t.asText().split(",")));
        } else {
            t.forEach(x -> rawTopics.add(x.asText()));
        }
        for (String topic : rawTopics) {
            String clean = topic.strip().replaceFirst("^#", "").toLowerCase(Locale.ROOT);
            if (!clean.isEmpty() && clean.length() <= 40) {
                topics.add(clean);
            }
        }
        return new Extraction(
                        clip(n.path("title").asText(""), 200),
                        n.path("summary").asText(""),
                        concepts,
                        code,
                        steps,
                        links,
                        topics.stream().limit(8).toList())
                .normalised();
    }

    private static String firstObject(String text) {
        int start = text.indexOf('{');
        while (start != -1) {
            int depth = 0;
            boolean inString = false;
            boolean escaped = false;
            for (int i = start; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (inString) {
                    if (escaped) {
                        escaped = false;
                    } else if (ch == '\\') {
                        escaped = true;
                    } else if (ch == '"') {
                        inString = false;
                    }
                } else if (ch == '"') {
                    inString = true;
                } else if (ch == '{') {
                    depth++;
                } else if (ch == '}' && --depth == 0) {
                    return text.substring(start, i + 1);
                }
            }
            start = text.indexOf('{', start + 1);
        }
        return null;
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
