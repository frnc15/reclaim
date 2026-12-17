#!/usr/bin/env bash
# Fetches a Gradle distribution into user space and installs the wrapper into android/.
set -euo pipefail

R="$HOME/.local/share/reclaim-toolchain"
GRADLE_VERSION="${GRADLE_VERSION:-8.14}"
PROJECT_DIR="/home/franc/miDev/reclaim/android"
mkdir -p "$R/downloads"

if [ ! -x "$R/gradle-$GRADLE_VERSION/bin/gradle" ]; then
  echo "downloading gradle $GRADLE_VERSION"
  curl -fL --retry 3 --connect-timeout 20 -sS -o "$R/downloads/gradle.zip" \
    "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip"
  rm -rf "$R/downloads/gradle-extract"
  mkdir -p "$R/downloads/gradle-extract"
  if command -v unzip >/dev/null 2>&1; then
    unzip -q -o "$R/downloads/gradle.zip" -d "$R/downloads/gradle-extract"
  else
    python3 -c "import sys,zipfile; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])" \
      "$R/downloads/gradle.zip" "$R/downloads/gradle-extract"
  fi
  rm -rf "$R/gradle-$GRADLE_VERSION"
  mv "$R/downloads/gradle-extract/gradle-$GRADLE_VERSION" "$R/gradle-$GRADLE_VERSION"
fi

export JAVA_HOME="$R/jdk"
"$R/gradle-$GRADLE_VERSION/bin/gradle" --version

# Generate the wrapper in a scratch dir so no Android configuration is required.
# Gradle 8.14 refuses to treat a directory as a build without a settings file.
SCRATCH="$(mktemp -d)"
cd "$SCRATCH"
: > settings.gradle
"$R/gradle-$GRADLE_VERSION/bin/gradle" --no-daemon --quiet wrapper \
  --gradle-version "$GRADLE_VERSION" --distribution-type bin
mkdir -p "$PROJECT_DIR/gradle/wrapper"
cp gradlew gradlew.bat "$PROJECT_DIR/"
cp gradle/wrapper/gradle-wrapper.jar gradle/wrapper/gradle-wrapper.properties "$PROJECT_DIR/gradle/wrapper/"
chmod +x "$PROJECT_DIR/gradlew"
rm -rf "$SCRATCH"
echo "wrapper installed:"
cat "$PROJECT_DIR/gradle/wrapper/gradle-wrapper.properties"
