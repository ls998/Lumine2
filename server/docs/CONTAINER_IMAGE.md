# Linux container image

After a successful default GitHub Actions build, the image is available as
`ghcr.io/ls998/lumine2:sm89`. A manually dispatched `sm89-fast` variant uses
its own image tag and BuildKit cache so it can build alongside the default.
Images are built for Linux/AMD64 and RTX 4090
(SM89), using the pinned CUDA 13.0 / PyTorch 2.12.0 base and Python 3.13.
`causal-conv1d` and
FlashAttention are compiled for SM89 only; the image does not use their
portable fallbacks. Extension builds use up to four parallel jobs on the
standard GitHub-hosted runner.

The image contains the server and its runtime dependencies, not model weights.
Keep the checkpoint on a separate host volume and mount it read-only:

```bash
docker run --rm --gpus all \
  --publish 8000:8000 \
  --volume /path/to/lumine-model:/models:ro \
  --env MODEL_PATH=/models \
  ghcr.io/ls998/lumine2:sm89
```

Replace `/path/to/lumine-model` with the directory containing `config.json`.
Server startup performs its normal dependency and GPU checks before listening.
Verify readiness with:

```bash
curl --fail http://localhost:8000/health
```

The [GitHub Actions workflow](../../.github/workflows/build-backend-image.yml)
publishes the image and a reusable BuildKit cache to GHCR. New GHCR packages
default to private; set `lumine2` to public in its **Package settings** before
sharing the image. The workflow removes large, unneeded tool directories from
the ephemeral hosted runner before the build; it never builds the image on the
developer host. A successful CPU-hosted build does not replace an RTX 4090 GPU
smoke test.

For RunPod Pod setup, persistent model storage, endpoint access, and security,
see [RUNPOD_HANDOFF.md](RUNPOD_HANDOFF.md).
The starter Pod template configuration is at
[`server/runpod-template.json`](../runpod-template.json).

For manual and `gh` instructions to build this image using GitHub Actions, see
[BUILD_IMAGE_WITH_ACTIONS.md](BUILD_IMAGE_WITH_ACTIONS.md).
