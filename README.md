# Relaypad

An Android client for a game console's remote play protocol: use the phone as a controller, or stream the console's screen to the phone. This repository contains the complete corresponding source for the version published on Google Play, released to satisfy the AGPL-3.0 obligations of the underlying `chiaki-ng` library.

## Build

1. Android Studio with NDK r28 and CMake 3.22+ (both installable from the SDK Manager). JDK 17.
2. Host tools for the nanopb code generator: `protoc` and the Python `protobuf` package (`brew install protobuf && pip3 install protobuf` on macOS; `apt install protobuf-compiler python3-protobuf` on Debian/Ubuntu). Perl and make are needed to build OpenSSL.
3. `git submodule update --init --recursive`
4. Copy `app/google-services.json.example` to `app/google-services.json` with your own Firebase project, or leave it absent to build without analytics.
5. `./gradlew :app:bundleRelease` (signed with the debug key when no `keystore.properties` is present). Add `-PnativeAbis=arm64-v8a` to build a single ABI during development.

The first build downloads and compiles OpenSSL, Opus, json-c and miniupnpc for every ABI, which takes a while.

## License

Code: AGPL-3.0, see `LICENSE`. Third-party components and their licenses: see `NOTICE`. Name and icon are trademarks and are not licensed, see `TRADEMARK.md`.
