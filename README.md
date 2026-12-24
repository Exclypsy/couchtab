<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="branding/png/couchtab-logo-on-dark-1200.png">
    <img alt="couchtab" src="branding/png/couchtab-logo-on-light-1200.png" width="420">
  </picture>
</p>

# couchtab

[![Build](https://github.com/Exclypsy/couchtab/actions/workflows/build.yml/badge.svg)](https://github.com/Exclypsy/couchtab/actions/workflows/build.yml)
[![Release](https://img.shields.io/github/v/release/Exclypsy/couchtab?include_prereleases)](https://github.com/Exclypsy/couchtab/releases)
[![License: MPL 2.0](https://img.shields.io/badge/License-MPL_2.0-brightgreen.svg)](LICENSE)

An open-source web browser for **Android TV / Google TV** (built and tested for TCL smart TVs),
controlled entirely with the TV remote — and able to install **Firefox extensions such as
[AdNauseam](https://adnauseam.io/)** and uBlock Origin.

It runs on [GeckoView](https://mozilla.github.io/geckoview/), the engine of Firefox for Android.
This is what makes ad-block extensions possible: Android's built-in WebView (used by most TV
browsers) cannot run extensions, while GeckoView runs signed extensions from
[addons.mozilla.org](https://addons.mozilla.org/android/).

| New tab with bookmarks | Remote-control pointer |
| --- | --- |
| ![Start page](docs/screenshots/start-page.jpg) | ![Pointer on a web page](docs/screenshots/pointer.jpg) |
| **AdNauseam menu in a side panel** | **Extension manager** |
| ![AdNauseam popup](docs/screenshots/adnauseam.jpg) | ![Extensions dialog](docs/screenshots/extensions.jpg) |

## Features

- **Remote-control pointer.** A short press of an arrow moves the pointer one small, exact
  step; holding it glides smoothly and speeds up. This also works with infrared remotes (such
  as TCL's) that report a held key as a stream of short presses. OK clicks; holding OK
  long-presses (link menu) or drags, and never turns into an accidental double-tap zoom.
  Pushing the pointer against a screen edge scrolls whatever is under it.
- **D-pad mode.** For TV-style sites (e.g. `youtube.com/tv`) the arrows can go straight to
  the page instead (toolbar button with the D-pad icon).
- **Extensions.** One-click install of AdNauseam or uBlock Origin, install by URL or add-on
  name, or straight from addons.mozilla.org ("Add to Firefox" works). Enable, disable,
  update, remove, open settings. An extension's toolbar button (e.g. the AdNauseam menu) opens
  its popup in a side panel.
- **Start page with bookmarks.** Every new tab shows bookmark tiles that you move between with
  the arrows. Each tile gets a picture of its page the first time you visit it (also for
  addresses typed by hand that redirect, e.g. `example.com` → `https://www.example.com/`) and is
  refreshed every few days. "+ Add bookmark" adds one by hand, the ★ button saves the current
  page, holding OK on a tile edits, moves or deletes it, and BACK from a page opened there
  returns to the bookmarks.
- **Tabs.** The tabs button opens a row of cards with a picture of each page: OK switches,
  DOWN + OK closes a tab (the overview stays open to close more), and there are *New tab* and
  *Close other tabs* buttons. Tabs are restored on the next start and load only when you open
  them. Links that open new windows on the same site become tabs; BACK closes them again.
- **Pop-up blocker.** Windows that a page opens to *another* site (almost always ads on
  streaming and download sites) are blocked; hold OK on a link to open it in a new tab anyway.
  Can be turned off in Settings.
- **Fast on ad-heavy sites.** Known ad, tracker, cryptominer and fingerprinting domains are
  blocked inside the engine before anything is downloaded (Gecko's Enhanced Tracking
  Protection lists, on by default, *Settings → Fast ad & tracker blocking*). Embedded players
  and CDNs are not on the blocked lists, so videos keep working; if a site still breaks, turn
  blocking off just for it with *Settings → Blocking on <site>*. On a TCL TV this
  made an ad-heavy news site finish loading in about 3–5 s instead of 10–19 s. Started from the
  TV home screen, couchtab shows the bookmarks within about a second and keeps the previous tabs
  in the tab switcher, instead of making you wait while the engine and the ad blocker start.
- **Made for 2 GB TVs.** All sites share one content process, no spare process is kept warm,
  caches and video buffers are smaller, at most two pages stay loaded (the others reload when you open them),
  background tabs are unloaded when Android runs low on memory, and a page that runs out of
  memory twice in a row shows a notice instead of reloading forever. Below 300 MB of free memory,
  and whenever you leave the app, couchtab asks the engine to give back what it can. On devices
  with less than 3 GB of RAM, muted videos (trailers and ads behind a page) wait until you press
  OK on the page; videos with sound still start on their own. Gecko settings live in
  [`CouchtabApp.kt`](app/src/main/java/org/couchtab/CouchtabApp.kt), with notes on what was
  measured on a TCL TV (Gecko's GPU process and full 60 fps are kept for smooth video).
- **Video.** Fullscreen video, DRM (Widevine) playback, remote media keys (play/pause,
  seek), and the screen saver is held off while video plays.
- Web page dialogs (alerts, `<select>` pickers, logins) shown as TV dialogs, desktop/mobile
  site switch, search engine choice, clearing cookies and site data, about:config.
- UI in English and Slovak.

## Remote control

| Key | Action |
| --- | --- |
| Arrows | Move the pointer (hold to speed up). At a screen edge: scroll |
| OK | Click. Hold = long-press (link menu) or drag while moving |
| BACK | Close popup / leave fullscreen / hide the toolbar / go back. Press twice on the first page to exit |
| Hold BACK, MENU, or UP at the top of a page | Show or hide the toolbar (MENU works on TCL too) |
| CH+ / CH− (PAGE UP / DOWN) | Scroll by a screen |
| Play/Pause, FF, REW | Control the playing video |

## Installing AdNauseam

1. Open the toolbar (hold BACK) → puzzle icon **Extensions**.
2. Under *Recommended*, press **Install** next to AdNauseam and confirm the permissions.
3. AdNauseam opens its welcome page. All three switches start **off**: turn on *Hide Ads*,
   *Click Ads* and *Block Malware* with the pointer, then press **LET'S GO**.
   couchtab reminds you of this right after the install.
4. The AdNauseam icon appears in the toolbar; press it to open its menu (ads detected and
   clicked on the current page). Its full settings are under Extensions → AdNauseam →
   **Settings**.

AdNauseam *hides* ads and clicks them in the background rather than blocking every request, so
some ads still load. It also searches all of its filter lists for every ad request, which holds up
the rest of the page. couchtab spares it the hosts that the engine blocks itself, but on slow sites
full of ads choose **STRICT** in its menu for that site: ads are then really blocked (and not
clicked), and in our tests the pages had about half the work to do. uBlock Origin (don't run both
at once) blocks everything the same way on all sites.

Any other signed Firefox extension works the same way ("Install from URL…" accepts an
addons.mozilla.org link, an `.xpi` link or just the add-on name, e.g. `ublock-origin`).

## Installing on the TV

Download the APK from the [latest release](https://github.com/Exclypsy/couchtab/releases) or
build it yourself (see below). Tested on a TCL Smart TV Pro (Google TV, Android 11, 32-bit,
2 GB RAM). **Most TCL Google/Android TVs run a 32-bit
system, so use `app-armeabi-v7a-*.apk`.** If unsure, run
`adb shell getprop ro.product.cpu.abilist` — if `arm64-v8a` is listed first, the arm64 APK
is a bit faster.

1. On the TV: *Settings → System → About → Android TV OS build*, press OK 7× to enable
   developer options, then turn on *USB debugging* / *Network debugging* in *Developer options*.
2. From your computer on the same network:

   ```bash
   adb connect <TV-IP-address>
   adb install -r app/build/outputs/apk/release/app-armeabi-v7a-release.apk
   ```

   **Without a computer link:** copy the APK to the root of a USB stick (exFAT or FAT32),
   install a file manager on the TV from the Play Store (e.g. *X-plore File Manager*), allow it
   under *Settings → Privacy → Security & restrictions → Unknown sources*, then open the APK
   from the stick. Ignore the `._*.apk` files that macOS adds to USB sticks.

The app shows up in the TV launcher as **couchtab**.

## Building

Requirements: JDK 17+ (Android Studio's bundled JDK works) and the Android SDK.

```bash
./gradlew assembleRelease   # APKs in app/build/outputs/apk/release/
./gradlew assembleDebug     # APKs in app/build/outputs/apk/debug/
```

One APK is built per CPU type (`armeabi-v7a`, `arm64-v8a`, `x86_64` for the emulator), about
100 MB each; most of that is the Gecko engine. The release build is signed with the debug key
so it can be sideloaded; set up your own `signingConfig` before publishing it anywhere.

GeckoView is pulled from Mozilla's Maven repository. To update the engine, bump `geckoview` in
[`gradle/libs.versions.toml`](gradle/libs.versions.toml) to a newer
[release](https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/).

## Code layout

| File | What it does |
| --- | --- |
| [`MainActivity.kt`](app/src/main/java/org/couchtab/MainActivity.kt) | Screen, toolbar, remote keys → pointer/touch/scroll events, dialogs |
| [`CursorView.kt`](app/src/main/java/org/couchtab/CursorView.kt) | The pointer: movement, acceleration, edge scrolling, auto-hide |
| [`TabManager.kt`](app/src/main/java/org/couchtab/TabManager.kt) | Tabs (one `GeckoSession` each), navigation and crash recovery |
| [`ExtensionsManager.kt`](app/src/main/java/org/couchtab/ExtensionsManager.kt) | Installing and managing WebExtensions, toolbar actions, popups |
| [`StartPageView.kt`](app/src/main/java/org/couchtab/StartPageView.kt) | New-tab page with bookmark tiles and thumbnails |
| [`PromptHandler.kt`](app/src/main/java/org/couchtab/PromptHandler.kt) | Page dialogs and permission answers |
| [`Prefs.kt`](app/src/main/java/org/couchtab/Prefs.kt) | Settings, bookmarks, saved tabs, address-bar parsing |

## Branding

Logo, colors (Ink `#0F1115`, Paper `#F4F2EE`, Green `#14965A`), usage rules and store graphics
for Google Play, Fire TV, Samsung and LG are in [`branding/`](branding/README.md). The Android TV
icons and banner from there are already in `app/src/main/res`.

## Not done yet

- File downloads (except extension `.xpi` files)
- Voice search, history page, private tabs
- Per-tab badge counts on extension buttons

## Contributing

Bug reports, translations and pull requests are welcome, see [CONTRIBUTING.md](CONTRIBUTING.md).

## License

[Mozilla Public License 2.0](LICENSE), the same license as GeckoView. Extensions you install
keep their own licenses (AdNauseam and uBlock Origin are GPLv3) and are downloaded from
addons.mozilla.org, not bundled with the app.
