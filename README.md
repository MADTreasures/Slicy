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

## Neu in Version 2.0.0

- **Neues Aussehen** nach dem Vorbild des Referenzbilds: dunkles Design mit Neon-Akzenten,
  vier Bereiche (Drucker, Dateien, Verlauf, Profil) und ein Dashboard mit großer Prozentanzeige,
  Fortschrittsbalken, Schicht, Temperaturen und Lüfter.
- **Erklärungen hinter ⓘ:** Alle Erklärungen und Bedienungshinweise öffnen sich erst beim
  Antippen des Info-Symbols. Automatische Tests gehen alle Bildschirme in Deutsch und Englisch
  durch und prüfen das.
- **Verlauf** aller gesendeten Aufträge mit Bild der Druckplatte, Ergebnis und „Erneut senden“.
- **3D-Darstellung** der Druckplatte im Neon-Look.
- Unter der Oberfläche schon enthalten, in der App aber noch nicht bedienbar (siehe „Grenzen“):
  die Engine kennt alle 16 Druckermodelle von Bambu Lab, mehrere Druckplatten pro Projekt
  (slicen und gemeinsam exportieren) und die Mal-Werkzeuge für Farben, Stützen und Naht; der
  Netzwerkteil spricht mit allen Druckerfamilien und kann das Kamerabild empfangen.
- Behoben: Projekte mit eingeschalteter Verklumpungserkennung ließen sich auf H2D, H2D Pro,
  H2S, H2C und P2S nicht slicen.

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
- **Verlauf:** Jeder Auftrag, den die App an einen Drucker gesendet und dort gestartet hat,
  steht im Verlauf – nach Tagen geordnet, mit dem Bild der Druckplatte, Drucker, Zeit,
  Schätzung und wie er ausging (gesendet, druckt, fertig, fehlgeschlagen, abgebrochen oder
  unbekannt). Von dort lässt er sich erneut senden, solange die Druckdatei noch aufbewahrt
  ist und der Drucker zum Modell der Datei passt.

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
- Der Verlauf liegt im privaten Speicher der App und ist wie alle Daten der App vom
  Android-Backup ausgenommen. Er verlässt das Telefon nicht.
- Android verlangt die Berechtigung „Internet“ für jede Netzwerkverbindung, auch im
  Heimnetz; für etwas anderes nutzt die App sie nicht. Die übrigen Berechtigungen:
  WLAN-Zustand und Multicast (Druckersuche), Geräte im lokalen Netzwerk (ab Android 17
  eine eigene Berechtigung), Vordergrunddienst und Benachrichtigung (Fortschritt beim
  Slicen und Senden, während die App im Hintergrund ist).

## Grenzen

- **In der App nur der H2D:** Die Engine enthält die Profile aller 16 Modelle und der
  Netzwerkteil kennt alle Druckerfamilien, aber die Auswahl eines anderen Modells in der App
  fehlt noch. Laser- und Schneidmodul werden nicht unterstützt.
- **Eine Druckplatte pro Auftrag in der App.** Die Engine kann mehrere Platten verwalten,
  slicen und gemeinsam exportieren; die Bedienung dafür fehlt noch. Bei 3MF-Projekten mit
  mehreren Platten wird beim Öffnen gewählt, welche Platte geladen wird – oder alle zusammen
  auf eine.
- **Keine Mal-Werkzeuge in der App.** Die Engine kann Farben, Stützen und Naht malen (mit
  Füllwerkzeugen); die Bedienung dafür fehlt noch. Was ein Bambu-Studio-Projekt an Bemalung
  enthält, wird gedruckt. Schneiden und Modifier gibt es nicht.
- **Keine STEP-Dateien:** Die Bibliothek zum Lesen von STEP ist gebaut, aber noch nicht in
  die App eingebunden.
- **Kein Kamerabild und keine 3D-Live-Ansicht im Dashboard:** Der Netzwerkteil kann das
  Kamerabild empfangen, und die 3D-Ansicht des Druckfortschritts ist gebaut; im Dashboard
  steht vorerst das Bild der Druckplatte. Achsen bewegen oder Temperaturen von Hand setzen
  gehören nicht dazu.
- Slicen braucht Arbeitsspeicher und Zeit: Sehr große oder sehr fein aufgelöste Modelle
  können ein Telefon überfordern.

## Der Verlauf

Was die App aufbewahrt (`app/.../core/history/JobStore.kt`):

- die **neuesten 200 Aufträge** mit ihren Angaben und dem Bild der Druckplatte
  (`Metadata/plate_<n>.png` aus der Druckdatei, höchstens 1 MB);
- die **Druckdateien** der neuesten Aufträge, damit sie erneut gesendet werden können:
  höchstens **5 Dateien und zusammen höchstens 500 MB**;
- die **3D-Daten** der Druckplatte (Schnappschuss für die 3D-Ansicht) der neuesten
  Aufträge, zusammen höchstens **300 MB**.

Gezählt wird vom neuesten Auftrag an. Passt eine Datei nicht mehr hinein, fallen sie und die
Dateien aller älteren Aufträge weg; der Auftrag selbst bleibt im Verlauf, und seine Seite
zeigt, dass die Druckdatei oder die 3D-Daten nicht mehr da sind (dann steht das Bild der
Druckplatte für die 3D-Ansicht). Beim erneuten Senden übernimmt der neue Auftrag Bild und
3D-Daten des alten. Die Druckdatei wird schon beim Senden gesichert (die App legt sie neben den
Auftrag, solange sie hochgeladen wird) und wieder verworfen, wenn der Drucker den Druck nicht
startet. Auf dem Telefon ist die gesicherte Druckdatei in aller Regel eine Kopie (Android lässt
Apps keine harten Links anlegen) und belegt ihren Platz noch einmal; jede Datei zählt bei ihrem
Auftrag mit.

Ablage im privaten Speicher der App (`files/history/`), ein Verzeichnis pro Auftrag:

| Datei | Inhalt |
| --- | --- |
| `<id>/job.json` | die Angaben zum Auftrag (JSON, `"format": 1`) |
| `<id>/thumbnail.png` | das Bild der Druckplatte aus der Druckdatei |
| `<id>/print.gcode.3mf` | die Druckdatei zum erneuten Senden |
| `<id>/scene.bin` | der Schnappschuss der Druckplatte (Binärformat „SLSN“, Version 1) |

Die `<id>` beginnt mit der Sendezeit in Millisekunden (13 Stellen), dann eine Zufallszahl.
Ein neuer Auftrag entsteht in `.new-<id>/` und wird erst umbenannt, wenn er vollständig ist;
alle seine Dateien sind dann auf den Speicher geschrieben (`fsync`). `job.json` wird neben die
alte Datei geschrieben und darübergeschoben; was gelöscht wird, heißt zuerst `.gone-<id>/`. Ein
Absturz hinterlässt so den alten oder den neuen Stand; solche Reste räumt die App beim nächsten
Start weg. `job.json` nennt die Größe des Schnappschusses: Hat `scene.bin` eine andere Größe
oder nicht den Kopf eines Schnappschusses, gilt er als nicht vorhanden („Keine 3D-Daten“).
Einträge, deren `job.json` die App nicht lesen kann (beschädigt oder von einer neueren
Version der App), überspringt sie und lässt sie mit ihren Dateien liegen; sie zählen nicht zu
den Grenzen, und erst „Verlauf leeren“ entfernt sie.

Wie ein Auftrag ausging, erfährt die App nur aus den Meldungen des Druckers, solange sie mit
ihm verbunden ist – sie fragt im Hintergrund nichts ab
(`app/.../core/history/JobTracker.kt`):

- Eine Meldung gehört zu einem Auftrag, wenn sie vom selben Drucker (Seriennummer) kommt und
  entweder die Auftragsnummer nennt, unter der die App den Druck gestartet hat, oder den Namen
  des Auftrags bzw. seiner Datei, solange der Auftrag noch laufen kann (höchstens doppelte
  geschätzte Druckzeit plus 24 Stunden nach dem Senden). Hat der Drucker die Nummer des
  Auftrags schon einmal genannt, ist eine Meldung mit einer anderen Nummer ein anderer
  Auftrag, auch wenn er gleich heißt.
- Verfolgt wird je Drucker nur der neueste offene Auftrag; ein neu gesendeter Auftrag macht
  die älteren offenen Aufträge dieses Druckers „unbekannt“. In den ersten 5 Minuten nach dem
  Senden zählen Meldungen über andere Aufträge oder einen leeren Drucker noch nicht.
- **Fertig**, wenn der Drucker das Ende des Auftrags meldet – auch wenn die App das erst nach
  dem Verbinden sieht: das Ende ist eindeutig.
- **Abgebrochen**, wenn der Drucker einen Abbruch meldet (Fehlercode `0300400C` oder
  `0500400E` im Auftrag oder, mit der Meldung des Endes, in der Liste seiner Meldungen) oder
  wenn die App den Auftrag kurz zuvor selbst gestoppt hat. Gestoppt zählt nur, wenn die App
  verbunden war und der Drucker diesen Auftrag gerade druckte. Kommt der Abbruch-Code bis zu
  einer Minute nach der Meldung „fehlgeschlagen“, wird der Auftrag noch „abgebrochen“.
- **Fehlgeschlagen**, wenn der Drucker einen anderen Fehlercode nennt, oder wenn die App den
  Auftrag auf dieser Verbindung drucken und dann scheitern sah.
- **Unbekannt**, wenn der Drucker das Scheitern ohne Fehlercode erst meldet, nachdem die App
  (wieder) verbunden ist – ein Abbruch am Drucker sieht dann genauso aus wie ein Fehler –,
  wenn der Drucker inzwischen einen anderen Auftrag hat oder leer ist, oder wenn der Auftrag
  nicht mehr laufen kann (auch während die App offen ist).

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
