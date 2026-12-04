# DTM Sternenkamera

Android-Kamera-App mit voller manueller Steuerung (Camera2) für Sterne, Langzeitbelichtung und Fotos tagsüber.

## Modi
- **AUTO** – Automatik mit Belichtungskorrektur (EV)
- **MANUELL** – ISO, Verschlusszeit, Fokus, Weißabgleich von Hand
- **STERNE** – Fokus ∞, hohe ISO, lange Belichtung; mehrere Bilder werden gemittelt (weniger Rauschen)
- **STERNSPUREN** – viele Bilder werden aufgehellt übereinandergelegt (Sternspuren, Lichtspuren)
- **LANGZEIT** – tagsüber wie ein ND-Filter: viele Bilder gemittelt (Wasser weich, Leute verschwinden)
- **INTERVALL** – Zeitraffer-Einzelbilder in festem Abstand
- **VIDEO** – bis 4K, 24/25/30/60 fps, Belichtung Auto oder Manuell (ISO/Zeit), Fokus, Weißabgleich, Zoom, Ton, Stabilisierung, H.264 oder HEVC

## Einstellungen
ISO · Verschlusszeit (bis zum Maximum der Kamera) · Fokus manuell/∞/AF · Weißabgleich (Presets + 2000–10000 K) ·
EV · Bilderanzahl (bis 120) · Intervall · Selbstauslöser · Zoom · RAW (DNG) · volle Auflösung · Rauschunterdrückung ·
JPEG-Qualität · Raster mit Mittelkreuz · Rotlicht-Nachtmodus · Taschenlampe · Lautstärketaste als Auslöser · Kamera-/Objektivwahl

Doppeltipp auf das Bild = Fokus auf Unendlich.

Bilder: Galerie → `Pictures/DTM Sternenkamera`

## Build
GitHub Actions baut bei jedem Push die APK → Actions → letzter Lauf → Artefakt **DTM-Sternenkamera**.
