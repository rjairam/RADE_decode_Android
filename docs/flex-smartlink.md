# SmartLink for RADE Connect

This experimental implementation connects to a radio already registered to your SmartLink account. It requires a compatible FlexRadio application registration. A SmartLink account alone does not give an app a client ID. Local FlexRadio operation works independently of SmartLink.

The [RADE Connect 1.0.1 APK](https://github.com/rjairam/RADE_decode_Android/releases/tag/connect-1.0.1) supports **Use email and password**. An in-place update from RADE Flex 1.0.0 keeps your saved login and paired radio certificates. If you used Preview 10, sign in and pair the radio again in RADE Connect on your trusted LAN. Browser sign-in needs a separate callback-enabled registration. **For receive only, turn off Allow transmit before connecting.**

## Provision the application

The app maintainer should request a public native client from FlexRadio for this application. Confirm that SmartLink accepts ID tokens issued for that client. Ask for these settings.

| Setting | Value |
|---|---|
| Auth0 issuer | `https://frtest.auth0.com/` |
| Application type | Native, public, token endpoint authentication set to None |
| Allowed callback URL | `http://127.0.0.1:42193/callback` |
| Grants | Authorization Code with PKCE S256 and Refresh Token |
| Scopes | `openid profile email offline_access` |
| ID token | RS256, audience set to this application's client ID |

Enter the issued public client ID in the SmartLink panel, or supply it at build time through `RADE_SMARTLINK_CLIENT_ID` or `smartlink.clientId` in the untracked `local.properties` file. Client IDs compiled into an APK are readable. Never supply a client secret, a radio owner's credentials, or another application's registration as the client ID.

The standard sign-in opens the system browser. When the browser asks you to return to RADE Connect, switch back to the app to finish signing in. The app listens only on the phone's IPv4 loopback interface for up to three minutes and checks the callback path, host and random state. It exchanges the code using PKCE and checks the ID token's issuer, audience, expiry and nonce. Token responses come directly from the HTTPS token endpoint with redirects disabled, as described in [OpenID Connect Core §3.1.3.7](https://openid.net/specs/openid-connect-core-1_0.html#IDTokenValidation). The SmartLink broker receives the ID token for validation.

### Optional trusted-client login

Only enable direct email and password sign-in for a trusted build explicitly authorized by FlexRadio to use Auth0's password-realm grant with the `Username-Password-Authentication` connection. [Auth0 restricts this flow to highly trusted applications](https://auth0.com/docs/get-started/authentication-and-authorization-flow/resource-owner-password-flow/call-your-api-using-resource-owner-password-flow). Leave it disabled in third-party builds.

An authorized maintainer can opt in with `RADE_SMARTLINK_PASSWORD_REALM=true` or `smartlink.passwordRealm=true` in `local.properties`, alongside the build-time client ID. This option sends the entered credentials directly to the same Auth0 HTTPS token endpoint. Use browser sign-in for social accounts or MFA. The app does not save passwords.

In builds with direct sign-in enabled, the bundled client ID is used only for email and password sign-in. To use the browser, switch off **Use email and password** and enter a public client ID with the exact RADE Connect callback registered. An HTTP 403 callback mismatch requires a registration change by the application maintainer. Changing your account password will not resolve that mismatch.

### Choosing a saved password

With **Use email and password** on, tap **Use saved password**. On Android 14 and later, RADE Connect opens Android’s Credential Manager. If Google Password Manager is your selected provider, it can offer matching logins. The provider controls which accounts are available. A password saved for a website or another app may require a manual selection through the keyboard or Autofill. RADE Connect does not claim an association with FlexRadio’s website.

On Android 8–13, or if the system picker cannot offer a matching login, the button requests Android Autofill. You can also tap either field to see suggestions. If nothing appears, check the preferred Autofill service in Android settings.

Choosing a login fills the form. Tap the eye to show or hide the password, then tap **Sign in** to submit. The password is hidden at first, after choosing a login and when leaving the app. RADE Connect clears the form on submission. **Remember login on this device** is a separate option for keeping a SmartLink session.

### Remembering a login

With **Remember login on this device**, the app saves only an encrypted refresh token for the configured client. The AES-GCM key is held in Android Keystore. The encrypted file is in the app's no-backup directory. Remembered sign-ins require the refresh token grant. **Sign out and forget login** clears this local grant and its key. Browser cookies and the radio's SmartLink account registration remain unchanged.

## Prepare the radio and pair its certificate

1. Register the radio using SmartSDR or Maestro. Follow [FlexRadio's SmartLink setup](https://helpdesk.flexradio.com/hc/en-us/articles/27808005218203-How-to-Set-Up-SmartLink). Confirm both TCP and UDP pass **in the same group**, either manually forwarded ports or UPnP ports. The app requires an IPv4 endpoint and does not implement hole punching.
2. On the radio's trusted private LAN, sign in, select its serial number, enter its private IPv4 address and tap **Read LAN certificate**. RADE Connect first asks the SmartLink broker to prepare the selected radio. It reads the local certificate on TCP 4994 and stops the handshake without sending any radio commands. Some radios accept the handshake only after broker authorization. A new authorization is requested when you connect.
3. Confirm the address and radio identity before accepting the fingerprint. For an independent check, substitute the radio's LAN IP below and run the command on a trusted computer connected to the radio's network.

   ```sh
   openssl s_client -connect RADIO_LAN_IP:4994 </dev/null 2>/dev/null | openssl x509 -noout -fingerprint -sha256
   ```

   Enter the 64 hexadecimal characters if pairing manually. Colons and spaces are allowed. If the fingerprint changes, verify it locally before replacing it. A fingerprint learned solely from the remote connection cannot establish the radio's identity.
4. Test the remote connection from a different network. For a receive-only test, switch **Allow transmit** off in SmartLink before connecting. This setting defaults to on and is remembered separately for LAN and SmartLink. Check the selected slice and DAX channel, then confirm received audio before considering transmit.

## Transport and verification

Preview 10 verified direct sign-in, radio discovery, remembered login, certificate pairing and DAX reception on one physical radio.

The client authenticates the broker at `smartlink.flexradio.com:443` using Android's trusted certificate authorities and hostname verification. It requests a fresh radio list, selects the requested serial and waits for the matching connection handle. The radio control channel uses TLS pinned to the paired certificate. The first radio command validates the WAN handle. DAX uses a separate UDP stream with client registration and keepalive messages. TLS protection on the control connection does not extend to that UDP stream.

See the [SmartLink API Guide](https://www.dxlabsuite.com/commander/SmartLink%20API%20Guide.pdf) for the broker and radio commands and [Auth0's PKCE guide](https://auth0.com/docs/get-started/authentication-and-authorization-flow/authorization-code-flow-with-pkce) for modern browser sign-in.

Run `./gradlew :app:testDebugUnitTest --tests '*SmartLinkTest'` for offline coverage of callback checks, broker parsing, endpoint selection, pinning and encrypted token records. These tests do not validate a live client registration, Android Keystore behavior on a device, firmware compatibility or over-the-air operation.
