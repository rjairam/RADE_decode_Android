# RADE Flex for Android

## Install and update

Download the ARM64 APK from [GitHub Releases](https://github.com/rjairam/RADE_decode_Android/releases/latest). RADE Flex 1.0.0 requires Android 8 or later. The package is `io.github.rjairam.radeflex`. Its dedicated release signature allows later RADE Flex builds with a higher version code to update it in place.

The upstream app and RADE Flex Preview keep their own settings, recordings and login data. They can remain installed. Disconnect the other client before using the same radio resources. Grant permissions and [pair SmartLink](flex-smartlink.md) in the new app. **Allow transmit** defaults to on. Turn it off in each connection mode you use for receive-only operation before connecting.

## Open in Android Studio

Open the directory containing `settings.gradle.kts` and `gradlew` with **File → Open**. Use JDK 21, SDK Platform 35, NDK 28.2.13676358 and CMake 3.22.1. Allow Gradle sync to finish. Under **Build Variants**, select the app variant for your task.

| Variant | Purpose |
|---|---|
| `debug` | Install and run a development build named RADE Flex Preview |
| `flexRelease` | Build the non-debuggable RADE Flex APK for separate signing |
| `release` | Original upstream package and signing configuration |

The project keeps the original Kotlin namespace for native library compatibility. The fork uses a separate application ID. For SmartLink builds follow [the configuration guide](flex-smartlink.md). Keep registration settings in local properties or environment variables. No SmartLink account is needed for offline tests or LAN operation.

## Build and verify

```sh
./gradlew :app:testDebugUnitTest :app:assembleFlexRelease
```

The unsigned APK is under `app/build/outputs/apk/flexRelease/`. Sign a copy with [Android SDK apksigner](https://developer.android.com/tools/apksigner) using your own keystore. Keep the private key and password outside the project and back them up securely. Save the signed APK outside the source tree.

For official builds of this fork, compare the downloaded files with `SHA256SUMS.txt` and run the following command from a trusted checkout. Set `ANDROID_HOME` or `APKSIGNER` if the SDK path is unavailable in local properties.

```sh
scripts/verify-flex-apk.sh /path/to/RADE-Flex-1.0.0-arm64.apk
```

The script checks the package, label, non-debuggable flag, v2/v3 signatures, signer count and [public certificate fingerprint](signing/flex-certificate.sha256). It rejects builds signed with other keys. The accompanying source archive includes build instructions, license notices and native dependency sources.
