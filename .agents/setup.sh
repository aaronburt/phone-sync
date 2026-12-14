#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# Ensure required system packages are present on Debian/Ubuntu.
if command -v apt-get >/dev/null 2>&1 && command -v dpkg >/dev/null 2>&1; then
  missing_pkgs=()
  for pkg in curl unzip pkg-config libfontconfig-dev libfreetype-dev libx11-dev libxcb1-dev; do
    if ! dpkg -s "$pkg" 2>/dev/null | grep -q '^Status: install ok installed$'; then
      missing_pkgs+=("$pkg")
    fi
  done
  if [ "${#missing_pkgs[@]}" -gt 0 ]; then
    sudo_cmd=""
    if [ "$(id -u)" -ne 0 ] && command -v sudo >/dev/null 2>&1; then
      sudo_cmd="sudo"
    fi
    $sudo_cmd env DEBIAN_FRONTEND=noninteractive apt-get update
    $sudo_cmd env DEBIAN_FRONTEND=noninteractive apt-get install -y "${missing_pkgs[@]}"
  fi
fi

# Strip Ubuntu's non-interactive early-return guard so ~/.bashrc exports apply to all shells.
if [ -f "$HOME/.bashrc" ]; then
  sed -i '/case \$- in/,/esac/d' "$HOME/.bashrc" || true
else
  touch "$HOME/.bashrc"
fi

# Install Gradle 8.10.2 (required by AGP 8.7.3; matches CI) and add it to PATH.
GRADLE_VERSION="8.10.2"
GRADLE_DIR="$HOME/.local/gradle/gradle-${GRADLE_VERSION}"
if [ ! -x "$GRADLE_DIR/bin/gradle" ]; then
  mkdir -p "$HOME/.local/gradle"
  rm -rf "$GRADLE_DIR"
  tmpzip="$(mktemp /tmp/gradle-XXXXXX.zip)"
  curl -fsSL "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" -o "$tmpzip"
  unzip -qo "$tmpzip" -d "$HOME/.local/gradle"
  rm -f "$tmpzip"
fi

GRADLE_PATH_LINE='export PATH="$HOME/.local/gradle/gradle-8.10.2/bin:$PATH"'
grep -qxF "$GRADLE_PATH_LINE" "$HOME/.bashrc" || echo "$GRADLE_PATH_LINE" >> "$HOME/.bashrc"
export PATH="$GRADLE_DIR/bin:$PATH"

# Configure Gradle to use Google's Maven Central mirror and a 2 GB JVM heap.
mkdir -p "$HOME/.gradle/init.d"
cat <<'EOF' > "$HOME/.gradle/init.d/maven-central-mirror.gradle"
// Use Google's Maven Central mirror to avoid HTTP 429 rate limits in cloud environments.
def mirrorUrl = "https://maven-central.storage-download.googleapis.com/maven2/"
def rewriteRepos = { repos ->
    repos.all { repo ->
        if (repo instanceof MavenArtifactRepository && repo.url != null) {
            def url = repo.url.toString()
            if (url.startsWith("https://repo.maven.apache.org/maven2") ||
                url.startsWith("http://repo.maven.apache.org/maven2")) {
                repo.url = URI.create(mirrorUrl)
            }
        }
    }
}
gradle.settingsEvaluated { settings ->
    rewriteRepos(settings.pluginManagement.repositories)
    rewriteRepos(settings.dependencyResolutionManagement.repositories)
}
allprojects {
    rewriteRepos(buildscript.repositories)
    rewriteRepos(repositories)
}
EOF

touch "$HOME/.gradle/gradle.properties"
if grep -q '^org\.gradle\.jvmargs=' "$HOME/.gradle/gradle.properties"; then
  sed -i 's/^org\.gradle\.jvmargs=.*/org.gradle.jvmargs=-Xmx2g/' "$HOME/.gradle/gradle.properties"
else
  echo "org.gradle.jvmargs=-Xmx2g" >> "$HOME/.gradle/gradle.properties"
fi

if [ -z "${ANDROID_HOME:-}" ] && [ -d /opt/android-sdk ]; then
  export ANDROID_HOME=/opt/android-sdk
fi

# Warm Rust/Cargo and Android Gradle caches and verify the Android APK builds.
cargo fetch --manifest-path "$REPO_ROOT/desktop/Cargo.toml" --locked
gradle -p "$REPO_ROOT/android" assembleDebug --no-daemon
