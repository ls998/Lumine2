# RunPod handoff

## Image and compatibility

Use the public image `ghcr.io/ls998/lumine2:sm89`. It was published by
[Actions run 50002841464](https://github.com/ls998/Lumine2/actions/runs/50002841464)
and verified as anonymously pullable. The experimental `sm89-fast` tag was
not published; its build failed after the hosted runner lost communication.
The starter Pod template settings are in
[`server/runpod-template.json`](../runpod-template.json); select the GPU
separately when you deploy a Pod. The JSON defines a reusable Pod template;
it does not itself create or start a Pod. Its 50 GB container disk and 100 GB
Pod volume are starter sizes; adjust them to fit the image, checkpoint, and
your storage budget.

The image targets Linux/AMD64 and SM89 (NVIDIA RTX 4090), with CUDA 13.0 and
PyTorch 2.12. Run it on a GPU Pod with an NVIDIA GPU that supports SM89 and a
compatible driver. Use a standard GPU Pod rather than a serverless endpoint for
the first deployment: this server keeps game state in its process and is
designed for one game instance per server.

The image does not include model weights. A checkpoint directory must be
available inside the Pod and contain `config.json`, model weights, and the
tokenizer/processor files. Set `MODEL_PATH` to that directory.

## Create the Pod

In the RunPod console:

1. Choose **Pods** → **Deploy** and select an available NVIDIA RTX 4090 GPU
   (one GPU).
2. Set **Container Image** to `ghcr.io/ls998/lumine2:sm89`.
3. Allocate container disk space for the image and its unpacked layers.
4. The starter template allocates a 100 GB Pod volume disk mounted at
   `/workspace` for model files; increase it if your checkpoint needs more
   room. This volume survives Pod restarts but is removed when the Pod is
   terminated. If the checkpoint must survive Pod deletion, attach a RunPod
   Network Volume at `/workspace` when creating the Pod instead. Network
   Volumes are account resources and aren't embedded in the reusable template.
5. Put the checkpoint under `/workspace/models/lumine2` and add the
   environment variable:

   ```text
   MODEL_PATH=/workspace/models/lumine2
   ```

   Make sure the files are present before the application starts; the image
   exits if `$MODEL_PATH/config.json` is missing.
6. Under **Expose HTTP Ports**, add `8000`.
7. Leave the image's default entrypoint in place and deploy the Pod.

The server binds to `0.0.0.0:8000` by default. Once the Pod is ready, RunPod
provides an HTTPS proxy URL in the form:

```text
https://<POD_ID>-8000.proxy.runpod.net
```

Keep that base URL for clients. The Pod must remain running for requests to
succeed.

## Verify the service

Check health through the RunPod proxy:

```bash
export LUMINE_BASE_URL="https://<POD_ID>-8000.proxy.runpod.net"
curl --fail "$LUMINE_BASE_URL/health"
```

The service provides an OpenAI-compatible endpoint at
`POST /v1/chat/completions`. A minimal request shape is:

```bash
curl --fail "$LUMINE_BASE_URL/v1/chat/completions" \
  -H 'Content-Type: application/json' \
  --data '{
    "messages": [
      {"role": "user", "content": "Hello"}
    ],
    "max_tokens": 64
  }'
```

For a new game or session, `POST /reset` clears the state of that Pod's Lumine
process:

```bash
curl --fail -X POST "$LUMINE_BASE_URL/reset"
```

Do not share one Pod among unrelated games or sessions: state is process-local,
and reset affects that process. Route each game's requests consistently to its
own Lumine Pod. The server serializes inference; a reset while its inference
slot is busy can return HTTP 409.

## Security and operations

RunPod's HTTP proxy makes an exposed service reachable through a public HTTPS
URL. HTTPS protects transport, but the Lumine API does not implement
authentication. Do not send sensitive data or expose the endpoint to
untrusted clients without adding an authentication gateway or another
appropriate access-control layer.

Model files should live on persistent storage, not only on the container disk.
RunPod documents that Network Volumes persist independently of Pods; Pod volume
disk data is removed when its Pod is terminated. Keep a backup of the model
checkpoint and record which model revision is mounted.

The image's `/health` endpoint includes state information; treat its response
as operational data and limit access accordingly. A successful image build
only verifies packaging. Confirm the selected GPU, model load, inference
latency, and returned output on the actual RunPod Pod before relying on it.

## References

- [RunPod: Deploy and manage Pods](https://docs.runpod.io/pods/manage-pods)
- [RunPod: Expose HTTP ports](https://docs.runpod.io/pods/configuration/expose-ports)
- [RunPod: Storage types](https://docs.runpod.io/pods/storage/types)
- [RunPod: Manage Pod templates](https://docs.runpod.io/pods/templates/manage-templates)
- [Container image instructions](CONTAINER_IMAGE.md)
- [Build the image with GitHub Actions](BUILD_IMAGE_WITH_ACTIONS.md)
