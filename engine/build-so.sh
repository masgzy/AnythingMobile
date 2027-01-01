#!/usr/bin/env bash
# ============================================================
# AnythingMobile —— Rust 引擎 .so 一键构建脚本（alpha20 迁移）
#
# 产物: <输出目录>/<abi>/libanything.so
#       （arm64-v8a / armeabi-v7a / x86_64）
# 默认输出到 app/src/main/jniLibs/（AGP 自动打包）；
# CI 冒烟传入独立目录，避免污染 app 打包（阶段④接入前 .so 尚未被宿主加载）。
#
# 用法: ./build-so.sh [输出目录]     （默认 ../app/src/main/jniLibs）
#
# 依赖:
#   1. Rust (rustup)         https://rustup.rs/
#   2. Android NDK           环境变量 ANDROID_NDK_HOME 指向 NDK 根目录
#   3. cargo-ndk             缺失时本脚本会自动 cargo install
#
# 关键点:
#   - 16KB 页对齐: Android 15+ 的 16KB 页设备要求 .so 按
#     max-page-size=16384 链接，否则加载即崩溃。
#     链接参数已写入 engine/.cargo/config.toml 的各 android target rustflags。
#   - 构建的是 cdylib（默认 feature），panic 策略为 unwind，
#     FFI 边界 catch_unwind 才能生效（禁改 panic=abort）。
# ============================================================
set -euo pipefail

# 此模式与 CI 的指纹计算共用同一 NDK 解析，不安装工具、不创建输出目录。
# 显式路径无效时必须报错，不能悄悄改用另一个版本。
resolve_ndk() {
  local selected="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-${ANDROID_NDK_LATEST_HOME:-}}}"
  local d
  if [ -z "$selected" ]; then
    for d in "${ANDROID_HOME:-/nonexistent}/ndk/"* /usr/local/lib/android/sdk/ndk/* "$HOME/Android/Sdk/ndk/"* "$HOME/Library/Android/sdk/ndk/"*; do
      [ -d "$d" ] && selected="$d" && break
    done
  fi
  [ -n "$selected" ] && [ -f "$selected/source.properties" ] || {
    echo "错误: 未找到有效 Android NDK，请设置 ANDROID_NDK_HOME" >&2; return 1;
  }
  # cargo-ndk 会优先在给定路径下再查找版本目录；拒绝这种有歧义的根目录，
  # 防止指纹读取父目录 revision、cargo-ndk 实际却使用子目录的 NDK。
  for d in "$selected/"*; do
    if [ -d "$d" ] && [[ "${d##*/}" =~ ^[0-9]+\.[0-9]+\.[0-9]+([+-].*)?$ ]]; then
      echo "错误: NDK 路径包含嵌套版本目录，请指定唯一 NDK 根目录: $selected" >&2; return 1;
    fi
  done
  (cd "$selected" && pwd -P)
}
if [ "${1:-}" = "--print-ndk" ]; then
  resolve_ndk
  exit
fi

# 输出目录先解析为绝对路径（脚本随后会 cd 到 engine/）。
# 相对路径一律相对"脚本所在目录"解析，与调用方 CWD 无关：
#   ./engine/build-so.sh            → <repo>/app/src/main/jniLibs
#   ./engine/build-so.sh dist       → <repo>/engine/dist
#   cd engine && ./build-so.sh dist → <repo>/engine/dist
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
OUTPUT_DIR="${1:-$SCRIPT_DIR/../app/src/main/jniLibs}"
mkdir -p "$OUTPUT_DIR"
OUTPUT_DIR="$(cd "$OUTPUT_DIR" && pwd)"

cd "$SCRIPT_DIR"

# ---- 环境检查 ----
command -v cargo >/dev/null 2>&1 || { echo "错误: 未安装 Rust (cargo 不在 PATH)"; exit 1; }

ANDROID_NDK_HOME="$(resolve_ndk)"
export ANDROID_NDK_HOME
# cargo-ndk 和依赖构建脚本都只看到同一个已解析 NDK。
export ANDROID_NDK_ROOT="$ANDROID_NDK_HOME"
export ANDROID_NDK_PATH="$ANDROID_NDK_HOME"
export NDK_HOME="$ANDROID_NDK_HOME"
echo "NDK: $ANDROID_NDK_HOME"
echo "输出: $OUTPUT_DIR"

# 已确认发布且未撤回：https://crates.io/api/v1/crates/cargo-ndk/4.1.2
if ! command -v cargo-ndk >/dev/null 2>&1 || [ "$(cargo ndk --version)" != 'cargo-ndk 4.1.2' ]; then
  echo "安装 cargo-ndk 4.1.2..."
  cargo install cargo-ndk --version '=4.1.2' --locked --force
fi
[ "$(cargo ndk --version)" = 'cargo-ndk 4.1.2' ] || {
  echo "错误: PATH 中的 cargo-ndk 不是要求的 4.1.2"; exit 1;
}

# rustup 目标（幂等）
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android

# ---- 编译（release + 16KB 对齐）----
# 注意：必须显式 -t 列全三 ABI。实测 cargo-ndk 不带 -t 时按环境自动取舍，
# 在 CI 上可能只构建部分 ABI，导致产物校验失败。
ABIS=(arm64-v8a armeabi-v7a x86_64)
mkdir -p "$OUTPUT_DIR"

cargo ndk -o "$OUTPUT_DIR" \
  -t arm64-v8a -t armeabi-v7a -t x86_64 \
  --platform 24 build --release --locked

echo
echo "✅ 生成完成:"
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
  printf '### Rust 引擎 · libanything.so（打包前）\n\n| ABI | 字节 | MiB |\n|:---|---:|---:|\n' >> "$GITHUB_STEP_SUMMARY"
fi
for abi in "${ABIS[@]}"; do
  so="$OUTPUT_DIR/$abi/libanything.so"
  [ -f "$so" ] || { echo "   缺失: $so"; exit 1; }
  # du 报文件系统分配块，不是库的实际字节数。
  bytes=$(wc -c < "$so" | tr -d '[:space:]')
  mib=$(LC_ALL=C awk -v n="$bytes" 'BEGIN { printf "%.2f", n / 1048576 }')
  echo "   $so ($bytes B / $mib MiB)"
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    printf '| %s | %s | %s |\n' "$abi" "$bytes" "$mib" >> "$GITHUB_STEP_SUMMARY"
  fi
done

echo
echo "校验 16KB 对齐（期望 LOAD 段对齐 0x4000）:"
READER="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
[ -x "$READER" ] || READER=readelf
FAIL=0
for abi in "${ABIS[@]}"; do
  so="$OUTPUT_DIR/$abi/libanything.so"
  echo "  [$abi]"
  # 取 LOAD 行的 align 列（最后一列），必须全部 >= 0x4000
  # 注：bash 算术上下文直接识别 0x 前缀十六进制，无需 16# 基数语法
  ALIGNS=$("$READER" -lW "$so" | grep -E 'LOAD' | awk '{print $NF}')
  [ -n "$ALIGNS" ] || { echo "缺少 ELF LOAD 段: $so"; exit 1; }
  for a in $ALIGNS; do
    echo "    align=$a"
    if (( a < 0x4000 )); then
      echo "    ❌ 对齐不足 16KB"
      FAIL=1
    fi
  done
done
[ "$FAIL" -eq 0 ] || { echo "16KB 对齐校验失败"; exit 1; }
echo "✅ 16KB 对齐校验通过"
