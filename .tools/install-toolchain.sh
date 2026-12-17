#!/usr/bin/env bash
# User-space Android toolchain install for Reclaim. No root required.
set -euo pipefail

ROOT="${RECLAIM_TOOLCHAIN:-$HOME/.local/share/reclaim-toolchain}"
SDK="$ROOT/android-sdk"
JDK="$ROOT/jdk"
DL="$ROOT/downloads"
mkdir -p "$SDK/cmdline-tools" "$JDK" "$DL"

fetch() { curl -fL --retry 3 --connect-timeout 20 -o "$2" "$1"; }

extract_zip() {
  local zip="$1" dest="$2"
  if command -v unzip >/dev/null 2>&1; then
    unzip -q -o "$zip" -d "$dest"
  else
    python3 -c "import sys,zipfile; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])" "$zip" "$dest"
    chmod -R +x "$dest" 2>/dev/null || true
  fi
}

echo "[1/4] JDK 21"
if [ ! -x "$JDK/bin/java" ]; then
  fetch "https://api.adoptium.net/v3/binary/latest/21/ga/linux/x64/jdk/hotspot/normal/eclipse" "$DL/jdk21.tar.gz"
  tar -xzf "$DL/jdk21.tar.gz" -C "$JDK" --strip-components=1 --exclude='jmods' --exclude='demo'
fi
export JAVA_HOME="$JDK"
export PATH="$JAVA_HOME/bin:$PATH"
java -version 2>&1 | head -1

echo "[2/4] cmdline-tools"
LATEST="$SDK/cmdline-tools/latest"
if [ ! -x "$LATEST/bin/sdkmanager" ]; then
  got=""
  for build in 13114758 11076708 12700392; do
    if fetch "https://dl.google.com/android/repository/commandlinetools-linux-${build}_latest.zip" "$DL/cmdline.zip"; then
      got="$build"; break
    fi
  done
  [ -n "$got" ] || { echo "no cmdline-tools build reachable" >&2; exit 1; }
  rm -rf "$DL/cmdline-extract" "$LATEST"; mkdir -p "$DL/cmdline-extract"
  extract_zip "$DL/cmdline.zip" "$DL/cmdline-extract"
  mv "$DL/cmdline-extract/cmdline-tools" "$LATEST"
fi
"$LATEST/bin/sdkmanager" --version

echo "[3/4] licenses"
yes | "$LATEST/bin/sdkmanager" --sdk_root="$SDK" --licenses >/dev/null 2>&1 || true

echo "[4/4] platform + build-tools"
install_pkg() {
  local label="$1"; shift
  for pkg in "$@"; do
    echo "  trying $pkg"
    if "$LATEST/bin/sdkmanager" --sdk_root="$SDK" "$pkg" >/dev/null 2>&1; then
      echo "  installed $pkg ($label)"; return 0
    fi
  done
  echo "  FAILED for $label" >&2; return 1
}
install_pkg platform "platforms;android-36" "platforms;android-35"
install_pkg build-tools "build-tools;36.0.0" "build-tools;35.0.0" "build-tools;34.0.0"
install_pkg platform-tools "platform-tools"

echo "SDK_ROOT=$SDK"
echo "JAVA_HOME=$JAVA_HOME"
ls "$SDK"
du -sh "$ROOT"
