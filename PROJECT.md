# AirFiber Phone

Independent Android 9+ SIP preview. The interface uses an original layout with searchable contacts, favorites, call filters and a keypad. It reads Android contacts locally after permission is granted. Device favorites appear automatically, and changes made through this app and its block list are stored locally. The app records its own call history.

## Connect

On the intended Wi-Fi network, open **Settings** and enter an authorized SIP profile for this client. Supply the SIP identity user, SIP domain and password. The registrar, authentication username, outbound proxy, device UUID and trusted TLS certificate can be entered separately when your provisioned profile requires them. Select the actual transport and the DNS mode for your account, then choose **Save & connect**. Leaving the account connected enables incoming calls. Android may ask for access to show calls over the lock screen.

The **Wi-Fi DNS** setting takes DNS addresses from Android's Wi-Fi link. **Custom DNS** accepts numeric DNS server addresses. Both modes apply inside the SIP engine. The app binds its own process to Wi-Fi and refreshes SIP registration when Wi-Fi or the DNS addresses change. TLS validates the server name and certificate chain. Only add a PEM certificate received from a trusted source for your SIP service.

Your SIP profile is encrypted on the device using Android Keystore. Source builds contain no account details.

## Compatibility

Automatic Jio OTP provisioning and credential renewal require a supported interface from the carrier. This preview uses existing authorized account settings. Some Jio device registrations are tied to the original client. Jio may also require AMR/AMR-WB codecs that are unavailable in the pinned public Linphone build. Check the audio codec list in settings after starting SIP.

The build workflow verifies the debug APK signature, runs UI smoke checks on Android 14, and publishes the signed preview with the recorded test result. The emulator checks cover installation, launch, contacts permission, keypad entry and deletion, the offline call guard, and the SIP settings UI. They do not check live Jio registration, two-way audio, AdGuard interoperability, or volume-key and lock-screen behavior on your handset. Android Telecom handles system ringtone-silencing requests from Android 10 onward. Either volume key silences the ringtone when the app's incoming-call screen is visible.

## Build and source

Use JDK 17, Gradle 8.9 and Android SDK 35. Build with `gradle :app:assembleDebug`. Preview APKs are signed with the CI debug key.

The Android application is distributed under GPL-3.0. Its SIP and media engine is the unmodified Linphone SDK 5.4.110 from the official Maven repository. The [corresponding SDK source](https://github.com/BelledonneCommunications/linphone-sdk/tree/5.4.110) includes the build instructions and dependency references.
