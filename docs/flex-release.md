# RADE Connect for Android

## Install and update

Download [`RADE-Connect-1.0.1-arm64.apk`](https://github.com/rjairam/RADE_decode_Android/releases/download/connect-1.0.1/RADE-Connect-1.0.1-arm64.apk) from [GitHub Releases](https://github.com/rjairam/RADE_decode_Android/releases/tag/connect-1.0.1). RADE Connect 1.0.1 requires a 64-bit ARM device running Android 8 or later.

**Upgrading from RADE Flex 1.0.0** — Install the APK over the existing app. The package (`io.github.rjairam.radeflex`) and signing key are unchanged. Android keeps your settings, recordings, saved sign-in and radio certificate pins.

**Moving from Preview 10 or the upstream app** — Those apps can stay installed. Each has separate app data. Disconnect the other client before using the same radio resources. Grant permissions and [pair SmartLink](flex-smartlink.md) in RADE Connect. **Allow transmit** defaults to on. Turn it off in each connection mode you use for receive-only operation before connecting.

## Open in Android Studio

Open the directory containing `settings.gradle.kts` and `gradlew` with **File → Open**. Use JDK 21, SDK Platform 35, NDK 28.2.13676358 and CMake 3.22.1. Allow Gradle sync to finish. Under **Build Variants**, select the app variant for your task.

| Variant | Purpose |
|---|---|
| `debug` | Install and run a development build named RADE Connect Preview |
| `flexRelease` | Build the non-debuggable RADE Connect APK for separate signing |
| `release` | Original upstream package and signing configuration |

The project keeps the original Kotlin namespace for native library compatibility. The internal variant name `flexRelease` and the signing and verification filenames are unchanged. For SmartLink builds follow [the configuration guide](flex-smartlink.md). Keep registration settings in local properties or environment variables. No SmartLink account is needed for offline tests or LAN operation.

## Build and verify

```sh
git clone --branch connect-1.0.1 https://github.com/rjairam/RADE_decode_Android.git
cd RADE_decode_Android
./gradlew :app:testDebugUnitTest :app:assembleFlexRelease
```

The unsigned APK is under `app/build/outputs/apk/flexRelease/`. Sign a copy with [Android SDK apksigner](https://developer.android.com/tools/apksigner) using your own keystore. Keep the private key and password outside the project and back them up securely. Save the signed APK outside the source tree.

For official builds of this fork, compare the downloaded files with `SHA256SUMS.txt` and run the following command from a trusted checkout. Set `ANDROID_HOME` or `APKSIGNER` if the SDK path is unavailable in local properties.

```sh
scripts/verify-flex-apk.sh /path/to/RADE-Connect-1.0.1-arm64.apk
```

The script checks the package, label, non-debuggable flag, v2/v3 signatures, signer count and [public certificate fingerprint](signing/flex-certificate.sha256). It rejects builds signed with other keys. The accompanying source archive includes build instructions, license notices and native dependency sources.
