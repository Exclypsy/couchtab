# Contributing to couchtab

Thanks for helping! Bug reports, ideas and pull requests are all welcome.

## Reporting a bug

Open an issue with:

- your TV model and Android version (*Settings → System → About*),
- what you did with the remote, what you expected and what happened,
- the web address, if the problem happens on a specific site.

## Building

You need JDK 17+ (Android Studio's bundled JDK works) and the Android SDK.

```bash
./gradlew assembleDebug
```

APKs are written to `app/build/outputs/apk/debug/`, one per CPU type. Install the one that
matches your device, for example over the network:

```bash
adb connect <TV-IP-address>
adb install -r app/build/outputs/apk/debug/app-armeabi-v7a-debug.apk
```

No TV at hand? Create an emulator with the *TV (1080p)* hardware profile in Android Studio's
Device Manager and use the `x86_64` or `arm64-v8a` APK.

## Pull requests

- Keep each pull request focused on one change and describe how you tested it on a TV or emulator.
- Everything must work with only a remote: arrows, OK and BACK. Check that focus is always
  visible and that no screen traps the user.
- Kotlin code follows the official Kotlin style (`kotlin.code.style=official`).
- New user-facing text goes into `app/src/main/res/values/strings.xml`, with the Slovak
  translation in `values-sk/strings.xml` if you can.

## Translations

Copy `app/src/main/res/values/strings.xml` to `values-<language code>/strings.xml`
(for example `values-cs`), translate the texts and open a pull request.

## Branding

Logos and colors are in [`branding/`](branding/README.md); please follow its usage rules.

## License

By contributing you agree that your contribution is licensed under the
[Mozilla Public License 2.0](LICENSE), like the rest of the project.
