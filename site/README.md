# NeronOS website

Open [index.html](index.html) directly or run `python -m http.server 8080 --bind 127.0.0.1 --directory site` from the repository root. No package install, API key or device connection is needed. The interactive command examples use sample data and never request microphone or device access.

The page follows English or Russian browser preferences. Its language switch shares the `neronos-language-v1` preference with the [device catalog](https://os.neron.one/devices/) on the same origin. The catalog is maintained and deployed separately.

The seven message examples include a Hands shopping routine and a Neron Studio scoreboard. Check that the reply follows the selected message on mobile, that both score buttons work independently, and that reset clears both scores. The scoreboard runs only in the page; the demo does not place orders, build APKs or install apps.

## Static release

Serve the following files at the root of `https://os.neron.one/`:

- `index.html`, `site.css`, `site.js`, `install.md`, `devices.json`, `dragon.webp`, `hero.webp`, `print.webp`
- `cover.png`, `favicon.ico`, `apple-touch-icon.png`
- `breakfast.webp`, `pizza.webp`, `vpn.webp`
- `battery-three-quarters.svg`, `telegram.svg`, `mug-hot.svg`, `clapperboard.svg`, `wifi.svg`, `pizza-slice.svg`, `table-tennis-paddle-ball.svg`
- `github.svg`, `play.svg`, `google-play.svg`, `android.svg`, `fontawesome-LICENSE.txt`
- `onest-latin.woff2`, `onest-cyrillic.woff2`, `onest-LICENSE.txt`
- `unbounded-latin.woff2`, `unbounded-LICENSE.txt`

Serve `/install.md` as UTF-8 Markdown and `/devices.json` as JSON, not HTML fallbacks. The latter is a public availability index, not an OTA trust source. Rebuild the separate catalog from the same index before deployment. Check `/?device=husky#devices` and `/?device=shiba#devices` over HTTP. The copy button never sends a message or accesses USB; users paste into their preferred assistant.

Stage the signed Neron-Android portable release separately as `neron-android-2.15.2.apk` next to `index.html`. APKs are not included in Git or the source export. Check the package (`com.f2p.neron`), signature, version, size and minimum Android version before distributing it. Never substitute a debug APK or NeronOS firmware client. The Google Play link and APK are independent distribution channels.

Do not serve the repository root. Preserve `/devices` and `/devices/`. Ensure the host routes every listed asset, including the scenario images, icons and APK, to the home page service. Verify the downloaded APK matches the signed file by SHA-256. Check both languages, narrow and wide layouts, keyboard navigation, and all seven replies. After the [source repository](https://github.com/skynes/neronos-mobile) is public, check anonymous access and update the pre-release wording in both languages. Source availability does not imply that a flashable image is available.

## Artwork, icons and type

The Open Graph and X cards share [cover.png](cover.png). To regenerate it, open [cover.html](cover.html) locally in Chromium at 1200 × 630 CSS pixels, wait for the fonts and image, and capture the viewport as PNG at device scale 1. The template is source only; do not deploy it. The browser and touch icons use the same yellow dragon artwork. When replacing `dragon.webp`, refresh its version query in `index.html`.

The hero (`hero.webp`) uses the same [dragon print](print.webp) as the social cover, with slightly stronger fine lines for smaller screens. The print and favicon are adaptations of the [NeronOS dragon](../NeronOS-Source/app/src/neronos/res/drawable-nodpi/neron_dragon.webp). See the [project licensing notes](../README.md#contributing-and-licensing) before reusing artwork.

The food and VPN photos are local 1280 × 640 WebP crops of [Unsplash](https://unsplash.com/license) photographs:

- `breakfast.webp`: [Banana and blueberry pancakes by nikldn](https://unsplash.com/photos/qp7WA8AV2x0).
- `pizza.webp`: [Pepperoni and olive pizza by Carissa Gan](https://unsplash.com/photos/_0JpjeqtSyg).
- `vpn.webp`: [Earth at night with city lights by NASA](https://unsplash.com/photos/Q1p7bh3SHj8).

Use the original library files for icons and brand marks, not hand-drawn paths or character substitutes. The local files come from these npm packages:

- `@fortawesome/fontawesome-free@6.7.2`: all SVG files listed above, unchanged. GitHub, Google Play, Android and Telegram are from `svgs/brands/`; the rest are from `svgs/solid/`. [Font Awesome Free license](fontawesome-LICENSE.txt), CC BY 4.0 for icons.
- `@fontsource-variable/onest@6.0.0`: Latin and Cyrillic variable fonts, normal weight axis. [Onest license](onest-LICENSE.txt).
- `@fontsource-variable/unbounded@6.0.0`: Latin variable font, normal weight axis. [Unbounded license](unbounded-LICENSE.txt).
