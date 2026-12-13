#!/usr/bin/env bash
# 构建签名 APK：./build.sh  → app/build/outputs/apk/release/app-release.apk
# 引擎单测：./build.sh :engine:test
set -euo pipefail
cd "$(dirname "$0")"
source /workspace/work/tools/env.sh
SDK=$ANDROID_SDK_ROOT
G=/tmp/gradle-8.14.2
[ -x "$G/bin/gradle" ] || (cd /tmp && curl -sL -o g8.zip https://services.gradle.org/distributions/gradle-8.14.2-bin.zip && unzip -q -o g8.zip -d /tmp)
export GRADLE_USER_HOME=/tmp/gh-yunsuo; mkdir -p $GRADLE_USER_HOME
echo "org.gradle.java.home=$JAVA_HOME
org.gradle.jvmargs=-Xmx3g -Dfile.encoding=UTF-8" > $GRADLE_USER_HOME/gradle.properties
echo "sdk.dir=$SDK" > local.properties
"$G/bin/gradle" --no-daemon -q -Pandroid.aapt2FromMavenOverride=$SDK/build-tools/35.0.0/aapt2 "${@:-:app:assembleRelease}"
