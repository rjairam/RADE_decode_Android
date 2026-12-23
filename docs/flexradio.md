# FlexRadio setup for RADE Connect

This fork adds a native SmartSDR network client for FreeDV RADE. It targets FLEX-6000 and FLEX-8000 radios running SmartSDR v3 or later. [Download RADE Connect 1.0.1](https://github.com/rjairam/RADE_decode_Android/releases/tag/connect-1.0.1) for ARM64 Android devices.

In a live receive-only test, Preview 10 used a remembered SmartLink login, matched the locally verified radio certificate, opened its own slice at the saved frequency and received 725,120 DAX samples over 30 seconds. A previous LAN test over a VPN confirmed standalone tuning to 14.236 MHz in DIGU. These checks covered one radio. Transmission, RF power changes and interoperability across firmware versions still need live testing.

## First connection on the LAN

1. Install [`RADE-Connect-1.0.1-arm64.apk`](https://github.com/rjairam/RADE_decode_Android/releases/download/connect-1.0.1/RADE-Connect-1.0.1-arm64.apk) on a 64-bit ARM device running Android 8 or later. RADE Connect updates RADE Flex 1.0.0 in place with the same package (`io.github.rjairam.radeflex`) and signing key. Preview 10 and the upstream app have separate settings and SmartLink data.
2. Stop any active receiver. Choose **Rig → FlexRadio → Local network**. Tap **Discover radios** on the radio’s own LAN, or enter its address manually. Discovery listens for UDP broadcasts on 4992. SmartSDR control normally uses TCP 4992. Use the local option only on a trusted LAN or VPN.
3. Pick a DAX RX channel from 1 to 8. Leave **Slice ID** blank for an independent station. The app requests a GUI slot, uses a slice restored to its own station or creates one, and tunes it to the last saved dial frequency (14.236 MHz by default). You can set that frequency before connecting. Use an unused DAX channel.
4. To follow an existing SmartSDR station instead, enter its **numeric slice ID** (0–7) and match its existing DAX RX channel. The numeric ID may differ from the displayed letter. This mode binds to that station. Tuning from RADE Connect changes that slice for both clients.
5. For a receive-only first test, switch **Allow transmit** off before tapping **Connect**. Wait for **DAX audio received**. On the Receiver tab, tap **Start**. The analog monitor plays the raw slice audio. The normal receiver decodes RADE. FreeDV Reporter follows the slice frequency when enabled.
6. On the Rig tab, enter a frequency in kHz and tap **Set**. For 14.236 MHz, enter `14236`. The app asks the radio for a fresh slice report after tuning, then saves the confirmed frequency. Confirm the filter on the radio.
7. You can also tap any station with a valid frequency in **Stations**. This uses the same tuning and sideband controls as **Set**. The dial above the list and check marks on matching rows follow the radio’s reported frequency. Attaching to an existing slice means a tap will also retune that slice in SmartSDR.

## Receiver controls

**Receiver** shows the connected FlexRadio slice’s actual frequency in MHz and its current mode. Tap the frequency, enter kHz and check the MHz preview before tapping **SET**. For example, `14236.125` tunes to 14.236125 MHz. You can enter up to three decimal places in kHz. **Cancel** discards the edit. **OFFSET** shows the decoder’s frequency offset in Hz.

Tap the current mode to choose **DIGL**, **DIGU** or **Auto**. The menu check mark shows the tuning preference. The main display follows the radio’s confirmed mode and frequency, including changes from another client. Both controls work before **Start** and while listening, including with **Allow transmit** off. When attached to another station, these changes affect its shared slice.

## Sideband selection

The same sideband choices are available under **Rig → Mode**. The highlighted button shows the radio’s reported mode. Manual selection applies to **Receiver**, **Rig** and **Stations** until you tap **Auto**, change RADE versions or disconnect.

**Auto** selects DIGU on every band for RADE V2. With RADE V1 it selects DIGL below 10 MHz and DIGU at or above 10 MHz. On a standalone station, changing the RADE version applies the new default immediately. An attached station keeps the other client’s mode until you explicitly select a mode or tune. Those actions affect both clients. Mode controls pause during transmit and tuning.

DAX streams pass directly between Android and the radio. You do not need a Windows DAX driver, virtual cable, CAT bridge or microphone coupling. This implementation handles bidirectional DAX **audio**. It does not implement DAX IQ or the full SmartSDR panadapter.

## Transmit meters

With FlexRadio TX enabled, the transmit screen shows **FWD POWER** in watts and **SWR** as a ratio. The power bar starts at 100 W full scale and steps up for higher readings until the end of the transmission. The SWR bar ends at 3+ and the number continues above that. Stations and Map show compact readings above PTT.

The app discovers the radio’s own transmitter meters by name using the [SmartSDR metering protocol](https://github.com/flexradio/smartsdr-api-docs/wiki/Metering-Protocol). It keeps the RF drive setting, external amplifier meters and microphone level separate. It reads the [meter values](https://community.flexradio.com/discussion/6655792/metering-class-packet/p2) from VITA packets on the existing UDP connection. New readings appear only after this station has confirmed PTT. A dash replaces a reading after one second without updates. The app also suppresses SWR when the forward meter reports too little power to display.

Preview 5 verification covered meter discovery and UDP headers on a physical radio without transmitting. Automated tests used synthetic RF values for the conversion, display and PTT checks. Live output readings still need comparison against the radio during an actual transmission.

## RF power

With **Allow transmit** on, connect and look for **RF POWER** below **SNR** and **OFFSET** on the receive screen. You can set power here before tapping **Start** or while listening, including in power-save mode. The same control appears below **Rig → Mode** and under the transmit meters.

Drag to preview a level, then release to send one change. Tap **−** or **+** for a single percentage point. The slider follows the radio’s current [RF power setting](https://github.com/flexradio/smartsdr-api-docs/wiki/TCPIP-transmit#set) and maximum. **FWD POWER** shows measured output in watts. The RF slider leaves tune power and microphone gain alone.

Connecting and tuning never send a power setting. The radio may recall a different level with a band change. Check the indicated value before PTT. The control requires a valid DAX transmit path and permission from the radio to adjust power. It locks during tuning, while the radio is busy with another transmission, and while a change is pending. During an over, only a transmission started and confirmed by this app permits adjustments. If the radio accepts a change but the new level cannot be verified, new PTT requests are blocked until a successful adjustment or a reconnect.

Preview 6 verification used read-only status reports on a physical radio. Power changes and PTT were tested against a simulated radio.

## Transmit checks

**Allow transmit** defaults to on for both Local network and SmartLink. RADE Connect remembers your choice separately for each connection type across disconnects and restarts. To change it, disconnect, set the switch and reconnect. Receive-only mode never requests a TX stream.

With transmission enabled, connecting can select the TX slice and claim DAX TX from another client. Connecting alone does not key the radio. On an attached station, select the correct TX slice and enable DAX TX in SmartSDR first. Verify your station configuration before switching clients.

Start with a dummy load and low drive. Confirm the permitted frequency, antenna path, digital passband, radio TX timeout and local ability to unkey. Check that the correct slice transmits, audio reaches the radio, the callsign frame completes, and releasing PTT returns it to receive. Try a normal release and a disconnect. Stop testing if any state disagrees. Never rely solely on a network command to unkey a transmitter after a link failure.

The app requires recent DAX RX traffic and radio readiness before requesting PTT. It waits for the matching interlock and TX stream before sending audio. Loss of the selected slice, ownership or transmit stream closes the connection. The app also closes the session after three minutes of continuous transmission. If DAX audio stops arriving while receiving, tuning remains available, and the app blocks new transmit requests until audio returns. Check the DAX assignment and UDP routing if **Waiting for DAX audio** persists. Reconnect manually after a control link drop. Check the radio directly if a release cannot be confirmed.

## SmartLink

See [SmartLink setup and credentials](flex-smartlink.md). Pair the radio certificate on a trusted LAN before leaving home. Select **Rig → FlexRadio → SmartLink**, sign in, select a registered radio and confirm the certificate fingerprint. A complete TCP/UDP forwarding or UPnP pair is required. There is no NAT hole punching in this version. SmartLink login and control use TLS. DAX audio uses separate, unencrypted UDP. Credentials stay out of version control. Only the public OAuth identifier can appear in a configured APK.

## Build and verify

Use JDK 21, Android SDK 35 and CMake 3.22.1. The Gradle wrapper resolves the NDK and the native build fetches Oboe. Put your SDK path in `local.properties` or set `ANDROID_HOME`. No SmartLink credentials are required to build, test or use LAN mode.

```sh
git clone --branch connect-1.0.1 https://github.com/rjairam/RADE_decode_Android.git
cd RADE_decode_Android
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

For the non-debug APK, see the [release and signature guide](flex-release.md). The RADE Connect Preview development APK is `app/build/outputs/apk/debug/app-debug.apk`. For Android instrumentation tests use a dedicated ARM64 emulator and run `./gradlew :app:connectedDebugAndroidTest`. The separate host Hamlib tests need the [patched daemon](../tools/hamlib/README.md). Never commit local properties, app data, signing keys or build outputs.

The protocol tests use synthetic control replies and local TCP/UDP sockets. They cover radio discovery, slice binding, stream ownership, interlock changes, SmartLink registration and endpoint selection, certificate checks, both IF and Extended Data DAX packets, tuning without an automatic frequency report, silent DAX streams and cleanup on failure. Android tests exercise the 24 kHz native receiver, Keystore storage and UI state without a real account.

## Source and licenses

The FlexRadio integration was written for this fork using the [SmartSDR API](https://github.com/flexradio/smartsdr-api-docs/wiki), [stream commands](https://github.com/flexradio/smartsdr-api-docs/wiki/TCPIP-stream), the [SmartLink API Guide](https://www.dxlabsuite.com/commander/SmartLink%20API%20Guide.pdf) and public interoperability references including [nDAX](https://github.com/kc2g-flex-tools/nDAX) and [AetherSDR](https://github.com/aethersdr/AetherSDR). No proprietary SDK or private app source is bundled. FlexRadio and SmartLink are names of their respective owner. This is an independent project.

Changes on 2026-12-22 add the radio transports, Android controls and tests, a separate debug package, and Android platform location providers for Maidenhead lookup in place of the Google Play Services location dependency. Existing third-party notices and attribution remain in the tree. The app source and new integration use [LGPL 2.1](../LICENSE). The combined APK includes [WDSP PureSignal](licenses/WDSP-NOTICE.md) and is distributed under [GPL 2.0 or later](../app/src/main/assets/licenses/GPL-2.0-or-later.txt). The APK includes license text under `assets/licenses/`. Distribute the corresponding source, notices and build instructions with any binary release.
