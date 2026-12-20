"""Pictures from a downloaded video, so the backend's vision model can see what is on screen.

Only keyframes are decoded (fast, and encoders put one at most scene cuts). We keep the first
picture and one per scene change, then fill gaps in long scenes, so each picture shows something new.
"""

from __future__ import annotations

import base64
import io
import logging
from dataclasses import dataclass, field
from pathlib import Path

import numpy as np

log = logging.getLogger(__name__)

# Mean pixel change (0-255, on a 32x32 grey thumbnail) that counts as a new scene.
CUT_THRESHOLD = 28.0


@dataclass
class Frame:
    t: float
    image: str  # JPEG, base64, ~512 px wide: what the vision model sees
    thumb: str  # JPEG, base64, ~240 px wide: what the UI shows


@dataclass
class FrameSample:
    frames: list[Frame] = field(default_factory=list)
    width: int = 0
    height: int = 0
    duration: float | None = None
    cuts: int = 0

    @property
    def shape(self) -> str:
        if not self.width or not self.height:
            return "unknown"
        ratio = self.width / self.height
        return "vertical" if ratio < 0.8 else "horizontal" if ratio > 1.25 else "square"


@dataclass
class _Key:
    t: float
    change: float
    image: object  # PIL.Image


def _jpeg(img, width: int, quality: int) -> str:
    w, h = img.size
    if w > width:
        img = img.resize((width, max(1, round(h * width / w))))
    buf = io.BytesIO()
    img.convert("RGB").save(buf, format="JPEG", quality=quality)
    return base64.b64encode(buf.getvalue()).decode("ascii")


def pick(keys: list[_Key], duration: float, count: int) -> list[_Key]:
    """The first picture, then every scene change (biggest first), then evenly spaced fillers.

    Fillers keep a wide gap from pictures already chosen, so a video with a few long scenes gets
    a few pictures (not the same scene twice) and a single-shot video still gets some spread."""
    if not keys or count <= 0:
        return []
    span = max(duration, keys[-1].t + 0.001)
    cuts = sorted((k for k in keys[1:] if k.change >= CUT_THRESHOLD), key=lambda k: -k.change)
    chosen = [keys[0], *cuts[: count - 1]]
    gap = span * 2 / count
    for i in range(count):
        if len(chosen) >= count:
            break
        middle = span * (i + 0.5) / count
        nearest = min(keys, key=lambda k: abs(k.t - middle))
        if all(abs(nearest.t - c.t) >= gap for c in chosen):
            chosen.append(nearest)
    return sorted(chosen, key=lambda k: k.t)


def sample_frames(path: Path, max_frames: int = 8) -> FrameSample:
    """Never raises: a file without a picture (audio only) gives an empty sample."""
    try:
        import av
    except ImportError:  # pragma: no cover
        return FrameSample()
    try:
        with av.open(str(path)) as container:
            if not container.streams.video:
                return FrameSample()
            stream = container.streams.video[0]
            stream.codec_context.skip_frame = "NONKEY"
            sample = FrameSample(width=stream.codec_context.width, height=stream.codec_context.height)
            if container.duration:
                sample.duration = container.duration / 1_000_000
            keys: list[_Key] = []
            previous = None
            for frame in container.decode(stream):
                if frame.time is None:
                    continue
                grey = frame.to_ndarray(format="gray", width=32, height=32).astype(np.float32)
                change = 255.0 if previous is None else float(np.abs(grey - previous).mean())
                if previous is not None and change >= CUT_THRESHOLD:
                    sample.cuts += 1
                previous = grey
                keys.append(_Key(float(frame.time), change, _small(frame)))
    except Exception as exc:  # noqa: BLE001 - a broken picture stream must not fail the transcript
        log.warning("Couldn't read pictures from %s: %s", path.name, exc)
        return FrameSample()

    if sample.duration is None and keys:
        sample.duration = keys[-1].t
    for k in pick(keys, sample.duration or 0.0, max_frames):
        sample.frames.append(Frame(round(k.t, 1), _jpeg(k.image, 512, 80), _jpeg(k.image, 240, 70)))
    return sample


def _small(frame):
    """The frame as a PIL image no wider than 512 px (keeps memory low on long videos)."""
    img = frame.to_image()
    w, h = img.size
    return img if w <= 512 else img.resize((512, max(1, round(h * 512 / w))))
