#!/bin/sh
# Keep the repo's workflow JSON the source of truth: import + publish it on every start.
# Set SIGNALLAB_IMPORT_WORKFLOWS=false to keep edits you made in the n8n editor.
set -e

if [ "${SIGNALLAB_IMPORT_WORKFLOWS:-true}" = "true" ]; then
  for f in /workflows/*.json; do
    echo "[signallab] importing $f"
    n8n import:workflow --input="$f"
  done
  for id in SignalLabIngest1 SignalLabScript1; do
    echo "[signallab] publishing workflow $id"
    n8n publish:workflow --id="$id" || echo "[signallab] WARN: publish of $id failed; activate it in the editor"
  done
fi

exec n8n start
