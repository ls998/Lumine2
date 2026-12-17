#!/usr/bin/env bash
set -euo pipefail

if [[ -z "${MODEL_PATH:-}" ]]; then
    echo "Set MODEL_PATH to the mounted Lumine 2 checkpoint directory." >&2
    exit 2
fi

if [[ ! -f "$MODEL_PATH/config.json" ]]; then
    echo "No config.json in MODEL_PATH=$MODEL_PATH; mount the checkpoint volume and try again." >&2
    exit 2
fi

exec bash /opt/lumine/server/start.sh "$@"
