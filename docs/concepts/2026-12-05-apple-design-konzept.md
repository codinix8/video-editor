# Konzept: BabaCut 2.0 Look & Feel nach den Apple-Design-Vorgaben

Stand 2026-12-05, **nur Konzept – keine Datei unter `app/` wurde geändert.** Grundlage: die im Hub gepinnten
Design-Skills (`codinix8/ai-nation`, `spec/skills/emilkowalski/`: `apple-design`, `mobile-native`, `ui-cheatsheet`),
der [Design-Audit 2026-11](../design/DESIGN-AUDIT-2026-11.md) und das [Polish-Konzept 1.1.6](2026-11-13-design-polish-1-1-6.md).
Dieses Konzept ist die **Obermenge**: Es übernimmt die fünf Polish-Punkte und geht einen Schritt weiter zum
durchgängigen Erscheinungsbild. Status: wartet auf die Entscheidung des Owners.

![Übersicht](assets/2026-12-05-apple-design/uebersicht.png)

Vorher/Nachher: [vergleich.png](assets/2026-12-05-apple-design/vergleich.png)

## Kurz für den Owner

BabaCut funktioniert; es sieht aber noch nach "Werkzeugkasten" aus: graue Scheiben auf dem Video, flache
Statuszeile, nichts reagiert auf den Finger, Sheets sind undurchsichtige Platten. Apples Regeln drehen das um:
**Das Video ist die Bühne, die Bedienung ist Glas darüber.** Alles, was man anfasst, antwortet sofort, bewegt sich
mit Federphysik und lässt sich jederzeit unterbrechen. Nichts an der Funktion ändert sich – nur, wie sicher, schnell
und wertig sich die App anfühlt. Deine Entscheidungen bleiben: dunkel, Hochformat, TikTok-Sheets, Kronen, Baba
Regenbogen, Layout nicht gespiegelt.

## Die acht Änderungen

| # | Änderung | Apple-Regel | Aufwand | Risiko |
|---|----------|-------------|---------|--------|
| 1 | **Glas statt grauer Scheiben.** Werkzeugleiste, Pillen, Sheets und Review-Leiste als durchscheinendes Material (Blur + dunkle Tönung + feine helle Kante). Oben und unten ein weicher Verlauf, damit Uhrzeit, Status und Knöpfe auf hellem Video lesbar bleiben. | §12 Materials & depth, Vibrancy, Scroll-edge statt harter Kante | M | niedrig |
| 2 | **Werkzeugleiste in drei Gruppen mit Beschriftung.** Kamera (Wechseln, Auflösung, Filter) · Inhalt (Bild, Video, Text, Kachel, Mosaik) · Ton (Mikrofon, Kopfhörer). Jede Taste 44 pt, Label darunter, Pro-Tasten mit Krone und halber Deckkraft, aktive Tasten weiß gefüllt. Keine Scroll-Leiste mehr: alles passt auf 390×844. | §16 Grouping & mapping, Direct labels, Simplicity | M | niedrig |
| 3 | **Aufnahmeknopf wie eine Kamera.** Weißer Ring, roter Kern; beim Aufnehmen wird der Kern zum Quadrat; der 5-Minuten-Fortschritt läuft als **Ring um den Knopf** (grün → orange → rot). Die Statuszeile oben zeigt nur noch Zeit, Segmentzahl und Restzeit; die Segmentgrenzen liegen als feine Linie unter der Statusleiste. | §16 Familiarity (Kamera-Metapher), Feedback "status" | S–M | niedrig |
| 4 | **Sofortige Reaktion und Federphysik.** Jede Taste skaliert beim Antippen auf 0,97 (touch-down, nicht touch-up); Sheets öffnen und schließen mit Spring (damping 0,8 / response 0,3) und folgen dem Finger – ein halb geschlossenes Sheet lässt sich wieder greifen. Overlays beim Loslassen mit Geschwindigkeitsübergabe und Rubber-Band am Rand. Haptik bei Aufnahme-Start/Stopp, Einrasten, Segment über Papierkorb. | §1 Response, §3 Interruptibility, §4 Springs, §9 Rubber-banding, §13 Haptics | M | mittel |
| 5 | **Review als Schnittplatz.** Oben Zurück, Zeit (`0:06.2 / 0:42.0 · Segment 2`, Tabellenziffern) und Zahnrad. Unten eine Glas-Leiste mit fünf benannten Werkzeugen: Untertitel, Text, Ton, Schnitt, **Speichern** (weiß, primär). Die Spulleiste zeigt Segmente als Blöcke, das aktive Segment umrandet; Verschieben und Löschen bleiben Long-Press, der Hinweis sitzt direkt darüber. | §16 Wayfinding ("Wo bin ich, wo kann ich hin"), §7 Spatial consistency | M | mittel |
| 6 | **Sheets wie bei iOS.** Griff, großer Titel links (22 pt, enge Laufweite), Abschnittstitel in Kapitälchen, gruppierte Karten, Schalter in Systemgrün, Pro-Zeilen mit Krone. Sheets haben zwei Rastpunkte (halb/voll) und schließen per Zug nach unten. Dimmen des Hintergrunds nur bei modalen Sheets. | §12 Dim to focus, §15 Typografie, §6 Momentum projection | S–M | niedrig |
| 7 | **Pro-Seite als Angebot, nicht als Tabelle.** Krone, ein Satz ("Alles freigeschaltet. Nichts hochgeladen."), sechs Vorteile als Häkchen-Kacheln, zwei Pläne als Auswahl (Jahr vorausgewählt mit "7 Tage gratis" und Monatspreis daneben), ein weißer Hauptknopf "Kostenlos testen", Kleingedrucktes, Wiederherstellen. | §16 Purpose, Simplicity; Craft | S | niedrig |
| 8 | **Typografie und Bewegung respektieren das System.** Systemschrift (Roboto/Google Sans) mit größenabhängiger Laufweite (Titel −0,02 em), Tabellenziffern für Zeiten, `sp` überall, Layout wächst mit der Schriftgröße bis 200 %. Reduzierte Bewegung: Überblenden statt Federn, keine Überschwinger. Vorhandene Mehrzahlregeln ("1 segment") bleiben. | §14 Reduced motion, §15 Dynamic Type, ui-cheatsheet | S | niedrig |

Aufwand: S ≤ ½ Tag, M ≈ 1–2 Tage Agentenzeit inkl. CI. Gesamt etwa **6–8 Tage**, verteilt auf drei Versionen.

## Was bewusst gleich bleibt

- Dunkles Thema, Hochformat, keine Spiegelung für Farsi/Arabisch, Bottom-Sheets im TikTok-Stil (nur das Material ändert sich).
- Alle Gesten (Tipp = Play/Pause, zwei Finger, Long-Press auf Segmente, Datei-Browser per langem Druck).
- Baba Regenbogen, Kronen, Wasserzeichen im Gratis-Export, Modellnamen Top/Ali/Baba.
- Alle Texte in sieben Sprachen; neue Labels ("Flip", "Image", "Mosaic" …) kommen in alle `strings.xml`.

## Technische Umsetzung (Android)

- Glas: `RenderEffect.createBlurEffect` (API 31+) auf einem Snapshot der `PreviewView`/`PlayerView` hinter den
  Leisten; unter API 31 fällt es auf eine dunklere, undurchsichtigere Tönung zurück (entspricht
  `prefers-reduced-transparency`). Budget: Blur nur auf den Leisten, nie auf dem ganzen Bild (§11 Frame smoothness).
- Federn: `androidx.dynamicanimation` `SpringAnimation` (Steifigkeit/Dämpfung aus Apples damping/response umgerechnet),
  `VelocityTracker` für die Übergabe beim Loslassen; Sheets über `BottomSheetBehavior` mit `halfExpandedRatio`.
- Druckfeedback: `StateListAnimator` (scale 0,97, 100 ms) + Ripple; Haptik über `HapticFeedbackConstants`.
- Insets: `enableEdgeToEdge()` + `WindowInsets` wie im Polish-Konzept (Punkt 1 dort).
- Reduzierte Bewegung: `Settings.Global.ANIMATOR_DURATION_SCALE` auslesen; bei 0 nur Alpha-Übergänge.
- Schrift: Systemschrift, `letterSpacing` je Textstil, `fontFeatureSettings "tnum"` für Zeiten.

## Versionsplan (Vorschlag)

1. **1.1.6** – Insets, Druckfeedback, Glas-Material auf Leisten/Pillen/Sheets, Werkzeugleiste in Gruppen mit Labels (Punkte 1, 2, 4 teilweise). Sichtbar größter Sprung, Kernlogik unberührt.
2. **1.1.7** – Aufnahmeknopf mit Ring, Review-Werkzeugleiste und Spulleiste, Sheet-Federn und Rastpunkte (Punkte 3, 5, 6, Rest von 4). Dazu der abbrechbare Export aus dem Polish-Konzept.
3. **1.1.8** – Pro-Seite, Typografie-Feinschliff, reduzierte Bewegung (Punkte 7, 8).

Jede Version geht über den internen Test auf dein Handy, bevor sie in die Produktion geht. Screenshots pro Sprache
und API 30/35/36 laufen in CI (Polish-Punkt 5), damit nichts auf älteren Geräten bricht.

## Offene Fragen an den Owner

1. **Beschriftete Werkzeugtasten** (wie im Mockup) oder nur Symbole wie bisher? Apple empfiehlt Labels; TikTok nutzt sie ebenfalls. Kostet etwas Höhe, spart die Tipp-Karten.
2. **Fortschrittsring um den Aufnahmeknopf** statt Balken oben – einverstanden?
3. **Review-Leiste unten** mit fünf benannten Werkzeugen (Untertitel, Text, Ton, Schnitt, Speichern) statt der rechten Spalte – einverstanden?
4. Reihenfolge und Zuschnitt der drei Versionen in Ordnung, oder alles in einer 1.2.0?

## Entscheidungskarte (Entwurf)

`concept.approval` – "Apple-Design-Konzept 2026-12-05": Optionen **A** alles wie vorgeschlagen (3 Versionen) ·
**B** nur 1.1.6-Umfang jetzt, Rest später · **C** Änderungen (Antworten auf die Fragen oben) · **D** ablehnen.
