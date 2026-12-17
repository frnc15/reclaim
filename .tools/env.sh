# Source this to build Reclaim from a shell: `source .tools/env.sh`
# The toolchain lives entirely in user space; no root or system package required.
export RECLAIM_TOOLCHAIN="$HOME/.local/share/reclaim-toolchain"
export JAVA_HOME="$RECLAIM_TOOLCHAIN/jdk"
export ANDROID_HOME="$RECLAIM_TOOLCHAIN/android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
