# couchtab – balík ikon a loga

Logo: koncept C („kódová obrazovka“). Zátvorky `< >` tvoria obrazovku, zelená lomka robí z nich `</>` a čiara pod nimi je stojan televízora.
Náhľad celého balíka: `preview.png`.

## Farby

| Názov | HEX | Použitie |
|---|---|---|
| Ink | `#0F1115` | pozadie ikon a bannerov, text na svetlom pozadí |
| Paper | `#F4F2EE` | značka a text na tmavom pozadí |
| Green | `#14965A` | lomka (akcent), nikdy nie na text |

Písmo wordmarku: **JetBrains Mono Bold** s prestrkaním −0,06 em (licencia SIL OFL 1.1). Vo všetkých súboroch je text prevedený na krivky, takže písmo nemusíš inštalovať.

## Štruktúra

```
svg/            vektorové mastre: značka, horizontálne a stohované logo, mono verzie, app ikona 1024
png/            logo a značka v PNG s priehľadným pozadím (na web, README, prezentácie)
android-tv/     priamo do app/src/main/res (Android TV + Google TV)
google-play/    grafika do Play Console
fire-tv/        grafika do Amazon Appstore
samsung-tizen/  grafika do Samsung TV Seller Office + ikona do config.xml
lg-webos/       ikony do appinfo.json + ikona pre LG Seller Lounge
web/            favicony a PWA manifest
source/         skript, ktorým sa celý balík generuje
```

## Kam čo patrí

### Android TV / Google TV
Skopíruj obsah `android-tv/res/` do `app/src/main/res/` a v `AndroidManifest.xml` nastav:

```xml
<application
    android:icon="@mipmap/ic_launcher"
    android:banner="@mipmap/ic_banner" ... >
```

- `mipmap-anydpi-v26/ic_launcher.xml`: adaptívna ikona pre Android 8+. Popredie je vektor (`drawable/ic_launcher_foreground.xml`), pozadie farba `ic_launcher_background`. Značka je celá vo vnútri bezpečnej zóny 66 dp.
- `mipmap-*/ic_launcher.png`: 80 / 120 / 160 / 240 / 320 px pre staršie systémy.
- `mipmap-*/ic_banner.png`: banner 16:9, 160×90 až 640×360 px. Obsahuje názov aplikácie, ako to vyžaduje Google.
- `adaptive-layers/`: tie isté vrstvy ako PNG 432×432 (108 dp @ xxxhdpi), ak ich potrebuješ v grafickom nástroji.
- `android:roundIcon` nie je potrebný, Google ho pri TV označuje ako zastaraný.

### Google Play Console
- `icon-512.png`: ikona aplikácie (32-bit PNG).
- `tv-banner-1280x720.png`: TV banner v záznamu obchodu.

### Amazon Fire TV (Appstore)
- `app-icon-1280x720.png`: hlavná ikona v rozhraní Fire TV (PNG bez priehľadnosti, grafika až po okraj).
- `icon-512.png`, `icon-114.png`: ikony pre tablety a web Appstore.
- `background-1920x1080.jpg`: pozadie záznamu v obchode.

### Samsung Tizen (TV Seller Office)
- `icon-512x423.png`: povinná ikona (limit 300 kB, táto má ~11 kB).
- `logo-1920x1080.png` (priehľadné) + `background-1920x1080.png`: dvojica pre ikonu 1920×1080. Seller Office z nich poskladá finálnu kompozíciu.
- `icon-512.png` / `icon-117.png`: ikona v balíku aplikácie (`config.xml`), 117 px sa zobrazuje pri testovaní.

### LG webOS
- `icon_80x80.png` → `"icon"`, `largeIcon_130x130.png` → `"largeIcon"` v `appinfo.json` (vzor v `appinfo-snippet.json`).
- `icon_400x400.png`: LG Seller Lounge prijíma ikony od 400×400 px.
- `splash_1920x1080.png`: voliteľná úvodná obrazovka.

### Web / PWA
Súbory z `web/` daj do koreňa webu a do `<head>` vlož obsah `head-snippet.html`.
`favicon.ico` obsahuje 16, 32 a 48 px. Verzia 16 px je zjednodušená (bez stojana a s hrubšími čiarami), aby bola čitateľná.

## Pravidlá použitia

- **Ochranná zóna:** okolo loga nechaj voľné miesto aspoň vo výške značky × 0,5.
- **Minimálna veľkosť:** horizontálne logo 120 px na šírku, samotná značka 24 px (menšie veľkosti len so zjednodušenou verziou z faviconu).
- Na tmavom pozadí použi verziu `on-dark`, na svetlom `on-light`. Na fotke alebo farebnom pozadí použi mono bielu alebo čiernu.
- Nemeň farbu lomky, nepreklápaj ani nedeformuj značku a nepridávaj tiene ani prechody.

## Úpravy a pregenerovanie

`source/build.py` vygeneruje celý balík nanovo, napríklad po zmene farby alebo názvu:

```bash
pip install fonttools pillow        # + rsvg-convert (balík librsvg2-bin)
python3 source/build.py <cesta>/jetbrains-mono-latin-700-normal.woff ./couchtab-icons
```

Písmo nájdeš v npm balíku `@fontsource/jetbrains-mono` (priečinok `files/`).
