# Control TV (Samsung)

![Portada](design/cover_wide.png)

App Android que controla un Samsung Smart TV (Tizen) por WiFi, con accesos directos a Netflix, YouTube, Spotify, Disney+ y HBO Max.

- Sin dependencias externas (solo APIs de Android).
- El APK se compila en GitHub Actions: pestaña Actions → "Build APK", o en Releases.
- La primera vez, el TV pide permiso: elige Permitir.

## iOS
El proyecto de iOS está en `ios/` (SwiftUI). El workflow "Build iOS IPA" genera un `.ipa` sin firmar en Releases.
Instálalo con AltStore, SideStore o Sideloadly (con tu Apple ID) o firmándolo con una cuenta de Apple Developer.
