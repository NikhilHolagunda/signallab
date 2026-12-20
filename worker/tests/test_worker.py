"""Smoke tests for the worker's pure logic (no network, no models)."""

from __future__ import annotations

import numpy as np
import pytest

from signallab_worker.downloader import classify_ytdlp_error
from signallab_worker.embedder import HashingEmbedder
from signallab_worker.errors import ErrorCode


@pytest.mark.parametrize(
    "msg, code",
    [
        ("Requested content is not available, rate-limit reached or login required",
         ErrorCode.PRIVATE_OR_LOGIN_REQUIRED),
        ("HTTP Error 429: Too Many Requests", ErrorCode.RATE_LIMITED),
        ("HTTP Error 404: Not Found", ErrorCode.NOT_FOUND),
        ("Unable to extract shared data", ErrorCode.DOWNLOAD_FAILED),
    ],
)
def test_classify_ytdlp_error(msg, code):
    assert classify_ytdlp_error(msg) == code


async def test_hashing_embedder_is_normalised_and_deterministic():
    e = HashingEmbedder()
    a, b = await e.embed(["vector databases", "vector databases"])
    assert a.shape == (384,)
    assert np.isclose(np.linalg.norm(a), 1.0)
    assert np.allclose(a, b)


def test_pasted_text_is_shaped_like_a_transcript():
    from signallab_worker.app import pasted_text_result

    text = "  Docker volumes keep your Postgres data safe when containers restart.  "
    out = pasted_text_result(text, "Volumes")
    assert out["ok"] is True
    assert out["title"] == "Volumes"
    assert out["transcript"].startswith("Docker volumes")
    assert out["noSpeech"] is False


def test_pasted_text_too_short_fails_cleanly():
    from signallab_worker.app import pasted_text_result

    out = pasted_text_result("too short", None)
    assert out["ok"] is False
    assert out["error"]["code"] == "no_speech"


def _write_video(path, colours, seconds_each=2, fps=10):
    """A tiny mp4: one solid colour per scene, a keyframe every second."""
    import av

    with av.open(str(path), "w") as out:
        stream = out.add_stream("libx264", rate=fps)
        stream.codec_context.width, stream.codec_context.height = 180, 320
        stream.codec_context.pix_fmt = "yuv420p"
        stream.codec_context.gop_size = fps
        for colour in colours:
            img = np.zeros((320, 180, 3), dtype=np.uint8)
            img[:] = colour
            for _ in range(seconds_each * fps):
                for packet in stream.encode(av.VideoFrame.from_ndarray(img, format="rgb24")):
                    out.mux(packet)
        for packet in stream.encode():
            out.mux(packet)


def test_frames_cover_the_video_and_count_scene_changes(tmp_path):
    from signallab_worker.frames import sample_frames

    video = tmp_path / "clip.mp4"
    _write_video(video, [(255, 0, 0), (0, 0, 255), (0, 255, 0)])

    sample = sample_frames(video, max_frames=3)

    assert sample.shape == "vertical"
    assert sample.cuts == 2
    assert [round(f.t) for f in sample.frames] == [0, 2, 4]
    assert all(f.image and f.thumb for f in sample.frames)


def test_a_file_without_pictures_gives_no_frames(tmp_path):
    from signallab_worker.frames import sample_frames

    broken = tmp_path / "audio.m4a"
    broken.write_bytes(b"not really audio")

    assert sample_frames(broken).frames == []


def test_a_single_long_shot_still_gets_spread_out_pictures(tmp_path):
    from signallab_worker.frames import sample_frames

    video = tmp_path / "one-shot.mp4"
    _write_video(video, [(40, 40, 40)], seconds_each=16)

    sample = sample_frames(video, max_frames=8)

    assert sample.cuts == 0
    assert [round(f.t) for f in sample.frames] == [0, 5, 9, 13]
