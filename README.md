# Slicy

Slicer-App für Android und den **Bambu Lab H2D**: STL- und 3MF-Dateien direkt auf dem
Smartphone öffnen, slicen und über das eigene WLAN an den Drucker senden – ohne PC und
ohne Cloud.

*English summary: an Android app that slices STL/3MF files on the phone with the slicing
engine of Bambu Studio and sends the print job to a Bambu Lab H2D over the local network
(LAN mode). No PC, no cloud, no telemetry. The app speaks German and English; this
document is in German.*

> Slicy ist ein unabhängiges Projekt und kein Produkt von Bambu Lab. Nutzung auf eigene
> Gefahr: vor jedem Druck die Vorschau prüfen und einen laufenden Drucker nicht
> unbeaufsichtigt lassen.

## Was die App kann

- **Dateien öffnen:** STL, 3MF (auch Projekte aus Bambu Studio samt Filamenten und
  geänderten Einstellungen) und OBJ – über „Datei öffnen“, über „Öffnen mit“ im
  Dateimanager oder über „Teilen“.
- **Druckplatte in 3D:** drehen, zoomen, Objekte antippen; Anzahl, Drehen, Ausrichten,
  Größe und Filament je Objekt; automatisches Anordnen. Die Grenzen der linken und der
  rechten Düse sind eingezeichnet.
- **Einstellungen:** Düsengröße und Düsenart, Druckplatte, die Filamentprofile von
  Bambu Lab (mit Zuordnung zur linken oder rechten Düse) und die Druckprofile. Die
  wichtigsten Einstellungen stehen auf einer Seite, alle übrigen sind wie in Bambu Studio
  gruppiert.
- **Slicen** mit der Engine von Bambu Studio 02.09.02.65 (libslic3r) und den H2D-Profilen
  von Bambu Lab. Sie läuft vollständig auf dem Telefon.
- **Vorschau:** Druckbahnen Schicht für Schicht, Druckzeit, Filamentverbrauch,
  Filamentwechsel.
- **Drucker:** im WLAN finden oder mit IP-Adresse eintragen; Status, Temperaturen und
  Fortschritt; Pausieren, Fortsetzen, Abbrechen; die im Drucker eingelegten Spulen
  (AMS, externe Spulen) als Filamentliste übernehmen.
- **Senden:** Die Druckdatei (`.gcode.3mf`) geht über das WLAN auf den USB-Stick im
  Drucker, danach startet der Druck. Vorher lässt sich wählen, welche Spule für welches
  Filament verwendet wird und ob der Drucker Bett, Fluss und Düsenversatz vermisst.
- **Druckdatei speichern:** statt zu senden, lässt sich die fertige Datei auch ablegen,
  zum Beispiel für einen USB-Stick.

## Installieren

Die App braucht Android 9 oder neuer, ein 64-Bit-ARM-Gerät (alle üblichen Smartphones
der letzten Jahre) und OpenGL ES 3.0.

1. Die APK-Datei auf das Telefon bringen und antippen.
2. Android fragt, ob die App, mit der die Datei geöffnet wurde (Dateimanager, Browser),
   Apps installieren darf. Das erlauben und die Installation bestätigen.
3. Play Protect kennt die App nicht und fragt möglicherweise nach; mit „Trotzdem
   installieren“ geht es weiter.

Beim ersten Start entpackt die App die Drucker- und Filamentprofile; das dauert einen
Moment.

## Den Drucker vorbereiten

1. Am Bildschirm des Druckers in den Einstellungen den Modus **„Nur LAN“ (LAN Only)**
   einschalten. Der Drucker verbindet sich dann nicht mehr mit der Bambu-Lab-Cloud.
2. Auf derselben Seite den **Entwicklermodus (Developer Mode)** einschalten. Ohne ihn
   nimmt der Drucker Druckaufträge nur von Bambu Labs eigener Software an.
3. Dort stehen auch die **IP-Adresse** und der **Zugangscode**, nach denen die App fragt.
4. Einen **USB-Stick** in den Drucker stecken: Darauf legt der Drucker die Druckdatei ab.
5. Telefon und Drucker müssen im selben WLAN sein.

In der App unter „Drucker“ → „Drucker hinzufügen“ erscheint der Drucker normalerweise
von selbst; sonst die IP-Adresse von Hand eingeben. Die App prüft das Zertifikat des
Druckers. Kann sie es nicht auf Bambu Lab zurückführen, zeigt sie es an und fragt, ob
dem Gerät vertraut werden soll; danach warnt sie, falls es sich ändert.

## Datenschutz

- Gesliced wird auf dem Telefon. Keine Datei, keine Einstellung und keine Statistik geht
  an irgendeinen Server.
- Die App enthält keine Werbung, keine Nutzungsanalyse und keine Absturzberichte, und sie
  lädt nichts nach.
- Netzwerkverbindungen gibt es nur zum eingerichteten Drucker: MQTT auf Port 8883 und
  FTPS auf Port 990, beide über TLS. Der Code verbindet sich ausschließlich mit Adressen
  privater Netze (`printerlink/.../LanGuard.kt`); unverschlüsselte Verbindungen sind
  abgeschaltet.
- Die Suche nach Druckern fragt per Multicast im eigenen WLAN (SSDP, UDP-Port 2021) und
  hört auf die Meldungen der Drucker. Solche Pakete verlassen das lokale Netz nicht.
- Die Slicing-Engine kann gar nicht ins Netz: Die Bibliothek bindet keine einzige
  Netzwerkfunktion des Systems ein. Der gesamte Netzwerkcode der App steht in
  `printerlink/` und ist überschaubar. (Wer die APK nach Internetadressen durchsucht,
  findet in der Engine zwei Adressen eines Simulationsdienstes: Das sind Vorgabewerte
  aus dem Quelltext von Bambu Studio, reiner Text, den die App nicht verwendet.)
- Der Zugangscode des Druckers wird mit einem Schlüssel aus dem Android-Keystore
  verschlüsselt gespeichert. Die Daten der App sind vom Android-Backup ausgenommen.
- Android verlangt die Berechtigung „Internet“ für jede Netzwerkverbindung, auch im
  Heimnetz; für etwas anderes nutzt die App sie nicht. Die übrigen Berechtigungen:
  WLAN-Zustand und Multicast (Druckersuche), Geräte im lokalen Netzwerk (ab Android 17
  eine eigene Berechtigung), Vordergrunddienst und Benachrichtigung (Fortschritt beim
  Slicen und Senden, während die App im Hintergrund ist).

## Grenzen

- Nur der **H2D**: Profile anderer Drucker sind nicht enthalten, und an andere Modelle
  sendet die App nicht. Laser- und Schneidmodul werden nicht unterstützt.
- Eine Druckplatte pro Auftrag. Bei 3MF-Projekten mit mehreren Platten wird beim Öffnen
  gewählt, welche Platte geladen wird – oder alle zusammen auf eine.
- Keine Werkzeuge zum Bemalen (Farben, Stützen, Naht), Schneiden oder für Modifier. Was
  ein Bambu-Studio-Projekt davon enthält, übernimmt die Engine, soweit sie es aus der
  Datei liest; bearbeiten lässt es sich in der App nicht.
- Keine STEP-Dateien.
- Vom Drucker zeigt die App den Status und steuert Pause, Fortsetzen und Abbrechen.
  Kamera, Achsen bewegen oder Temperaturen von Hand setzen gehören nicht dazu.
- Slicen braucht Arbeitsspeicher und Zeit: Sehr große oder sehr fein aufgelöste Modelle
  können ein Telefon überfordern.

## Stand der Prüfung

Die App ist ohne Zugriff auf einen Drucker und ohne Android-Gerät entstanden. **Auf einem
echten H2D und einem echten Telefon ist sie noch nicht erprobt.** Geprüft wurde so:

- Die Engine läuft als dieselbe Quelle auch auf dem PC; die Tests slicen dort Modelle und
  prüfen die erzeugten Druckdateien. Die für Android gebaute Engine wurde zusätzlich in
  einem ARM-Emulator ausgeführt.
- Der Netzwerkteil wird gegen Stellvertreter eines Druckers getestet (MQTT-Broker und
  FTPS-Server mit denselben TLS-Eigenheiten), auch mit Androids TLS-Bibliothek
  (Conscrypt), und gegen aufgezeichnete Statusmeldungen eines H2D.
- Die ganze App läuft in Tests auf dem PC (Robolectric): Datei öffnen, einstellen,
  slicen, Drucker einrichten, senden, pausieren, abbrechen – mit Bildschirmfotos.
- Die fertige APK wird darauf geprüft, dass sie nur Funktionen benutzt, die es ab
  Android 9 gibt (`scripts/check-android-api.py`); dazu Android Lint.

Was das nicht zeigen kann: wie die 3D-Ansicht auf einem bestimmten Grafikchip aussieht,
wie schnell ein bestimmtes Telefon sliced und ob die Firmware des Druckers jede Meldung
so beantwortet, wie es die Protokollbeschreibungen erwarten lassen. Deshalb den ersten
Druck mit einem kleinen Teil beginnen und dabeibleiben.

## Aufbau

| Verzeichnis | Inhalt |
| --- | --- |
| `app/` | Die Android-App (Kotlin, Jetpack Compose, OpenGL ES 3) |
| `engine/` | Kotlin-Seite der Slicing-Engine: JNI-Anbindung und Datenmodelle |
| `printerlink/` | Verbindung zum Drucker: Suche, MQTT, FTPS, Zertifikatsprüfung – ohne fremde Bibliotheken |
| `native/` | C++-Hülle um libslic3r, Build-Skripte, der Patch für Bambu Studio |
| `scripts/` | Android-SDK einrichten, Stellvertreter-Drucker für Tests, API-Prüfung der APK |

Die Engine ist der unveränderte Slicer-Kern von Bambu Studio in der Version
`v02.09.02.65`. `native/patches/bambustudio-headless.patch` ändert fünf Dateien, damit er
sich ohne die Desktop-Oberfläche bauen lässt. Die fertig gebaute Bibliothek
(`app/src/main/jniLibs/arm64-v8a/libslicy.so`) und das Profilpaket
(`app/src/main/assets/engine-resources.zip`) liegen im Repository, damit sich die App
ohne den langen Engine-Build bauen lässt.

## Selbst bauen

Gebraucht werden Linux, JDK 21 und das Android-SDK:

```sh
scripts/setup-android-sdk.sh --without-ndk    # SDK und Build-Tools nach ~/android-sdk
echo "sdk.dir=$HOME/android-sdk" > local.properties
./gradlew :app:assembleRelease                # app/build/outputs/apk/release/app-release.apk
```

Das NDK braucht nur, wer die Engine neu baut; dafür das Skript ohne `--without-ndk`
aufrufen.

Signiert wird mit dem Schlüssel aus `keystore.properties` im Projektverzeichnis (nicht im
Repository):

```properties
storeFile=signing/slicy-release.jks
storePassword=…
keyAlias=slicy
keyPassword=…
```

Fehlt die Datei, wird mit dem Debug-Schlüssel signiert. Wichtig: Android installiert ein
Update nur über eine App mit demselben Schlüssel – den Schlüssel also aufbewahren.

Die Engine neu bauen (nur nötig nach Änderungen in `native/`; der erste Durchlauf dauert
etwa eine Stunde und braucht einige Gigabyte Platz):

```sh
native/scripts/fetch-sources.sh               # Bambu Studio v02.09.02.65 holen und patchen
native/scripts/build-android-deps.sh          # Boost, CGAL, GMP, MPFR, TBB … für Android
native/scripts/build-android.sh               # libslicy.so nach app/src/main/jniLibs
python3 native/scripts/bundle-resources.py native/.work/src/BambuStudio/resources \
    native/.work/resources --zip app/src/main/assets/engine-resources.zip
```

## Tests

```sh
native/scripts/build-host.sh                  # Engine für den PC (Pakete: siehe Skript)
./gradlew :printerlink:test :engine:test :app:testDebugUnitTest \
    -PslicyHostLib=$PWD/native/.work/build/host \
    -PslicyResources=$PWD/native/.work/resources
```

Ohne `slicyHostLib` laufen nur die Tests, die keine Engine brauchen.

Mit einem Stellvertreter-Drucker (mosquitto und vsftpd; braucht root und ist für einen
Wegwerf-Container gedacht, nicht für den Arbeits-PC):

```sh
ip addr add 192.168.77.1/32 dev lo
LAN_HOST=192.168.77.1 MQTT_PORT=8883 FTP_PORT=990 scripts/lan-testserver.sh start /srv/slicy-lan
./gradlew :printerlink:test -PprinterlinkIt=/srv/slicy-lan/it.properties
./gradlew :app:testDebugUnitTest \
    -PslicyHostLib=$PWD/native/.work/build/host \
    -PslicyLan=/srv/slicy-lan/it.properties \
    -PslicyShots=/srv/slicy-shots                 # Bildschirmfotos jedes Schritts
scripts/lan-testserver.sh stop /srv/slicy-lan
```

Weitere Schalter: `-PslicySampleProject=<Projekt.3mf>` öffnet ein Bambu-Studio-Projekt in
der App, `-PprinterlinkSamples=<Verzeichnis>` lässt den Statusleser über eigene
aufgezeichnete Meldungen (`*.json`) laufen.

Die APK prüfen:

```sh
ANDROID_HOME=$HOME/android-sdk python3 scripts/check-android-api.py \
    app/build/outputs/apk/release/app-release.apk
./gradlew :app:lintDebug
```

## Lizenz

Slicy steht unter der **GNU Affero General Public License, Version 3** (Datei `LICENSE`),
wie Bambu Studio, dessen Slicing-Engine die App enthält. Die Bestandteile und ihre
Lizenzen nennt `THIRD_PARTY_NOTICES.md`; beide Texte zeigt auch die App unter „Über die
App“. Wer die App weitergibt, muss den Quelltext mit anbieten – er liegt in diesem
Repository.

„Bambu Lab“, „Bambu Studio“ und „H2D“ sind Namen ihrer jeweiligen Inhaber.
