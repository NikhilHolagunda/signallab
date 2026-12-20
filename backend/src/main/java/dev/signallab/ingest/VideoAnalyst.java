package dev.signallab.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.signallab.config.AppProperties;
import dev.signallab.ingest.LlmClient.LlmReply;
import dev.signallab.ingest.WorkerClient.Frame;
import dev.signallab.ingest.WorkerClient.Segment;
import dev.signallab.ingest.WorkerClient.Transcription;
import dev.signallab.reel.VideoBreakdown;
import dev.signallab.reel.VideoBreakdown.Scene;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Looks at a video's pictures (vision model) and speech, and describes how it is made: the kind of
 * video, its animation and visual style, its pace and a scene-by-scene list. Without a vision model
 * the breakdown is built from speech and the picture stats alone ({@code visualsChecked=false}).
 */
@Component
public class VideoAnalyst {

    private static final Logger log = LoggerFactory.getLogger(VideoAnalyst.class);
    private static final Pattern THINKING = Pattern.compile("(?s)<think>.*?</think>");

    static final String LOOK_SYSTEM = """
            You describe one still picture taken from a short social media or YouTube video.
            Return ONLY a JSON object:
            {
              "shows": "what is on screen, 1-2 sentences (people, objects, screen recording, diagram...)",
              "onScreenText": "any words written on screen, copied exactly, or empty",
              "style": "how it is made: live camera, screen recording, 2D motion graphics, 3D animation,
                        whiteboard, stock footage, slides, meme/edit... plus colours and text style"
            }
            Describe only what you can see. Never guess names or brands you cannot read.""";

    static final String SUMMARY_SYSTEM = """
            You study how a video was made so a creator can make their own video in the same style.
            You get the video's length and shape, how often the scene changes, and a scene-by-scene
            list of what is on screen and what is said. Return ONLY a JSON object:
            {
              "videoType": "e.g. talking-head tutorial, screen-recording walkthrough, animated explainer,
                            listicle with b-roll, podcast clip, meme edit",
              "animationStyle": "the animation and editing used: e.g. kinetic captions, zoom cuts,
                                 2D motion graphics, 3D renders, whiteboard, none (plain camera)",
              "visualStyle": "colours, fonts, captions, layout, b-roll",
              "hook": "how the first 3 seconds grab attention",
              "whyItWorks": ["2-4 short reasons this video works"],
              "makeYourOwn": ["3-6 concrete steps to make a video like this one"]
            }
            Base everything on the scene list. If the pictures were not checked, say what you can from
            the speech and say "not checked" for animationStyle and visualStyle.""";

    private final LlmClient llm;
    private final ObjectMapper mapper;
    private final Duration budget;

    public VideoAnalyst(LlmClient llm, ObjectMapper mapper, AppProperties props) {
        this.llm = llm;
        this.mapper = mapper;
        this.budget = props.llm() == null || props.llm().visionBudget() == null
                ? Duration.ofMinutes(8)
                : props.llm().visionBudget();
    }

    /** What the pictures show, per picture. Filled by {@link #look}. */
    record Look(double t, String thumb, String shows, String onScreenText, String style, String model) {}

    /** The vision model's notes on each picture, or empty notes when none is available. */
    List<Look> look(Transcription tr) {
        List<Frame> frames = tr.framesOrEmpty();
        List<Look> out = new ArrayList<>();
        boolean canLook = !frames.isEmpty() && llm.canLook();
        long deadline = System.nanoTime() + budget.toNanos();
        for (Frame f : frames) {
            Optional<LlmReply> reply = Optional.empty();
            if (canLook && System.nanoTime() < deadline) {
                reply = llm.look(LOOK_SYSTEM, "Picture at " + seconds(f.t()) + " of the video.", f.image());
            }
            out.add(reply.map(r -> parseLook(f, r)).orElse(new Look(f.t(), f.thumb(), "", "", "", null)));
        }
        return out;
    }

    private Look parseLook(Frame f, LlmReply reply) {
        String text = THINKING.matcher(reply.text()).replaceAll("").strip();
        String model = reply.model() == null ? reply.provider() : reply.model();
        JsonNode n = ExtractionParser.readObject(mapper, text);
        if (n == null) {
            return new Look(f.t(), f.thumb(), clip(text, 400), "", "", model);
        }
        return new Look(
                f.t(),
                f.thumb(),
                clip(n.path("shows").asText(""), 400),
                clip(n.path("onScreenText").asText(""), 300),
                clip(n.path("style").asText(""), 300),
                model);
    }

    /** Words written on screen, for the notes prompt. Empty when nothing was read. */
    static String screenText(List<Look> looks) {
        StringBuilder out = new StringBuilder();
        for (Look l : looks) {
            if (!l.shows().isBlank() || !l.onScreenText().isBlank()) {
                out.append(seconds(l.t())).append(": ").append(l.shows());
                if (!l.onScreenText().isBlank()) {
                    out.append(" Text on screen: \"").append(l.onScreenText()).append('"');
                }
                out.append('\n');
            }
        }
        return out.toString().strip();
    }

    /** The full breakdown. {@code looks} comes from {@link #look}. */
    VideoBreakdown describe(Transcription tr, List<Look> looks) {
        double duration = tr.duration() != null
                ? tr.duration()
                : tr.segmentsOrEmpty().isEmpty()
                        ? 0
                        : tr.segmentsOrEmpty().getLast().end();
        String shape = tr.video() == null || tr.video().shape() == null
                ? "unknown"
                : tr.video().shape();
        int cuts =
                tr.video() == null || tr.video().cuts() == null ? 0 : tr.video().cuts();
        List<Scene> scenes = scenes(looks, tr.segmentsOrEmpty());
        boolean visuals = looks.stream().anyMatch(l -> !l.shows().isBlank());
        String format = format(shape, duration);
        String pace = pace(cuts, duration);

        Optional<LlmReply> reply =
                llm.complete(SUMMARY_SYSTEM, summaryPrompt(tr, format, pace, scenes, visuals, looks), true, 0.3);
        JsonNode n = reply.map(r -> ExtractionParser.readObject(
                        mapper, THINKING.matcher(r.text()).replaceAll("")))
                .orElse(null);
        String visionModel = looks.stream()
                .map(Look::model)
                .filter(m -> m != null)
                .findFirst()
                .orElse(null);
        if (n == null) {
            return heuristic(tr, format, pace, scenes, visuals, visionModel);
        }
        return new VideoBreakdown(
                text(n, "videoType", guessType(shape, duration)),
                format,
                text(n, "animationStyle", visuals ? "" : "not checked"),
                text(n, "visualStyle", visuals ? "" : "not checked"),
                pace,
                text(n, "hook", firstSentence(tr.transcript())),
                scenes,
                strings(n.path("whyItWorks")),
                strings(n.path("makeYourOwn")),
                visuals,
                visionModel,
                reply.get().provider()
                        + (reply.get().model() == null ? "" : " (" + reply.get().model() + ")"));
    }

    static List<Scene> scenes(List<Look> looks, List<Segment> segments) {
        List<Scene> out = new ArrayList<>();
        for (int i = 0; i < looks.size(); i++) {
            Look l = looks.get(i);
            double from = i == 0 ? 0 : l.t();
            double to = i + 1 < looks.size() ? looks.get(i + 1).t() : Double.MAX_VALUE;
            StringBuilder said = new StringBuilder();
            for (Segment s : segments) {
                double mid = (s.start() + s.end()) / 2;
                if (mid >= from && mid < to && s.text() != null) {
                    said.append(s.text().strip()).append(' ');
                }
            }
            String shows = l.style().isBlank() ? l.shows() : (l.shows() + " Style: " + l.style()).strip();
            out.add(new Scene(
                    l.t(),
                    l.thumb(),
                    shows,
                    l.onScreenText(),
                    clip(said.toString().strip(), 600)));
        }
        return out;
    }

    private static String summaryPrompt(
            Transcription tr, String format, String pace, List<Scene> scenes, boolean visuals, List<Look> looks) {
        StringBuilder out = new StringBuilder();
        if (tr.title() != null && !tr.title().isBlank()) {
            out.append("TITLE: ").append(clip(tr.title(), 200)).append('\n');
        }
        if (tr.caption() != null && !tr.caption().isBlank()) {
            out.append("CAPTION: ").append(clip(tr.caption(), 800)).append('\n');
        }
        out.append("FORMAT: ").append(format).append('\n');
        out.append("PACE: ").append(pace).append('\n');
        out.append("PICTURES CHECKED: ").append(visuals ? "yes" : "no").append("\n\nSCENES:\n");
        if (scenes.isEmpty()) {
            out.append("(no pictures)\nSPEECH: ").append(clip(tr.transcript(), 4000));
        }
        for (Scene s : scenes) {
            out.append("- ").append(seconds(s.start())).append(": ");
            out.append(s.shows().isBlank() ? "(picture not described)" : s.shows());
            if (!s.onScreenText().isBlank()) {
                out.append(" | text on screen: \"").append(s.onScreenText()).append('"');
            }
            if (!s.said().isBlank()) {
                out.append(" | said: \"").append(clip(s.said(), 400)).append('"');
            }
            out.append('\n');
        }
        return out.toString();
    }

    private static VideoBreakdown heuristic(
            Transcription tr, String format, String pace, List<Scene> scenes, boolean visuals, String visionModel) {
        double duration = tr.duration() == null ? 0 : tr.duration();
        String shape = tr.video() == null || tr.video().shape() == null
                ? "unknown"
                : tr.video().shape();
        List<String> steps = new ArrayList<>();
        steps.add("Keep it about " + Math.max(15, Math.round(duration)) + " seconds, " + shape + ".");
        steps.add("Open with the hook in the first 3 seconds.");
        if (!scenes.isEmpty()) {
            steps.add("Change the picture about every " + Math.max(1, Math.round(duration / Math.max(1, scenes.size())))
                    + " seconds.");
        }
        steps.add("Put the key words on screen as captions.");
        return new VideoBreakdown(
                guessType(shape, duration),
                format,
                visuals ? "see the scenes below" : "not checked",
                visuals ? "see the scenes below" : "not checked",
                pace,
                firstSentence(tr.transcript()),
                scenes,
                List.of(),
                steps,
                visuals,
                visionModel,
                "heuristic");
    }

    static String format(String shape, double seconds) {
        String kind = switch (shape) {
            case "vertical" -> seconds <= 180 ? "Vertical short" : "Vertical video";
            case "horizontal" -> seconds <= 180 ? "Horizontal short" : "Horizontal video";
            case "square" -> "Square video";
            default -> "Video";
        };
        return seconds > 0 ? kind + ", " + duration(seconds) : kind;
    }

    static String pace(int cuts, double seconds) {
        if (seconds <= 0) {
            return "unknown";
        }
        double perMinute = cuts * 60.0 / seconds;
        String word = perMinute >= 20 ? "Very fast" : perMinute >= 8 ? "Fast" : perMinute >= 3 ? "Medium" : "Slow";
        return String.format(Locale.ROOT, "%s (about %.0f scene changes a minute)", word, perMinute);
    }

    private static String guessType(String shape, double seconds) {
        return shape.equals("vertical") && seconds <= 180 ? "Short-form vertical video" : "Video";
    }

    private static String duration(double seconds) {
        long s = Math.round(seconds);
        return s < 60 ? s + " s" : (s / 60) + " min " + (s % 60) + " s";
    }

    static String seconds(double t) {
        long s = Math.round(t);
        return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    private static String firstSentence(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        return clip(text.strip().split("(?<=[.!?])\\s+")[0], 200);
    }

    private static String text(JsonNode n, String field, String fallback) {
        String v = n.path(field).isTextual() ? n.path(field).asText().strip() : "";
        return v.isEmpty() ? fallback : clip(v, 500);
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(x -> {
            String v = x.isTextual() ? x.asText().strip() : "";
            if (!v.isEmpty() && out.size() < 8) {
                out.add(clip(v, 300));
            }
        });
        return out;
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
