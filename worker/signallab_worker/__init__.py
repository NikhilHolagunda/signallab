"""SignalLab media worker: yt-dlp download, Whisper transcription, sentence embeddings.

Called by the Spring backend over HTTP (see app.py) for transcripts and
embeddings. Also usable as a CLI (cli.py) for quick manual checks.
"""

__version__ = "0.2.0"
