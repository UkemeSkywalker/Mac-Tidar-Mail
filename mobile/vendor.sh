#!/bin/sh
# Downloads SQLCipher for iPhone from its official release and refuses it if the checksum differs
# from the one in the project's own Package.swift.
set -eu
cd "$(dirname "$0")"
sum=6f9bb444b0044ef5d05dd4fdcc85c0b4d4b5ce4ed938d7b6684c6b23fd4d960a
mkdir -p vendor
curl -fsSL -o vendor/SQLCipher.zip https://github.com/sqlcipher/SQLCipher.swift/releases/download/4.22.0/SQLCipher.xcframework.zip
echo "$sum  vendor/SQLCipher.zip" | shasum -a 256 -c -
unzip -qo vendor/SQLCipher.zip -d vendor
rm vendor/SQLCipher.zip
