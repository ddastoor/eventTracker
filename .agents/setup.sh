#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

# Ensure ~/.bashrc does not exit early in non-interactive shells
touch "${HOME}/.bashrc"
sed -i '/case \$- in/,/esac/d' "${HOME}/.bashrc" 2>/dev/null || true

# Configure Android SDK environment variables if installed at /opt/android-sdk
if [ -d "/opt/android-sdk" ]; then
  grep -qxF 'export ANDROID_HOME=/opt/android-sdk' "${HOME}/.bashrc" \
    || echo 'export ANDROID_HOME=/opt/android-sdk' >> "${HOME}/.bashrc"
  grep -qxF 'export ANDROID_SDK_ROOT=/opt/android-sdk' "${HOME}/.bashrc" \
    || echo 'export ANDROID_SDK_ROOT=/opt/android-sdk' >> "${HOME}/.bashrc"
  export ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
  export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
fi

# Configure Gradle Maven Central mirror via Google Cloud Storage mirror
mkdir -p "${HOME}/.gradle/init.d"
cat <<'EOF' > "${HOME}/.gradle/init.d/maven-central-mirror.gradle"
def mirrorUrl = "https://maven-central.storage-download.googleapis.com/maven2"

def rewriteRepos = { RepositoryHandler repos ->
    repos.all { ArtifactRepository repo ->
        if (repo instanceof MavenArtifactRepository) {
            def urlStr = repo.url?.toString() ?: ""
            if (urlStr.startsWith("https://repo.maven.apache.org/maven2") ||
                urlStr.startsWith("https://repo1.maven.org/maven2")) {
                repo.setUrl(mirrorUrl)
            }
        }
    }
}

gradle.beforeSettings { settings ->
    rewriteRepos(settings.pluginManagement.repositories)
    rewriteRepos(settings.dependencyResolutionManagement.repositories)
}
EOF

# Configure Robolectric Maven repository mirror
touch "${HOME}/.gradle/gradle.properties"
grep -qxF 'robolectricRepo=https://maven-central.storage-download.googleapis.com/maven2' "${HOME}/.gradle/gradle.properties" \
  || echo 'robolectricRepo=https://maven-central.storage-download.googleapis.com/maven2' >> "${HOME}/.gradle/gradle.properties"

# Download Gradle wrapper distribution, warm dependency caches, build debug APK, and run unit tests
cd "${REPO_ROOT}"
./gradlew --no-daemon assembleDebug testDebugUnitTest
