# Runlayer handoff

## What the image does

The published image, `ghcr.io/ls998/lumine2:sm89`, runs Lumine 2 inference.
The `sm89` tag is the successful image from
[Actions run 50002841464](https://github.com/ls998/Lumine2/actions/runs/50002841464)
and was verified as anonymously pullable. Do not use `sm89-fast` yet: its
parallel build failed before publishing that tag.

This image is **not itself an MCP server**. It exposes:

- `POST /v1/chat/completions` for OpenAI-compatible inference
- `POST /reset` to clear the process's current conversation/game state
- `GET /health` for status and state information

It does not expose Runlayer's MCP endpoint (normally `/mcp`). Deploying this
image as a Runlayer custom MCP server will not make it callable as an MCP tool.
An MCP adapter is needed to translate Runlayer tool calls to the inference API.

## Recommended architecture

```text
MCP client
    |
    v
Runlayer MCP adapter (implements /mcp and Runlayer authentication)
    |
    | authenticated HTTPS, private network if available
    v
GPU-capable host running ghcr.io/ls998/lumine2:sm89
```

Run the inference container on a host with an NVIDIA GPU and NVIDIA Container
Toolkit. The image targets Linux/AMD64 and SM89 (RTX 4090) with CUDA 13.0 and
PyTorch 2.12. The model weights are not in the image; provide them as a mounted
checkpoint directory containing `config.json` and the model files.

Runlayer's public custom-server deployment instructions describe Docker builds
and CPU/memory sizing, and its deployment overview describes ECS Fargate with
EC2 for optional ML services. The public custom-server manifest does not
document a GPU device request. Confirm GPU access with the Runlayer
administrator before considering a direct inference deployment there. The
portable default is a GPU host outside the Runlayer MCP adapter deployment,
reachable over a protected network connection.

## Start the inference service

On the GPU host, make the checkpoint available at `/models` and run:

```bash
docker run -d --restart unless-stopped \
  --name lumine2 \
  --gpus all \
  --publish 127.0.0.1:8000:8000 \
  --volume /srv/lumine-model:/models:ro \
  --env MODEL_PATH=/models \
  ghcr.io/ls998/lumine2:sm89
```

Replace `/srv/lumine-model` with the host directory containing `config.json`.
The loopback-only port binding is intentional: put a TLS/authentication
reverse proxy or private network in front of the service before allowing
Runlayer to reach it. The inference API does not provide a Runlayer MCP
authentication layer. Do not expose port 8000 directly to the public internet.

Check startup on the host:

```bash
curl --fail http://127.0.0.1:8000/health
```

The container listens on port 8000 by default. Its entrypoint requires
`MODEL_PATH` and exits with an error if `$MODEL_PATH/config.json` is missing.

## Build the Runlayer adapter

Create a separate, lightweight MCP server that:

1. Implements the Runlayer-supported MCP transport and tool schemas.
2. Accepts the game/session input needed by the client and forwards it to
   `POST ${LUMINE_BASE_URL}/v1/chat/completions`.
3. Uses the Lumine request and response format expected by the client; keep
   model-specific protocol handling in the adapter, not in Runlayer config.
4. Calls `POST ${LUMINE_BASE_URL}/reset` only when starting a new game/session.
5. Keeps each game/session pinned to its own Lumine process. Lumine keeps state
   in the server process and is designed for one game instance per server;
   sharing one instance across unrelated sessions can mix or reset state.
6. Handles timeouts, streaming responses if required, `409` from a busy reset,
   and upstream/network errors without returning a successful-looking response.

Deploy that adapter using Runlayer's custom MCP instructions. Its manifest
should point `service.port` and `service.path` at the adapter (commonly port
8000 and `/mcp`), not at the Lumine inference container. Set the adapter's
`LUMINE_BASE_URL` to the protected inference endpoint and configure any
upstream credential as a Runlayer secret. Do not add `/mcp` or health paths to
Runlayer's unauthenticated `service.expose` list.

Before deploying, verify that the Runlayer environment can resolve and reach
the GPU host over HTTPS/private networking. If it cannot, the inference
endpoint needs an approved network path; making port 8000 public without
authentication is not a safe workaround.

## Smoke test

After both services are deployed:

1. Confirm the GPU host reports a healthy Lumine process at `/health`.
2. Invoke the adapter's MCP tool from an authorized client.
3. Confirm the adapter reaches `/v1/chat/completions` and returns the expected
   Lumine response.
4. Start a new game/session and verify the adapter resets or selects a
   dedicated Lumine process without affecting another active session.
5. Confirm unauthorized users cannot call the MCP tool or the inference API.

## References

- [Runlayer custom MCP server deployment](https://docs.runlayer.com/platform-deploy)
- [Runlayer MCP setup and client connection](https://docs.runlayer.com/runlayer-mcp)
- [Runlayer deployment overview](https://docs.runlayer.com/deployment/overview)
- [Lumine container image instructions](CONTAINER_IMAGE.md)
