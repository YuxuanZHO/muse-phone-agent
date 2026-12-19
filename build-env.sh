#!/bin/sh
# Source this before building Muse Phone Agent.
export TMPDIR="$HOME/workspace/phone-agent/tmp"
export JAVA_HOME="$HOME/workspace/rea/jdk"
export ANDROID_HOME="$HOME/workspace/phone-agent/sdk"
export ANDROID_SDK_ROOT="$HOME/workspace/phone-agent/sdk"
export ANDROID_NDK_HOME="$HOME/workspace/phone-agent/sdk/ndk/29.0.14206865"
export ANDROID_NDK_ROOT="$HOME/workspace/phone-agent/sdk/ndk/29.0.14206865"
export GRADLE_USER_HOME="$HOME/workspace/phone-agent/gradle-home"
export GRADLE_OPTS='-Xmx2g -Dfile.encoding=UTF-8'
export GRADLE_DAEMON_BIND_ADDRESS='::1'
export RUSTUP_HOME="$HOME/workspace/phone-agent/rustup"
export CARGO_HOME="$HOME/workspace/phone-agent/cargo"
export CARGO_BUILD_JOBS=2
export PATH="$JAVA_HOME/bin:$CARGO_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/build-tools/36.0.0:$HOME/workspace/phone-agent/host-tools/usr/bin:$PATH"
export LD_LIBRARY_PATH="$HOME/workspace/phone-agent/host-tools/usr/lib/x86_64-linux-gnu${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
export BISON_PKGDATADIR="$HOME/workspace/phone-agent/host-tools/usr/share/bison"
export M4="$HOME/workspace/phone-agent/host-tools/usr/bin/m4"
alias gradle-muse="$HOME/workspace/phone-agent/gradle-dist/gradle-9.6.0/bin/gradle --no-daemon --max-workers=2"
