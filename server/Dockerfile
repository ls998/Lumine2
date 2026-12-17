FROM --platform=linux/amd64 yanwk/comfyui-boot:base-cu130-pt212@sha256:2a3af5d65b8034c88b1a550cdfad90bcbf6686c7a60039e980a9722f390bb33e AS dependencies

ENV PIP_DISABLE_PIP_VERSION_CHECK=1 \
    PIP_NO_CACHE_DIR=1 \
    CUDA_HOME=/usr/local/cuda-13.0 \
    TORCH_CUDA_ARCH_LIST=8.9 \
    MAX_JOBS=1 \
    NVCC_THREADS=1

WORKDIR /opt/lumine/server

RUN python3.13 - <<'PY'
import sys
import torch
import torchvision

assert sys.version_info[:2] == (3, 13), sys.version
assert torch.__version__.split("+")[0] == "2.12.0", torch.__version__
assert torch.version.cuda == "13.0", torch.version.cuda
assert torchvision.__version__.split("+")[0] == "0.27.0", torchvision.__version__
PY

COPY server/requirements-container.txt ./requirements-container.txt
RUN python3.13 -m pip install --no-cache-dir -r requirements-container.txt

COPY server/ ./
RUN chmod 755 docker/entrypoint.sh \
    && python3.13 -m pip install --no-cache-dir --no-deps --no-build-isolation .

FROM dependencies AS extension-build

COPY server/docker/patch_cuda_arch.py /usr/local/bin/patch_cuda_arch.py
RUN mkdir -p /tmp/sdist/causal /tmp/sdist/flash /opt/wheels \
    && python3.13 -m pip download --no-build-isolation --no-deps --no-binary=:all: --dest /tmp/sdist/causal causal-conv1d==1.6.2.post1 \
    && tar -xzf /tmp/sdist/causal/*.tar.gz --strip-components=1 -C /tmp/sdist/causal \
    && python3.13 /usr/local/bin/patch_cuda_arch.py causal /tmp/sdist/causal/setup.py \
    && CAUSAL_CONV1D_FORCE_BUILD=TRUE python3.13 -m pip wheel --no-build-isolation --no-deps --no-cache-dir --wheel-dir /opt/wheels /tmp/sdist/causal \
    && rm -rf /tmp/sdist/causal

RUN python3.13 -m pip download --no-build-isolation --no-deps --no-binary=:all: --dest /tmp/sdist/flash flash-attn==2.8.3 \
    && tar -xzf /tmp/sdist/flash/*.tar.gz --strip-components=1 -C /tmp/sdist/flash \
    && python3.13 /usr/local/bin/patch_cuda_arch.py flash /tmp/sdist/flash/setup.py \
    && FLASH_ATTN_CUDA_ARCHS=89 FLASH_ATTENTION_FORCE_BUILD=TRUE python3.13 -m pip wheel --no-build-isolation --no-deps --no-cache-dir --wheel-dir /opt/wheels /tmp/sdist/flash \
    && rm -rf /tmp/sdist/flash

FROM dependencies AS runtime

COPY --from=extension-build /opt/wheels /tmp/wheels
RUN python3.13 -m pip install --no-cache-dir --no-deps /tmp/wheels/*.whl \
    && rm -rf /tmp/wheels

EXPOSE 8000
ENTRYPOINT ["/opt/lumine/server/docker/entrypoint.sh"]
