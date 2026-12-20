# Autom8

An Android automation app. You build automations from blocks or in Lua, give each one a trigger, and they run in the background on your phone. There is no account and no server: everything stays on the device unless an automation you wrote sends it somewhere.

Built with Kotlin, Jetpack Compose and native Lua 5.4. No root needed.

## Install

Download `autom8.apk` from the [latest release](https://github.com/Unkn0wnAli4n/autom8/releases/latest) and open it on your phone. Android will ask you to allow installs from your browser or file manager the first time.

Needs Android 8 or newer. The APK runs on ARM64 phones and x86_64 emulators.

### Updates

Autom8 keeps itself up to date from this repository's releases.

- It looks twice a day, and when you tap **Settings → Updates**.
- A newer release is downloaded and checked before anything is installed: it must be Autom8, a higher version, and signed with the same key as the copy you have.
- Android asks you to confirm the first update. On Android 12 and newer, later ones install without asking.
- Nothing is installed while an automation is running. The background engine starts again by itself afterwards.
- You can switch **Update automatically** off; you are then told when a new version is out.

The only thing the updater contacts is GitHub.

## What it does

- **Triggers**: time and intervals, location and saved places, Wi-Fi and Bluetooth, battery and charging, notifications and messages, calls, apps opened or used, screen text, NFC tags, QR codes, gestures you draw, calendar events, sunrise and sunset, webhooks, shared text and links, new email, home-screen shortcuts and Quick Settings tiles.
- **Editor**: blocks and Lua are two views of the same automation and you can switch between them at any point. The Lua view has completion, formatting and a coding key bar. **Run** shows live output.
- **Actions**: notifications, sound and volume, settings, launching apps, clipboard, flashlight, alarms, calendar and contacts, SMS and messaging apps, email (IMAP/SMTP with your own account), HTTP requests with stored secrets, speech, overlays and graphics, sensors, VPN.
- **Screen agent**: an automation can drive other apps through the accessibility service. With [Shizuku](https://shizuku.rikka.app/) it can do that on a hidden background screen while you keep using the phone.
- **AI, if you want it**: on-device models (Gemini Nano, downloaded GGUF models) or your own keys for cloud providers. Automations can call a model, and the builder can draft an automation from a description. Nothing uses AI unless you set it up.
- **Worth knowing**: a card on the home screen for things worth knowing that are not worth a notification, such as an automation that keeps failing and why. Your own scripts can add to it with `btw.add(...)`.
- **Backup**: one encrypted file with everything, by hand or weekly into a folder you pick.
- **Share automations**: export one, a group or all of them as an `.autom8` file and import it on another phone. Imports arrive switched off and without access grants.
- **Add-ons**: extra features you install from a file and switch on, like a ring around the camera hole. Each has its own settings and works by itself, and asks for the access it needs when it is switched on. Add-ons are made outside the app with the kit in [`sdk/`](sdk): a text editor and Python are all it takes.
- **Open with Autom8**: tap a downloaded `.autom8` file and Autom8 works out whether it holds automations or an add-on, warns you that it is someone else's code, and asks before adding it.
- **Camera indicator**: triggers for "camera in use" and "camera released", and overlays that can sit on the front camera hole.

The full guide and API reference are inside the app, under **Docs**.

## On a watch

Autom8 has a small companion app for Wear OS watches. With it a watch can run your automations from a list or a tile,
be a trigger (a button you named, put on or taken off, a shake, heart rate, steps, battery) and be somewhere to send
things (`watch.vibrate`, `watch.notify`, `watch.ask`, `watch.speak`, `watch.heartRate`, `watch.tapTime`).

The phone puts it there and keeps it up to date: every release of the phone app carries the watch app that goes with
it. Under Settings → Updates (and Settings → Watch) there is a line for the watch, next to the phone's own update.

- **A watch without Autom8, or with one from before 0.7:** tap the line. Wear OS only lets a phone install an app on a
  watch through the watch's wireless debugging, so you switch that on on the watch (Developer options → Wireless
  debugging), tap *Pair new device* there, and type the six digits into the phone. The phone finds the watch on the
  Wi-Fi, sends the app and installs it. This is needed once.
- **After that:** when the paired watch connects with an older watch app it fetches the new one from the phone and
  installs it by itself. Settings → Watch can switch this off.

The watch app is also attached to each release as `autom8-watch.zip`, for installing with `adb install` from a computer.

## Build from source

Requires JDK 21, Android SDK 37, NDK 29.0.14206865 and CMake 3.31.6. Set `sdk.dir` in `local.properties` or `ANDROID_HOME`.

```sh
./scripts/prepare-native.sh        # fetches llama.cpp, whisper.cpp and the OpenCL headers
./gradlew :app:assembleDebug :app:testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

For a signed release build, copy `keystore.properties.example` to `keystore.properties`, point it at your own key, and run `./gradlew :app:assembleRelease`.

A copy you build yourself is signed with your key, not the release key, so it cannot be updated in place by the official releases (Android refuses a different signature). To stop your build from looking for updates at all, clear `autom8.updateRepo` in `gradle.properties`; to have it follow your own fork, set it to your `owner/name`.

## Permissions

Autom8 declares many permissions because automations can do many things. Each one is asked for only when an automation needs it, and each automation is granted access separately in its settings. **Settings → Permissions** lists them all in one place.

Android's limits still apply: a force-stopped app does not run, and some phones restrict background work unless battery optimisation is switched off for the app.

## More

- [Architecture](docs/ARCHITECTURE.md)
- [SDK conventions](docs/SDK.md)
- [Extensions](docs/EXTENSIONS.md)
- [Third-party notices](THIRD_PARTY_NOTICES.md)

## Licence

Autom8 is licensed under the [PolyForm Shield License 1.0.0](LICENSE). You can read, use, change and share the code for any purpose except making something that competes with Autom8, including free alternatives. Third-party components keep their own licences, listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

The name "Autom8" and its icons aren't covered by the licence: don't use them in a way that suggests your project is Autom8 or is endorsed by it. Changes you send to this repository can be used, changed and relicensed as part of Autom8.
