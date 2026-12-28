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
  # android/arm is for older and cheaper phones and tablets. 16 KB page alignment is required by Google Play on Android 15 and later.
  gomobile bind -target=android/arm64,android/arm,android/amd64 -androidapi 28 -javapkg com.mactidar.mail \
    -trimpath -ldflags="-s -w -extldflags=-Wl,-z,max-page-size=16384" -o build/mailcrypto.aar .
  # Gradle libraries can't use a loose .aar, so lay it out as a tiny local repository.
  repo=build/m2/com/mactidar/mail/native/mailcrypto/1.0
  mkdir -p "$repo"
  cp build/mailcrypto.aar "$repo/mailcrypto-1.0.aar"
  cat > "$repo/mailcrypto-1.0.pom" <<POM
<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
<groupId>com.mactidar.mail.native</groupId><artifactId>mailcrypto</artifactId><version>1.0</version><packaging>aar</packaging></project>
POM
fi
if [ "$what" != android ]; then
  gomobile bind -target=ios,iossimulator -iosversion 17.0 -trimpath -ldflags="-s -w" -o build/Mailcrypto.xcframework .
fi
