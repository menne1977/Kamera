# DTM Sternenkamera

Abgestimmt auf das **Motorola Edge 60** (50 MP Haupt + 50 MP Ultraweitwinkel/Makro + 10 MP 3×-Tele, 20:9-Display, 12 GB RAM).

Android-Kamera-App mit voller manueller Steuerung (Camera2) für Sterne, Langzeitbelichtung und Fotos tagsüber.

## Modi
- **PORTRÄT** – Person wird erkannt (ML Kit), Hintergrund weichgezeichnet, Stärke 1–10
- **LANDSCHAFT** – HDR aus 3 Belichtungen (−2 / 0 / +2 EV), Exposure Fusion
- **MAKRO** – wählt automatisch die Kamera mit der kürzesten Naheinstellung, Makro-AF, Fokus-Peaking
- **360°** – Panorama 360° oder 180°, Führung über Lagesensor, automatische Auslösung, Zusammenrechnen auf dem Handy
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

Doppeltipp auf das Bild = Fokus auf Unendlich · Tippen = Fokus/Belichtung · lange drücken = AE/AWB-Sperre · 2 Finger = Zoom

Profi-Hilfen: Fokus-Peaking, Zebra, Histogramm, Wasserwaage, Vollbild-Vorschau, Format 4:3 / 16:9.

Bilder: Galerie → `Pictures/DTM Sternenkamera`

## Edge-60-Ausbau (v3.0)
- Objektiv-Knöpfe .5× / 1× / 2× / 3× / 6× (Ultraweitwinkel, Haupt, Tele)
- 50-MP-Modus (Maximum-Resolution-Sensor), sonst 12,5 MP mit Pixel-Binning
- Formate 4:3, 16:9, 20:9 (Display), 1:1 – Zuschnitt-Rahmen in der Vorschau, Vollbild-Vorschau ab Werk
- 14 Filter live in der Vorschau, Kontrast / Sättigung / Helligkeit / Wärme, Vignette, Filmkorn
- Serienbild (3–30), Auslösegeräusch, Lautstärketasten als Zoom, GPS in EXIF
- Raster: Drittel, Goldener Schnitt, Quadrate, Diagonale · Schärfung aus/normal/hoch · Hotpixel-Korrektur bei Nacht

## Build
GitHub Actions baut bei jedem Push die APK → Actions → letzter Lauf → Artefakt **DTM-Sternenkamera**.
