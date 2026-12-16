#!/usr/bin/env bash
# 构建签名 APK：./build.sh  → app/build/outputs/apk/release/app-release.apk
# 引擎单测：./build.sh :engine:test
set -euo pipefail
cd "$(dirname "$0")"
source /workspace/work/tools/env.sh
SDK=$ANDROID_SDK_ROOT
G=/tmp/gradle-8.14.2
[ -x "$G/bin/gradle" ] || (cd /tmp && curl -sL -o g8.zip https://services.gradle.org/distributions/gradle-8.14.2-bin.zip && unzip -q -o g8.zip -d /tmp)
# Gradle 缓存放到工作区（/tmp 在内存里，GeckoView 的缓存会把内存挤爆），可用环境变量覆盖
export GRADLE_USER_HOME=${YS_GRADLE_HOME:-$(cd .. && pwd)/work/gradle-home}; mkdir -p "$GRADLE_USER_HOME"
echo "org.gradle.java.home=$JAVA_HOME
org.gradle.jvmargs=-Xmx3g -Dfile.encoding=UTF-8" > "$GRADLE_USER_HOME/gradle.properties"
echo "sdk.dir=$SDK" > local.properties
"$G/bin/gradle" --no-daemon -q -Pandroid.aapt2FromMavenOverride=$SDK/build-tools/35.0.0/aapt2 "${@:-:app:assembleRelease}"
