package dev.signallab.reel;

import dev.signallab.common.ApiException;
import dev.signallab.common.Hashing;
import dev.signallab.config.AppProperties;
import dev.signallab.ingest.N8nClient;
import dev.signallab.node.Node;
import dev.signallab.node.NodeKind;
import dev.signallab.node.NodeRepository;
import dev.signallab.node.NodeService;
import dev.signallab.node.NodeStatus;
import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClientException;

/**
 * Reel lifecycle: QUEUED -> PROCESSING (n8n accepted) -> DONE | FAILED.
 *
 * <p>Deliberately not one big transaction: the node + its callback token must be committed
 * <em>before</em> n8n is called, because n8n may call back faster than we return.
 */
@Service
public class ReelService {

    private static final Logger log = LoggerFactory.getLogger(ReelService.class);
    static final String DEFAULT_ALLOWED = "^https?://("
            + "(www\\.|m\\.)?instagram\\.com/([\\w.]+/)?(reels?|p|tv)/[A-Za-z0-9_-]+"
            + "|(www\\.|m\\.)?youtube\\.com/(watch\\?(.*&)?v=|shorts/)[A-Za-z0-9_-]{11}"
            + "|youtu\\.be/[A-Za-z0-9_-]{11}"
            + "|(www\\.|m\\.)?tiktok\\.com/@[\\w.-]+/video/\\d+"
            + "|(vm|vt)\\.tiktok\\.com/[A-Za-z0-9]+"
            + ").*$";

    /** Known video sites: how to turn a URL into a stable de-dupe key, a canonical URL and a first title. */
    private record VideoSite(Pattern pattern, String keyPrefix, String canonicalFormat, String titlePrefix) {}

    private static final List<VideoSite> SITES = List.of(
            new VideoSite(
                    Pattern.compile(
                            "instagram\\.com/(?:[\\w.]+/)?(?:reels?|p|tv)/([A-Za-z0-9_-]+)", Pattern.CASE_INSENSITIVE),
                    "reel:",
                    "https://www.instagram.com/reel/%s/",
                    "Reel "),
            new VideoSite(
                    Pattern.compile(
                            "(?:youtube\\.com/(?:watch\\?(?:.*&)?v=|shorts/)|youtu\\.be/)([A-Za-z0-9_-]{11})",
                            Pattern.CASE_INSENSITIVE),
                    "youtube:",
                    "https://www.youtube.com/watch?v=%s",
                    "YouTube video "),
            new VideoSite(
                    Pattern.compile("tiktok\\.com/@[\\w.-]+/video/(\\d+)", Pattern.CASE_INSENSITIVE),
                    "tiktok:",
                    null,
                    "TikTok video "));

    private static final int MIN_TEXT_WORDS = 8;

    static final String PASTED_TEXT = "pastedText";

    private final NodeRepository nodes;
    private final NodeService nodeService;
    private final N8nClient n8n;
    private final Pattern allowed;

    public ReelService(NodeRepository nodes, NodeService nodeService, N8nClient n8n, AppProperties props) {
        this.nodes = nodes;
        this.nodeService = nodeService;
        this.n8n = n8n;
        String pattern = props.ingest().allowedUrlPattern();
        this.allowed = Pattern.compile(
                pattern == null || pattern.isBlank() ? DEFAULT_ALLOWED : pattern, Pattern.CASE_INSENSITIVE);
    }

    public record Accepted(UUID id, NodeStatus status, boolean duplicate) {}

    public Accepted submit(UUID userId, String rawUrl) {
        String url = rawUrl.trim();
        if (!allowed.matcher(url).matches() || !isHttp(url)) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "invalid_url",
                    "That doesn't look like a video link. Paste an Instagram, YouTube or TikTok link.");
        }

        String sourceKey = "url:" + Hashing.sha256Hex(url).substring(0, 32);
        String canonical = url;
        String title = URI.create(url).getHost();
        for (VideoSite site : SITES) {
            Matcher m = site.pattern().matcher(url);
            if (m.find()) {
                String code = m.group(1);
                sourceKey = site.keyPrefix() + code;
                canonical = site.canonicalFormat() == null
                        ? url
                        : site.canonicalFormat().formatted(code);
                title = site.titlePrefix() + code;
                break;
            }
        }
        return submitNode(userId, sourceKey, canonical, title, Map.of());
    }

    /** Pasted notes or a transcript: same pipeline, minus the download and Whisper. */
    public Accepted submitText(UUID userId, String rawTitle, String rawText) {
        String text = rawText.strip();
        if (text.split("\\s+").length < MIN_TEXT_WORDS) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "text_too_short",
                    "Paste at least " + MIN_TEXT_WORDS + " words so there is something to make notes from.");
        }
        String title = rawTitle == null || rawTitle.isBlank() ? firstWords(text, 60) : rawTitle.strip();
        String sourceKey = "text:" + Hashing.sha256Hex(text).substring(0, 32);
        return submitNode(userId, sourceKey, null, title, Map.of(PASTED_TEXT, text));
    }

    private Accepted submitNode(
            UUID userId, String sourceKey, String url, String title, Map<String, Object> initialData) {
        Optional<Node> existing = nodes.findByUserIdAndSourceKey(userId, sourceKey);
        if (existing.isPresent()) {
            Node n = existing.get();
            if (n.getStatus() == NodeStatus.FAILED) {
                n = dispatch(n);
            }
            return new Accepted(n.getId(), n.getStatus(), true);
        }

        Node fresh = new Node(userId, NodeKind.REEL, sourceKey, title, url, NodeStatus.QUEUED);
        fresh.setData(new HashMap<>(initialData));
        Node n = dispatch(nodes.save(fresh));
        return new Accepted(n.getId(), n.getStatus(), false);
    }

    public Accepted retry(UUID userId, UUID reelId) {
        Node n = requireReel(userId, reelId);
        if (n.getStatus() == NodeStatus.PROCESSING) {
            throw ApiException.conflict("already_processing", "This reel is already being processed");
        }
        n = dispatch(n);
        return new Accepted(n.getId(), n.getStatus(), false);
    }

    /** Mint a one-time callback token, persist it, then hand the job to n8n. */
    private Node dispatch(Node n) {
        String token = Hashing.randomToken();
        n.markProcessing(Hashing.sha256Hex(token));
        n = nodes.save(n);
        try {
            if (n.getData().get(PASTED_TEXT) instanceof String text) {
                n8n.startTextIngest(n.getId(), text, n.getTitle(), token);
            } else {
                n8n.startIngest(n.getId(), n.getUrl(), token);
            }
            log.info("Reel {} handed to n8n", n.getId());
        } catch (RestClientException e) {
            log.warn("n8n rejected/unreachable for reel {}: {}", n.getId(), e.getMessage());
            n.fail(
                    "orchestrator_unavailable",
                    "n8n didn't accept the job. Is n8n running and the 'SignalLab · Ingest reel' workflow active?");
            n = nodes.save(n);
        }
        return n;
    }

    @Transactional(readOnly = true)
    public List<Node> list(UUID userId) {
        return nodes.findByUserIdAndKindOrderByCreatedAtDesc(userId, NodeKind.REEL);
    }

    /** In-flight reels plus the 10 most recent failures. */
    @Transactional(readOnly = true)
    public List<Node> jobs(UUID userId) {
        List<Node> active = nodes.findByUserIdAndKindAndStatusInOrderByCreatedAtDesc(
                userId, NodeKind.REEL, List.of(NodeStatus.QUEUED, NodeStatus.PROCESSING));
        List<Node> failed =
                nodes.findTop10ByUserIdAndKindAndStatusOrderByUpdatedAtDesc(userId, NodeKind.REEL, NodeStatus.FAILED);
        return java.util.stream.Stream.concat(active.stream(), failed.stream()).toList();
    }

    @Transactional
    public Node rename(UUID userId, UUID reelId, String title) {
        Node n = requireReel(userId, reelId);
        n.setTitle(title.trim());
        return n;
    }

    @Transactional(readOnly = true)
    public Node requireReel(UUID userId, UUID reelId) {
        Node n = nodeService.require(userId, reelId);
        if (n.getKind() != NodeKind.REEL) {
            throw ApiException.notFound("Reel");
        }
        return n;
    }

    private static String firstWords(String text, int maxChars) {
        String oneLine = text.replaceAll("\\s+", " ");
        if (oneLine.length() <= maxChars) {
            return oneLine;
        }
        int cut = oneLine.lastIndexOf(' ', maxChars);
        return oneLine.substring(0, cut > 20 ? cut : maxChars) + "…";
    }

    private static boolean isHttp(String url) {
        try {
            String scheme = URI.create(url).getScheme();
            return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
