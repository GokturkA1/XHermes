#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUST_DIR="${SCRIPT_DIR}/rust"
API_LEVEL="${XHERMES_ANDROID_API:-24}"

if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  if [ -n "${ANDROID_HOME:-}" ] && [ -d "${ANDROID_HOME}/ndk/27.1.12297006" ]; then
    ANDROID_NDK_HOME="${ANDROID_HOME}/ndk/27.1.12297006"
  elif [ -n "${ANDROID_HOME:-}" ] && [ -d "${ANDROID_HOME}/ndk" ]; then
    ANDROID_NDK_HOME="$(ls -d "${ANDROID_HOME}"/ndk/* | sort -V | tail -n 1)"
  else
    echo "ERROR: ANDROID_NDK_HOME is not set and could not be located under ANDROID_HOME." >&2
    exit 1
  fi
fi

UNAME_S="$(uname -s)"
case "${UNAME_S}" in
  Linux*)  HOST_TAG="linux-x86_64" ;;
  Darwin*) HOST_TAG="darwin-x86_64" ;;
  *)       echo "Unsupported host OS: ${UNAME_S}" >&2; exit 1 ;;
esac

TOOLCHAIN_BIN="${ANDROID_NDK_HOME}/toolchains/llvm/prebuilt/${HOST_TAG}/bin"
if [ ! -d "${TOOLCHAIN_BIN}" ]; then
  echo "ERROR: NDK LLVM toolchain not found at ${TOOLCHAIN_BIN}" >&2
  exit 1
fi

export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="${TOOLCHAIN_BIN}/aarch64-linux-android${API_LEVEL}-clang"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="${TOOLCHAIN_BIN}/armv7a-linux-androideabi${API_LEVEL}-clang"
export CARGO_TARGET_I686_LINUX_ANDROID_LINKER="${TOOLCHAIN_BIN}/i686-linux-android${API_LEVEL}-clang"
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="${TOOLCHAIN_BIN}/x86_64-linux-android${API_LEVEL}-clang"

export CARGO_TARGET_AARCH64_LINUX_ANDROID_AR="${TOOLCHAIN_BIN}/llvm-ar"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_AR="${TOOLCHAIN_BIN}/llvm-ar"
export CARGO_TARGET_I686_LINUX_ANDROID_AR="${TOOLCHAIN_BIN}/llvm-ar"
export CARGO_TARGET_X86_64_LINUX_ANDROID_AR="${TOOLCHAIN_BIN}/llvm-ar"

export CC_aarch64_linux_android="${CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER}"
export CC_armv7_linux_androideabi="${CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER}"
export CC_i686_linux_android="${CARGO_TARGET_I686_LINUX_ANDROID_LINKER}"
export CC_x86_64_linux_android="${CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER}"

export AR_aarch64_linux_android="${TOOLCHAIN_BIN}/llvm-ar"
export AR_armv7_linux_androideabi="${TOOLCHAIN_BIN}/llvm-ar"
export AR_i686_linux_android="${TOOLCHAIN_BIN}/llvm-ar"
export AR_x86_64_linux_android="${TOOLCHAIN_BIN}/llvm-ar"

export RANLIB_aarch64_linux_android="${TOOLCHAIN_BIN}/llvm-ranlib"
export RANLIB_armv7_linux_androideabi="${TOOLCHAIN_BIN}/llvm-ranlib"
export RANLIB_i686_linux_android="${TOOLCHAIN_BIN}/llvm-ranlib"
export RANLIB_x86_64_linux_android="${TOOLCHAIN_BIN}/llvm-ranlib"

export CFLAGS_aarch64_linux_android="-fPIC"
export CFLAGS_armv7_linux_androideabi="-fPIC"
export CFLAGS_i686_linux_android="-fPIC"
export CFLAGS_x86_64_linux_android="-fPIC"

# Ensure libffi-sys configure picks up llvm-ar / llvm-ranlib cleanly
export RANLIB="${TOOLCHAIN_BIN}/llvm-ranlib"

# Remap build host paths for reproducible staticlib outputs across CI and F-Droid buildservers
export RUSTFLAGS="${RUSTFLAGS:+${RUSTFLAGS} }--remap-path-prefix=${RUST_DIR}=/src/xhermes-ffi/rust --remap-path-prefix=${HOME}/.cargo=/cargo"

# Allow filtering ABIs via XHERMES_ABIS (comma-separated, e.g. "arm64-v8a").
# Defaults to all 4 supported Android ABIs.
ABIS_CSV="${XHERMES_ABIS:-arm64-v8a,armeabi-v7a,x86,x86_64}"
IFS=',' read -r -a REQUESTED_ABIS <<< "${ABIS_CSV}"

TARGETS=()
for abi in "${REQUESTED_ABIS[@]}"; do
  abi_trimmed="$(echo "${abi}" | tr -d '[:space:]')"
  case "${abi_trimmed}" in
    arm64-v8a)   TARGETS+=("aarch64-linux-android") ;;
    armeabi-v7a) TARGETS+=("armv7-linux-androideabi") ;;
    x86)         TARGETS+=("i686-linux-android") ;;
    x86_64)      TARGETS+=("x86_64-linux-android") ;;
    "")          ;;
    *)
      echo "ERROR: Unsupported ABI in XHERMES_ABIS: ${abi_trimmed}" >&2
      exit 1
      ;;
  esac
done

if [ "${#TARGETS[@]}" -eq 0 ]; then
  echo "ERROR: No valid Android ABIs resolved from XHERMES_ABIS=${ABIS_CSV}" >&2
  exit 1
fi

echo "Building xhermes_ffi_core (Rust + libffi) for [${TARGETS[*]}] using NDK at ${ANDROID_NDK_HOME} (API ${API_LEVEL})..."
cd "${RUST_DIR}"

for target in "${TARGETS[@]}"; do
  echo "  -> cargo build --release --target ${target}"
  cargo build --release --target "${target}"
  LIB_PATH="${RUST_DIR}/target/${target}/release/libxhermes_ffi_core.a"
  if [ ! -f "${LIB_PATH}" ]; then
    echo "ERROR: Expected staticlib not produced: ${LIB_PATH}" >&2
    exit 1
  fi
  ls -lh "${LIB_PATH}"
done

echo "Rust+libffi staticlibs built successfully for ${#TARGETS[@]} ABI(s)."
