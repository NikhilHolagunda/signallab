package dev.signallab.reel;

import java.util.List;

/**
 * What a video looks like and how it is made, so the user can make their own in the same style.
 *
 * @param format worked out from the picture size and length, e.g. "Vertical short, 45 s"
 * @param pace worked out from the scene changes per minute, e.g. "Fast (12 scene changes a minute)"
 * @param visualsChecked false when no vision model looked at the pictures (speech only)
 * @param writtenBy who wrote the overall description: an LLM provider, or "heuristic"
 */
public record VideoBreakdown(
        String videoType,
        String format,
        String animationStyle,
        String visualStyle,
        String pace,
        String hook,
        List<Scene> scenes,
        List<String> whyItWorks,
        List<String> makeYourOwn,
        boolean visualsChecked,
        String visionModel,
        String writtenBy) {

    /**
     * One picture from the video and what was said until the next one.
     *
     * @param thumb small base64 JPEG for the UI
     */
    public record Scene(double start, String thumb, String shows, String onScreenText, String said) {}
}
