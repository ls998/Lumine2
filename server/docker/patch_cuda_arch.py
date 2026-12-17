#!/usr/bin/env python3
"""Narrow pinned upstream CUDA extension builds to native RTX 4090 SM89."""

from __future__ import annotations

import argparse
from pathlib import Path


CAUSAL_START = "    cc_flag = []\n"
CAUSAL_END = "    # HACK: The compiler flag -D_GLIBCXX_USE_CXX11_ABI is set"
CAUSAL_REPLACEMENT = """    cc_flag = []

    if HIP_BUILD:
        raise RuntimeError("The SM89 container build requires CUDA, not HIP")
    if CUDA_HOME is None:
        raise RuntimeError("The SM89 container build requires the CUDA toolkit")
    cc_flag.extend(["-gencode", "arch=compute_89,code=sm_89"])

"""

FLASH_OLD = """    if "80" in cuda_archs():
        cc_flag.append("-gencode")
        cc_flag.append("arch=compute_80,code=sm_80")
"""
FLASH_NEW = """    if cuda_archs() != ["89"]:
        raise RuntimeError("The SM89 container build requires FLASH_ATTN_CUDA_ARCHS=89")
    cc_flag.extend(["-gencode", "arch=compute_89,code=sm_89"])
"""


def patch_causal(source: str) -> str:
    if source.count(CAUSAL_START) != 1 or source.count(CAUSAL_END) != 1:
        raise ValueError("causal-conv1d setup.py no longer matches the expected SM89 patch anchors")
    start = source.index(CAUSAL_START)
    end = source.index(CAUSAL_END, start)
    if end <= start:
        raise ValueError("causal-conv1d setup.py has reordered SM89 patch anchors")
    patched = source[:start] + CAUSAL_REPLACEMENT + source[end:]
    if patched.count("arch=compute_89,code=sm_89") != 1:
        raise ValueError("causal-conv1d patch did not select exactly SM89")
    return patched


def patch_flash(source: str) -> str:
    if source.count(FLASH_OLD) != 1:
        raise ValueError("flash-attn setup.py no longer matches the expected SM89 patch anchor")
    patched = source.replace(FLASH_OLD, FLASH_NEW, 1)
    if patched.count("arch=compute_89,code=sm_89") != 1:
        raise ValueError("flash-attn patch did not select exactly SM89")
    return patched


def self_test() -> None:
    causal_fixture = (
        CAUSAL_START
        + "    if HIP_BUILD:\n        cc_flag.append('-DBUILD_PYTHON_PACKAGE')\n"
        + CAUSAL_END
        + "\n"
    )
    flash_fixture = FLASH_OLD + "    if CUDA_HOME is not None:\n"
    causal_result = patch_causal(causal_fixture)
    flash_result = patch_flash(flash_fixture)
    for package, result in (("causal-conv1d", causal_result), ("flash-attn", flash_result)):
        if result.count("arch=compute_89,code=sm_89") != 1:
            raise AssertionError(f"{package} fixture does not select exactly SM89")
        if any(arch in result for arch in ("arch=compute_75", "arch=compute_80", "arch=compute_90")):
            raise AssertionError(f"{package} fixture contains another architecture target")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("package", choices=("causal", "flash"), nargs="?")
    parser.add_argument("setup_py", type=Path, nargs="?")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()

    if args.self_test:
        if args.package or args.setup_py:
            parser.error("--self-test takes no package or setup.py path")
        self_test()
        print("SM89 patch fixtures passed")
        return
    if not args.package or not args.setup_py:
        parser.error("provide a package and setup.py path, or use --self-test")

    original = args.setup_py.read_text(encoding="utf-8")
    patched = patch_causal(original) if args.package == "causal" else patch_flash(original)
    args.setup_py.write_text(patched, encoding="utf-8")


if __name__ == "__main__":
    main()
