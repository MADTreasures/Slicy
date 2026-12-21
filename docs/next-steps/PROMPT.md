# Auftrag: Slicy fertig ausbauen (offene Funktionen von Version 2)

> **Stand: erledigt, nur noch zur Dokumentation.** Dieser Auftrag beschreibt den Stand von
> Version 2.0.0. Alle hier als „Offen“ bezeichneten Punkte sind seit Version 2.1.0 umgesetzt,
> die Berichte dazu liegen unter `docs/next-steps/reports/`. Die Patches unter
> `docs/next-steps/partial/` sind überholt und dürfen nicht mehr angewendet werden. Auch die
> genannten Testzahlen gelten für 2.0.0. Den aktuellen Stand beschreibt die `README.md` im
> Hauptverzeichnis.

Du arbeitest am Repository `MADTreasures/Slicy` (GitHub, öffentlich), ausgehend vom Branch
`claude/brave-bell-7lvphu`. Arbeite auf diesem Branch weiter oder auf einem neuen Branch davon.

Slicy ist eine Android-App (Kotlin, Jetpack Compose, minSdk 28, arm64) für 3D-Drucker von
Bambu Lab. Sie öffnet STL- und 3MF-Dateien auf dem Smartphone, slict sie ohne PC mit der
eingebauten Engine von Bambu Studio (libslic3r, C++, über JNI) und sendet sie über das eigene
WLAN an den Drucker. Der Stand ist Version 2.0.0. Lies zuerst `README.md` und dann
`docs/next-steps/README.md`.

## Was der Auftraggeber ursprünglich verlangt hat

Diese zehn Punkte sollen alle tatsächlich in der App bedienbar sein:

1. Moderne Oberfläche nach einem Referenzbild (dunkel, Neon-Akzente). **Erledigt.**
2. Übersichtlich und einfach zu bedienen. **Erledigt, bei jeder neuen Funktion beibehalten.**
3. Alle Erklärungen und Bedienungshinweise hinter einem kleinen ⓘ-Symbol, die Infobox öffnet
   sich erst beim Antippen. **Erledigt, gilt für jeden neuen Bildschirm.**
4. 3D-Ansicht der Druckmodelle. **Erledigt** (Druckplatte im Neon-Look).
5. Live-Ansicht während des Drucks (3D-Fortschritt im Dashboard). **Offen.**
6. Druckerkamera mit Live-Übertragung. **Offen** (Netzwerkteil fertig, Oberfläche fehlt).
7. Alle Bambu-Lab-Druckermodelle, nicht nur der H2D. **Offen** (Engine und Netzwerkteil fertig,
   Auswahl in der App fehlt).
8. Mehrere Druckplatten pro Druckauftrag. **Offen** (Engine fertig, Oberfläche fehlt).
9. Mal-Werkzeuge für Farben, Stützen und Naht. **Offen** (Engine fertig, Oberfläche fehlt).
10. STEP-Dateien öffnen. **Offen** (OCCT-Bibliothek gebaut, Einbau in Engine und App fehlt).

Wörtlich dazu: „Setze alle genannten Funktionen tatsächlich um und behalte sämtliche
bestehenden Funktionen bei. Bitte ändere ausschliesslich die genannten Punkte.“

## Regeln, die immer gelten

- **Datenschutz (wichtigster Punkt):** Alle Dateien und Daten bleiben auf dem Telefon. Die App
  verbindet sich nur mit dem eingerichteten Drucker, nur an private IPv4-Adressen (`LanGuard`)
  und nur über TLS mit `PrinterTrustManager`; einzige Ausnahme ist die SSDP-Druckersuche per
  Multicast. Keine Cloud, keine anderen Server, keine Analyse, keine Absturzberichte, keine
  Downloads, keine Netzwerkbibliotheken von Dritten. Die Engine bindet keine Socket-Funktionen
  ein. Zugangscodes werden nie geloggt und nie unverschlüsselt gespeichert.
- **Nichts kaputt machen:** Jede Funktion von 1.0.0 und 2.0.0 bleibt erreichbar und
  funktioniert. Tests nie abschwächen, überspringen oder löschen, um Grün zu bekommen; die
  Ursache beheben.
- **Additive APIs:** Die JNI-Tabelle (`kMethods` in `native/src/jni/slicy_jni.cpp`) wächst nur.
  Kotlin-Datenklassen bekommen neue Parameter nur am Ende und mit Standardwert. Jede Methode der
  `.so` muss in `NativeEngine.kt` existieren, sonst stürzt die App beim Start ab
  (`RegisterNatives`).
- **Texte:** Jede neue Zeichenkette auf Deutsch und Englisch (`values/` und `values-de/`), per
  „du“, mit denselben Begriffen wie bisher. Erklärungen nur hinter ⓘ; die vorhandenen
  datengetriebenen Infobox-Tests auf neue Bildschirme erweitern.
- **Lizenz:** Die App steht unter AGPL-3.0. Neue Bibliotheken (z. B. OCCT) in
  `THIRD_PARTY_NOTICES.md` aufführen.
- **Nie committen:** `signing/`, `keystore.properties`, `local.properties`, `.work/`, `dist/`.
- Code, Kommentare und Commit-Nachrichten auf Englisch. Die deutschen App-Texte und das
  deutsche README behalten ihre bisherige Rechtschreibung (mit „ß“).
- Mit dem Auftraggeber Deutsch schreiben, Schweizer Rechtschreibung (immer „ss“, nie „ß“).

## Unterlagen im Repository

Alles unter `docs/next-steps/`:

- `BRIEF.md`: gemeinsame Regeln, Karte des Repositorys und vor allem **Abschnitt 6, das
  beschlossene Zieldesign** von Version 2 (Aufbau, Aussehen, Infoboxen, wo jede Funktion liegt).
- `steps/*.md`: ein ausführlicher Arbeitsauftrag pro Schritt, mit Abnahmekriterien.
- `reports/*.json`: die Berichte der erledigten Schritte, mit API-Beschreibungen und offenen
  Punkten (`notes_for_next`, `open_issues`, `leftover`). Wo Bericht und Code sich
  widersprechen, gilt der Code.
- `partial/`: angefangene, nicht fertige Änderungen der Schritte M1 und N2b.
- `STATE.md`: Protokoll, was wann gemacht und geprüft wurde.
- `tools/`: Hilfsskripte der früheren Umgebung.

Die Aufträge wurden für mehrere parallel arbeitende Agenten in eigenen Arbeitsbäumen
geschrieben. Für dich gilt:
- Pfade `/tmp/claude-0/s/909065034985/scratchpad/brief/…` bedeuten `docs/next-steps/…`, und
  `…/scratchpad/tools/…` bedeutet `docs/next-steps/tools/…`.
- Arbeitsbäume (`.work/apptree`, `.work/app2tree`, `.work/nettree` …) und die Regeln zu
  „Ownership“ entfallen, wenn du allein im normalen Checkout arbeitest.
- Die Testdaten `mock_data/MOCK-*.json` stammen aus dem öffentlichen Repository
  `greghesp/ha-bambulab` (`custom_components/bambu_lab/pybambu/mock_data`). Protokollnotizen gibt
  es in `Doridian/OpenBambuAPI`. Beides nur als Testdaten und Nachschlagewerk lesen, nie in die
  App einbinden.

## Aufgaben, in dieser Reihenfolge

Jeweils den Auftrag in `docs/next-steps/steps/` lesen und umsetzen:

1. **M1 – Platten und Malen zusammen in der Engine** (`M1-merge-paint.md`). Ein nur durch
   Bemalen mehrfarbiges Objekt allein auf einer Platte braucht einen Reinigungsturm und die
   richtigen Farbwechsel; Malen auf Objekten anderer Platten; Filamente entfernen oder
   umsortieren; bemalte Projekte mit mehreren Platten speichern und wieder öffnen.
   `partial/M1-partial.patch` und `partial/M1-GcodeArcs.kt` prüfen und weiterführen oder
   verwerfen (der Patch ist gegen Commit `0b1b85e` erstellt; `git apply --3way`).
2. **N2b – Kamera-Korrekturen** im Modul `printerlink` (`N2b-camera-fixes.md`, angefangen in
   `partial/N2b-partial.patch`, neue Dateien in `partial/N2b-untracked.txt`).
3. **E4 – STEP in der Engine** (`E4-step.md`; OCCT baut `native/scripts/build-occt.sh`,
   Beispieldateien in `native/tests/data/step/`).
4. **A3 – alle Druckermodelle in der App** (`A3-models.md`).
5. **A4 – mehrere Druckplatten in der App** (`A4-plates.md`).
6. **A5a und A5b – Mal-Werkzeuge in der App** (`A5a-paint-mode.md`, `A5b-paint-tools.md`).
7. **A6 – STEP-Dateien in der App öffnen** (`A6-step-import.md`).
8. **A2a – 3D-Live-Ansicht des laufenden Drucks im Dashboard** (`A2a-dashboard-3d.md`).
9. **A2b – Kamerabild live im Dashboard** (`A2b-camera.md`).
10. **A7 – 3D-Ansicht von Aufträgen, die nicht von diesem Telefon kamen**
    (`A7-foreign-jobs.md`).
11. **Zwei bekannte Fehler im Verlauf** (`app/.../core/history/JobTracker.kt`, siehe
    `reports/A1b.json`):
    - Ein übrig gebliebener Abbruch-Code kann den eigenen Fehler eines Auftrags übertrumpfen,
      dann erscheint ein fehlgeschlagener Druck als „Abgebrochen“.
    - Der Ablauf der Laufzeit kann einen lange pausierten Auftrag als „Unbekannt“ markieren.
12. **F – Gesamtprüfung und Auslieferung** (`F-final.md`): alle Tests, Infoboxen über alle
    Bildschirme, Bedienbarkeit, README, neue Version (`versionCode` 3, `versionName` "2.1.0" in
    `app/build.gradle.kts`), signierte APK.

Nach jedem Schritt: alle betroffenen Tests laufen lassen, committen und pushen. Wenn die
Nutzung knapp wird, lieber einen Schritt sauber abschliessen als mehrere halb.

## Bauen und testen

Siehe README, Abschnitte „Selbst bauen“ und „Tests“, und `BRIEF.md` Abschnitt 5. Kurz:

- Linux, JDK 21, Android-SDK und NDK: `scripts/setup-android-sdk.sh` (ohne `--without-ndk`,
  weil die Engine neu gebaut werden muss).
- Engine: `native/scripts/fetch-sources.sh`, dann `build-host.sh` (für die Tests auf dem PC),
  `build-android-deps.sh` und `build-android.sh` (für die App). Der erste Durchlauf dauert
  etwa eine Stunde. Die Profile bündelt `native/scripts/bundle-resources.py`; danach müssen es
  2874 Dateien sein.
- Netzwerkzugriff zum Bauen: GitHub (Quellen von Bambu Studio), `dl.google.com` (Android-SDK),
  `gmplib.org` (GMP) und die üblichen Paket-Registries.
- Tests:
  `./gradlew :printerlink:test :engine:test :app:testDebugUnitTest -PslicyHostLib=$PWD/native/.work/build/host -PslicyResources=$PWD/native/.work/resources`
  plus der Stellvertreter-Drucker (`scripts/lan-testserver.sh`, mosquitto und vsftpd, braucht
  root, nur im Wegwerf-Container), `-PslicySampleProject=<Projekt.3mf>`,
  `-PprinterlinkSamples=<mock_data>`, `-PslicyStepSamples=$PWD/native/tests/data/step` und die
  GL-Testumgebung mit `SLICY_GL_RIG=required` (Einrichtung in `reports/G1.json`). In den
  JUnit-XML-Berichten müssen 0 Fehler und 0 übersprungene Tests stehen, wo die Umgebung da ist.
- Zuletzt geprüfter Stand 2.0.0: 301 App-Tests, 162 Engine-Tests, 426 Netzwerk-Tests, alle grün.
- APK: `./gradlew :app:assembleRelease`, dann `scripts/check-android-api.py` und
  `docs/next-steps/tools/check-apk.sh` (Signatur, Manifest, Inhalt, 16-KB-Ausrichtung).
  Signiert wird mit `keystore.properties` und `signing/slicy-release.jks`, die der Auftraggeber
  separat bereitstellt (nie committen). Ohne diese Dateien entsteht eine Debug-Signatur, die
  sich nicht als Update über die installierte App installieren lässt; dann den Auftraggeber
  danach fragen, bevor du ausliefern willst.

## Fertig ist es, wenn

- alle zehn Punkte in der App dort erreichbar sind, wo ein Nutzer sie sucht, nicht hinter einer
  Einstellung versteckt, und jeder mit einem Durchlauf-Test (Journey-Test) abgedeckt ist;
- alle Funktionen von 1.0.0 und 2.0.0 weiterhin gehen;
- jeder Bildschirm seine Erklärungen nur hinter ⓘ hat, auf Deutsch und Englisch;
- alle Tests grün sind und die Datenschutzregeln eingehalten sind (keine neuen Hosts, keine
  Socket-Funktionen in der Engine, Berechtigungen unverändert oder begründet);
- das README die neuen Funktionen und die verbleibenden Grenzen ehrlich beschreibt;
- die signierte APK unter `dist/Slicy-2.1.0.apk` liegt, mit `.sha256`.

Melde am Ende ehrlich, was erledigt ist, was nicht, und was nur mit Stellvertretern statt mit
echtem Drucker und Telefon geprüft wurde.
