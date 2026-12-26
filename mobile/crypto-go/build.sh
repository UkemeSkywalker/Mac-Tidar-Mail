#!/bin/sh
# Builds the encryption library for both phones into mobile/crypto-go/build (not committed).
# Needs Go, Xcode, the Android NDK and Android Studio (for its Java).
set -eu
cd "$(dirname "$0")"
: "${ANDROID_HOME:=$HOME/Library/Android/sdk}"
: "${ANDROID_NDK_HOME:=$ANDROID_HOME/ndk/29.0.14206865}"
: "${JAVA_HOME:=/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
export ANDROID_HOME ANDROID_NDK_HOME JAVA_HOME
bin="$PWD/build/bin"
mkdir -p "$bin"
GOBIN="$bin" go install golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
PATH="$bin:$JAVA_HOME/bin:$PATH"
export PATH
what="${1:-all}"
if [ "$what" != ios ]; then
  # 16 KB page alignment is required by Google Play on Android 15 and later.
  gomobile bind -target=android/arm64,android/amd64 -androidapi 28 -javapkg com.mactidar.mail \
    -trimpath -ldflags="-s -w -extldflags=-Wl,-z,max-page-size=16384" -o build/mailcrypto.aar .
fi
if [ "$what" != android ]; then
  gomobile bind -target=ios,iossimulator -iosversion 17.0 -trimpath -ldflags="-s -w" -o build/Mailcrypto.xcframework .
fi
