# Build the container image with GitHub Actions

The repository's image workflow builds on a standard GitHub-hosted runner and
pushes the result to GHCR. It does not build the image on your workstation.

## Workflow location and branch

The workflow is
[`.github/workflows/build-backend-image.yml`](../../.github/workflows/build-backend-image.yml).
It is committed and pushed on branch `copilot/sm89-backend-image` (workflow
setup commit `6fc5421`; current workflow changes are on that branch). Select
that branch when dispatching a run. The workflow's automatic push trigger is
also scoped to that branch and relevant container files.

## Dispatch a build in the GitHub UI

1. Open **Actions** in `ls998/Lumine2`.
2. Select **Build backend image**.
3. Choose **Run workflow** and select `copilot/sm89-backend-image`.
4. Choose an image variant:
   - `sm89` (default): publishes `ghcr.io/ls998/lumine2:sm89` and uses the
     `buildcache-sm89` cache.
   - `sm89-fast`: publishes `ghcr.io/ls998/lumine2:sm89-fast` and uses the
     separate `buildcache-sm89-fast` cache. This variant uses four parallel
     build jobs, but its previous attempt failed after the hosted runner lost
     communication; do not rely on this tag until a run succeeds.
5. Start the run and monitor it from the Actions page.

The workflow also publishes a variant-specific commit tag, such as
`sm89-sha-<short-sha>`. A failed or cancelled run does not mean that its image
tag was published.

## Dispatch with `gh`

From a machine authenticated to GitHub with permission to run Actions:

```bash
gh workflow run build-backend-image.yml \
  --repo ls998/Lumine2 \
  --ref copilot/sm89-backend-image \
  --field image_variant=sm89
```

Use `--field image_variant=sm89-fast` only when intentionally testing the
parallel variant. List recent runs and monitor a run by its ID:

```bash
gh run list --repo ls998/Lumine2 --workflow build-backend-image.yml
gh run watch RUN_ID --repo ls998/Lumine2 --exit-status
gh run view RUN_ID --repo ls998/Lumine2 --log
```

If GitHub reports `action_required` for a push-triggered run, inspect the run
in Actions and follow the repository's approval policy; a manual dispatch is
available from the workflow page.

## What the workflow does

- Uses `ubuntu-24.04` on a standard GitHub-hosted runner; it removes unused
  runner tool directories to reclaim disk space before building.
- Runs the SM89 CUDA patch fixtures, then uses Docker Buildx to build
  `linux/amd64` and push to GHCR.
- Uses the repository-scoped `GITHUB_TOKEN` with `packages: write`; no personal
  access token or local Docker daemon is required.
- Uses the pinned CUDA 13.0 / PyTorch 2.12 base. CUDA extensions target SM89;
  `MAX_JOBS=4` and `NVCC_THREADS=1` control compile parallelism.
- Uses a separate registry cache per variant so `sm89` and `sm89-fast` can run
  concurrently without racing on cache tags. The variant tags are also
  separate, as are the variant-specific commit-SHA tags; each variant has its
  own Actions concurrency group.

## GHCR visibility and verification

The first successful push creates the `lumine2` GHCR package. New packages
default to private, even when the repository is public. To make the image
pullable without authentication, open the package's **Package settings** and
set its visibility to **Public**.

Then verify the exact tag from a machine with Docker:

```bash
docker pull ghcr.io/ls998/lumine2:sm89
```

Use `:sm89-fast` only after its corresponding Actions run succeeds and that
tag can be pulled. The already successful
[run 50002841464](https://github.com/ls998/Lumine2/actions/runs/50002841464)
published the `sm89` image; a CPU-hosted build confirms packaging, not RTX
4090 runtime behavior. Follow
[CONTAINER_IMAGE.md](CONTAINER_IMAGE.md) for running the image and the GPU
smoke-test caveat.

## Troubleshooting

- **`action_required`:** review the run in Actions and follow GitHub's
  repository approval controls. Do not assume the image was built.
- **Runner lost communication:** GitHub reports this when the runner process
  terminates or loses connectivity; CPU/memory pressure is one possible cause,
  but the message alone does not identify which. The previous `sm89-fast` run
  failed this way. Retry only after checking the failure and runner/resource
  settings.
- **Package not public:** change visibility in the GHCR package settings;
  repository visibility does not set package visibility.
- **Tag missing:** confirm the build concluded successfully, then inspect the
  run logs for the push step and check the exact variant tag.
