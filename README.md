# Slicy

Mit Slicy kannst du STL-, 3MF-, OBJ- und STEP-Dateien auf dem Android-Smartphone
öffnen, slicen und die Druckdatei über das eigene WLAN an deinen Bambu-Lab-Drucker
senden. Du kannst den Druck Schicht für Schicht in 3D verfolgen oder dir das
Kamerabild ansehen. Dafür brauchst du weder einen PC noch ein Cloud-Konto.

*English summary — Slicy uses the Bambu Studio slicing engine on your Android phone.
It supports 16 Bambu Lab printer models, multiple build plates, painting, live 3D
progress and the printer camera over the local network. No cloud or telemetry.
The app is available in German and English.*

> Slicy ist ein unabhängiges Projekt und kein Produkt von Bambu Lab. Nutzung auf eigene
> Gefahr. Prüfe vor dem Start die Vorschau und lass einen laufenden Drucker nicht
> unbeaufsichtigt. An echter Hardware ist bisher wenig erprobt: Version 2.1.0 lief auf
> einem Telefon an einem H2D mit Dashboard, Kamerabild und 3D-Ansicht eines laufenden
> Drucks. Alles andere ist nur mit simulierten Druckern getestet.

## Neu in Version 2.3.2

- Ist das automatische Drehen in Android ausgeschaltet, konnte die Anzeige in
  2.3.0 und 2.3.1 beim Wechsel zwischen Druckerseite und Vollbild kurz zurück
  und wieder quer drehen. Die App fragt das Drehen jetzt an einer festen Stelle
  an, solange das Kamerabild oder ein Vollbild zu sehen ist.

## Neu in Version 2.3.1

- Quer gehalten reicht das Kamerabild im Vollbild jetzt wirklich bis an beide
  Ränder des Bildschirms. Version 2.3.0 ließ den Streifen neben der Frontkamera
  des Smartphones frei.

## Neu in Version 2.3.0

- **Zoom im Kamerabild.** Zwei Finger ziehen das Bild auf (bis achtfach), ein
  Finger verschiebt das vergrößerte Bild, ein Doppeltipp vergrößert und zeigt
  wieder das ganze Bild. Das gilt auf der Druckerseite und im Vollbild.
- **Das Kamerabild dreht mit dem Smartphone.** Solange das Kamerabild zu sehen
  ist, dreht sich die Anzeige mit dem Smartphone, auch wenn das automatische
  Drehen in Android ausgeschaltet ist. Quer gehalten zeigt das Smartphone das
  Kamerabild von selbst im Vollbild, hochkant wieder die Druckerseite.
- **Der ganze Bildschirm wird genutzt.** Im Vollbild reicht das Kamerabild bis
  an die Ränder des Bildschirms, auch unter die Aussparung der Frontkamera. Ein
  Doppeltipp füllt quer den ganzen Bildschirm; dabei fällt oben und unten ein
  Streifen des Bildes weg, weil der Bildschirm breiter ist als das Kamerabild.

Auf einem Smartphone ist das nicht erprobt, nur in den Tests am PC.

## Neu in Version 2.2.2

- **Der Drucker wird unter einer neuen Adresse wiedergefunden.** Ein Netz kann
  seine Adressen neu vergeben. Der Hotspot eines Android-Smartphones wählt nach
  jedem Neustart des Smartphones sogar einen neuen Adressbereich. Bisher fragte
  Slicy dann für immer die alte Adresse („Der Drucker antwortet unter … nicht“),
  bis man die neue von Hand eintrug. Jetzt sucht die App den Drucker selbst in
  den Netzen des Smartphones, erkennt ihn an seinem Zertifikat, merkt sich die
  neue Adresse und verbindet sich.
- Die Wahl des Netzes aus Version 2.2.0 (WLAN ohne Internet neben mobilen Daten)
  kann keine Verbindung mehr verhindern: Kommt sie darüber nicht zustande,
  verbindet sich die App so, wie das Smartphone es selbst täte.
- Hinter dem ⓘ neben „Der Drucker antwortet … nicht“ steht jetzt auch die
  Meldung des Systems.

Die APK ist mit demselben Schlüssel signiert wie 2.2.0 und 2.2.1 und lässt sich
darüber installieren. Auf einem Smartphone mit Hotspot und an einem Drucker ist
die Suche nicht erprobt, nur mit nachgebauten Druckern im Test.

## Neu in Version 2.2.1

- Die Seite „Über die App“ zeigt oben jetzt das App-Icon statt des alten Symbols.

Die APK ist mit demselben Schlüssel signiert wie 2.2.0 und lässt sich darüber
installieren.

## Neu in Version 2.2.0

- Slicy wurde als Ganzes noch einmal unabhängig geprüft: Funktionen, Druckermodelle,
  3D-Ansicht, Kamera, Slicing, Druckerkommunikation, Bedienung und Datenschutz.
  Die Prüfung fand 56 Fehler, darunter vier schwere. Alle Befunde, was behoben ist
  und was offen bleibt, stehen im [Prüfbericht](docs/pruefbericht-2.2.0.md).
- Beispiele: Ein „Abbrechen“ am Ende des Hochladens startet keinen Druck mehr.
  Pausen und Filamentwechsel aus Bambu-Studio-Projekten bleiben erhalten. Eine
  gespeicherte Druckdatei ersetzt eine längere alte Datei vollständig. Slicy trennt
  eine intakte Verbindung zu einem stillen Drucker nicht mehr selbst.
- Unter „Drucker“ schaltet das Lampensymbol neben dem Zahnrad die Beleuchtung des
  Druckers ein und aus.
- Slicy hat ein neues App-Icon.

Die APK ist wie 2.1.1 mit dem Schlüssel der Versionen 1.0.0 und 2.0.0 signiert und
lässt sich über 2.1.1 installieren. Wie du von 2.1.0 wechselst, steht unter
[Installieren](#installieren).

## Neu in Version 2.1.1

- Die 3D-Ansicht eines laufenden Drucks zeigt den Fortschritt jetzt am Modell selbst.
  Was gedruckt ist, steht als fester Körper in der Farbe des Filaments da. Was noch
  kommt, ist ein durchsichtiges Drahtgitter. Die Schicht, an der der Drucker arbeitet,
  leuchtet als Band rund um das Modell.
- Der helle waagrechte Strich quer durch das Bild ist weg. Er lag nur dann am Modell,
  wenn man genau von der Seite darauf schaute.

Die APK dieser Version ist mit dem Schlüssel der Versionen 1.0.0 und 2.0.0 signiert,
nicht mit dem von 2.1.0. Wie du von einer anders signierten Version wechselst, steht
unter [Installieren](#installieren).

## Neu in Version 2.1.0

- Du kannst unter „Profil“ zwischen 16 Druckermodellen wählen, ein Projekt auf
  mehrere Druckplatten verteilen und eine einzelne Platte oder alle zusammen slicen.
- Unter „Dateien“ kannst du STEP-Modelle öffnen und auf dem Modell Farben, Stützen
  und die Naht markieren.
- Unter „Drucker“ zeigen „3D“ und „Live“ den Druckfortschritt und das Kamerabild,
  auch im Vollbild. Bei Aufträgen vom PC oder vom Drucker kann Slicy die Druckbahnen
  aus der Datei auf dem Drucker laden.
- Der Verlauf erkennt lange Pausen besser. Ein übrig gebliebener Abbruch-Code
  verdeckt keinen eigenen Fehler des neuen Auftrags mehr.

Die APK von Version 2.1.0 hatte einen eigenen Signaturschlüssel.

## Was die App kann

Slicy startet im Bereich **Drucker**. Unten wechselst du zwischen den vier Bereichen.
Ein Tipp auf **ⓘ** öffnet die Erklärung zur jeweiligen Funktion oder Meldung.

### Drucker

- Über das Zahnrad kannst du Drucker im WLAN suchen, von Hand hinzufügen und bearbeiten.
  Oben am Druckernamen wechselst du zwischen gespeicherten Geräten.
- Du siehst den laufenden Auftrag, Fortschritt, Schicht, Restzeit, Temperatur der
  Düse oder beider Düsen, Druckbetttemperatur und den Lüfter für die Bauteilkühlung.
  Weiter unten stehen die Spulen, der Speicher und je nach Ausstattung auch
  Kammertemperatur und weitere Lüfter. Ein Strich steht für einen fehlenden Messwert.
- **3D** zeigt das Modell bis zur gemeldeten Schicht: Gedrucktes als festen Körper
  in der Farbe des Filaments, den Rest als durchsichtiges Drahtgitter. Die Schicht
  in Arbeit leuchtet rund um das Modell. Kennt Slicy von einem Auftrag nur die
  Druckbahnen, stehen die noch nicht gedruckten Bahnen blass darüber. Die
  Prozentzahl und die Schichtnummer kommen getrennt vom Drucker und laufen nicht
  immer gleich schnell.
  Ziehe das Modell seitlich, um es zu drehen, und zoome mit zwei Fingern.
  Doppeltippen setzt die Ansicht zurück. Senkrechtes Wischen blättert auf der Seite.
- **Live** zeigt das Bild der Druckerkamera. Beide Ansichten lassen sich über die
  runde Schaltfläche vergrößern. Im Vollbild bleiben Fortschritt, Schicht und
  Restzeit sichtbar.
- Du kannst den Druck pausieren, fortsetzen oder über „Stopp“ nach Bestätigung
  abbrechen. Erreicht ein Befehl den Drucker nicht, sagt Slicy das.
- Das Lampensymbol neben dem Zahnrad schaltet die Beleuchtung des Druckers ein und
  aus, solange er verbunden ist. Bei Druckern mit zwei Lampen schaltet es beide.

### Dateien

1. Öffne das Modell über „Datei öffnen“, „Öffnen mit“ oder „Teilen“. Bei einem
   3MF-Projekt aus Bambu Studio kannst du alle Platten übernehmen, eine auswählen
   oder alles auf eine Platte legen. Bei einem leeren Projekt kannst du auch
   Filamente und Druckeinstellungen der Datei übernehmen.
2. Bei **STEP** (`.step` oder `.stp`) wählst du „Grob“, „Normal“ oder „Fein“.
   „Körper als einzelne Objekte“ macht die Teile einer Baugruppe einzeln
   verschiebbar. Slicy rechnet die Maße in Millimeter um.
3. Tippe ein Objekt auf der 3D-Druckplatte an, um es zu drehen, auszurichten, zu
   skalieren, zu kopieren oder sein Filament zu wählen. Bei zwei Düsen siehst du
   ihre Druckbereiche.
4. Mit **Malen** kannst du einem Objekt mehrere Filamente zuweisen, Stützen
   erzwingen oder blockieren und die Lage der Naht beeinflussen. Ein Finger malt
   knapp oberhalb der Fingerspitze, zwei Finger bewegen die Ansicht. Kreis,
   Kugel, Dreieck, Radierer und Rückgängig gibt es für alle drei Aufgaben.
   Für Farben gibt es zusätzlich den Farbeimer und Höhenbereiche, für Stützen
   „Intelligent füllen“ und einen Überhangfilter. „Fertig“ übernimmt die
   Markierungen für **alle Kopien des Objekts**, auch auf anderen Platten.
5. Mit dem **Plattensymbol mit +** kommt eine weitere Platte hinzu. Ab der zweiten
   Platte steht dafür ein **+** am Ende der Plattenleiste. Über die Plattenleiste
   wechselst du zwischen bis zu **36 Platten**. Du kannst sie benennen, einzelne Kopien oder
   alle Kopien eines Objekts verschieben und alles automatisch anordnen lassen.
   „Rest verteilen“ legt überzählige Kopien und ganz außerhalb liegende Objekte
   auf neue Platten.
6. **Slicen** verarbeitet die aktuelle Platte, „Alle slicen“ die belegten Platten.
   Die Vorschau zeigt die Druckbahnen Schicht für Schicht, Druckzeit,
   Filamentverbrauch und Filamentwechsel. Mit „Datei speichern“ legst du die
   Druckdatei (`.gcode.3mf`) am gewählten Ort ab.
7. Unter **An Drucker senden** wählst du die Platte und die Spule für jedes
   Filament. Je nach Modell kannst du die Kalibrierung von Druckbett, Fluss und
   Düsenversatz einstellen. Slicy überträgt die gemeinsame Datei mit den
   druckbaren, bereits geslicten Platten. Der Drucker startet **nur die gewählte
   Platte**. Nimm danach den fertigen Druck ab und sende die nächste Platte.

### Verlauf

Die App merkt sich die Aufträge, die sie selbst auf einem Drucker gestartet hat.
Wähle einen Eintrag, um das Modell zu drehen, die Schätzung und das Ergebnis zu
sehen oder über „Erneut senden“ dieselbe Platte noch einmal zu drucken. Dazu muss
die Druckdatei noch gespeichert sein und zum Drucker passen. [Der Verlauf](#der-verlauf)
beschreibt, welche Daten auf dem Telefon bleiben.

### Profil

- Unter „Drucker und Druckplatte“ → „Modell“ wählst du den Drucker, für den du
  slicen möchtest. Dazu kommen Düsengröße, Düsenart, gegebenenfalls die Hotends
  im Wechsler und die Druckplatte. Die App bringt für jedes der 16 Modelle die
  Profile für 0,2, 0,4, 0,6 und 0,8 mm mit.
- Unter „Filamente“ kannst du Profile und Farben wählen, Filamente einer Düse
  zuordnen oder die gemeldeten Spulen aus AMS und externen Haltern übernehmen.
  Für mehrfarbiges Malen brauchst du mindestens zwei Filamente im Projekt.
- Unter „Druckeinstellungen“ stehen die wichtigsten Werte auf einer Seite, die
  weiteren Einstellungen sind wie in Bambu Studio gruppiert.
- Du kannst auch ohne Verbindung zum Drucker slicen. Beim Wechsel des verbundenen
  Druckers bleibt dein Profil erhalten. Wenn beides nicht zusammenpasst, bietet
  Slicy dir unter „Dateien“ eine Umstellung an. Prüfe danach die Anordnung und
  die Filamente und slice erneut.

## Installieren

Du brauchst Android 9 oder neuer, ein 64-Bit-ARM-Gerät (`arm64-v8a`) und
OpenGL ES 3.0.

**Bei einem Wechsel von einer anders signierten Version** lehnt Android die
Installation als Update ab. Sichere zuerst wichtige Modelle und exportiere
benötigte Druckdateien außerhalb der App. Halte die Zugangsdaten deiner Drucker
bereit. Deinstalliere dann die alte Version. **Dabei löscht Android den lokalen
Verlauf, die Drucker und die Einstellungen der App.** Dateien, die du zuvor
außerhalb der App gespeichert hast, bleiben erhalten.

1. Prüfe die Herkunft der APK, übertrage sie auf das Telefon und tippe sie an.
2. Falls Android fragt, erlaube dem verwendeten Dateimanager die Installation
   von Apps aus dieser Quelle und bestätige die Installation.
3. Beim ersten Start entpackt Slicy die mitgelieferten Profile. Das dauert einen
   Moment. Danach kannst du unter „Profil“ dein Modell wählen.

## Den Drucker vorbereiten

Telefon und Drucker müssen sich im lokalen Netz erreichen können. Schalte am
Drucker **„Nur LAN“ (LAN Only)** ein. Dabei trennt er die Verbindung zur
Bambu-Lab-Cloud. Lies am Display IP-Adresse und Zugangscode ab. Je nach Modell
und Firmware heißen die Menüpunkte etwas anders.

| Druckermodell | „Nur LAN“ am Drucker | Speicher für Druckdateien | Kamera, falls vorhanden |
| --- | --- | --- | --- |
| A1 mini, A1, A2L | Einstellungen → Netzwerk | microSD-Karte | JPEG |
| P1P, P1S | WLAN-Einstellungen | microSD-Karte | JPEG |
| X1, X1 Carbon, X1E | Einstellungen → Allgemein, IP-Adresse unter Netzwerk | microSD-Karte | Video |
| P2S, P3C | Netzwerkeinstellungen | USB-Stick | Video |
| X2D | Netzwerkeinstellungen | USB-Stick | Video |
| H2D, H2D Pro, H2S, H2C, H3C | Netzwerkeinstellungen | USB-Stick | Video |

Die Tabelle gibt die Vorgaben der mitgelieferten Druckerbeschreibungen wieder.
Meldet der Drucker einen anderen Speichertyp oder Kamerazugang, verwendet Slicy
seine Angaben.

1. Falls der Drucker unter „Nur LAN“ den **Entwicklermodus (Developer Mode)**
   anbietet, schalte ihn ein. Sonst kann die Firmware den Start durch Slicy ablehnen.
2. Stecke das Speichermedium ein und prüfe, ob es genug freien Platz hat.
   Für das Kamerabild schalte in den Kameraeinstellungen **„LAN Only Liveview“**
   ein, falls die Option vorhanden ist.
3. Tippe in Slicy unter „Drucker“ auf „Drucker hinzufügen“. Wähle den gefundenen
   Drucker oder gib die IP-Adresse von Hand ein. Gib den Zugangscode und, falls
   verlangt, die Seriennummer ein.
4. Slicy prüft das Zertifikat. Für die Kamera akzeptiert Slicy ein von Bambu Lab
   für diese Seriennummer ausgestelltes Zertifikat oder eines, das du für diesen
   Drucker oder seine Kamera bereits bestätigt hast.
   Bestätige ein unbekanntes oder geändertes Zertifikat nur, wenn du den
   Fingerabdruck dem richtigen Gerät zuordnen kannst. Meldet Slicy eine falsche
   Seriennummer, prüfe die IP-Adresse und die Nummer am Drucker.

## Datenschutz

Slicy verarbeitet die Modelle auf dem Telefon. Die App braucht kein Konto,
enthält keine Werbung und übermittelt weder Nutzungsstatistiken noch
Absturzberichte. Profile und Übersetzungen sind in der APK enthalten.

| Zweck | Verbindung im lokalen Netz |
| --- | --- |
| Druckersuche und Meldungen der Drucker | SSDP, UDP-Multicast an `239.255.255.250`, Port 2021 |
| Status und Befehle | MQTT über TLS, TCP-Port 8883 |
| Druckdateien senden und für die 3D-Ansicht lesen | FTPS, TCP-Port 990 und ein vom Drucker ausgehandelter passiver TLS-Datenkanal |
| Kameravideo (H.264 oder H.265) | RTSPS, TCP-Port 322, mit den Bilddaten im selben TLS-Kanal |
| Einzelbilder der Kamera | JPEG über TLS, TCP-Port 6000 |

- Die Suche per Multicast ist die einzige unverschlüsselte Ausnahme. Die App
  verbindet sich nur mit dem ausgewählten Drucker. Sie akzeptiert private und
  linklokale IPv4-Adressen, fragt keinen DNS-Server und übernimmt aus einer
  gemeldeten Kameraadresse keinen fremden Rechner (`LanGuard.kt`).
- Antwortet der ausgewählte Drucker unter seiner Adresse nicht, sucht Slicy ihn
  in den lokalen Netzen des Smartphones (WLAN, Kabel, eigener Hotspot; nie im
  Mobilfunknetz oder in einem VPN): über seine Meldungen und indem die App die
  anderen Adressen dieser Netze an Port 8883 nach dem Zertifikat des Druckers
  fragt. Andere Geräte im eigenen Netz sehen dabei einen kurzen
  Verbindungsversuch. Zugangscode und Daten gehen erst an das Gerät, das sich
  mit dem Zertifikat des Druckers ausgewiesen hat. Die Suche läuft nur, solange
  die App sichtbar ist (`PrinterAddresses.kt`).
- Die Kamera läuft nur, solange „Live“ sichtbar ist, die App im Vordergrund
  läuft und der Bildschirm eingeschaltet und entsperrt ist. **Slicy speichert
  keine Kamerabilder.** Bei einer kurzen Unterbrechung kann das letzte Bild
  bis zu drei Sekunden lang als „Letztes Bild“ gekennzeichnet stehen bleiben.
- Fehlen für einen laufenden oder pausierten Druck die passenden 3D-Daten,
  kann „3D“ die Druckdatei direkt vom Drucker laden. Eine Kopie und der entpackte
  G-Code liegen nur vorübergehend im privaten Cache. Nach dem Lesen, bei Abbruch
  oder Fehler werden sie entfernt, nach einem Absturz beim nächsten Start.
  Daraus entsteht kein Verlaufseintrag.
- Der Zugangscode und ein gesondert bestätigter Kamera-Fingerabdruck werden
  mit Schlüsseln aus dem Android-Keystore verschlüsselt gespeichert. Ist kein
  Schlüssel verfügbar, bleiben neue Zugangsdaten nur für diese Sitzung erhalten.
  Ältere, nur in Base64 gespeicherte Codes verschlüsselt Slicy beim Einlesen
  oder entfernt sie aus der Datei, falls das Verschlüsseln fehlschlägt.
  Beim Entfernen des letzten Druckers mit einer Seriennummer vergisst Slicy auch
  die Bestätigung für dessen Kamera. Die privaten App-Daten einschließlich des
  Verlaufs sind vom Android-Backup und von der Geräteübertragung ausgenommen.
- Android verlangt die Berechtigung „Internet“ auch für das Heimnetz. Mit dem
  Netzwerkstatus führt die App die Verbindung zum Drucker über das WLAN, auch
  wenn mobile Daten eingeschaltet sind und das WLAN kein Internet hat. Multicast
  braucht sie für die Suche. Ab Android 17 kann sie zusätzlich nach dem Zugriff
  auf das lokale Netzwerk fragen. Vordergrunddienst, Benachrichtigung und Wachhaltesperre dienen
  dem Slicen und Senden, wenn die App im Hintergrund ist.
- Die Slicing-Engine bindet keine Socket-Funktionen ein. Die Adressen eines
  Simulationsdienstes aus dem Quellcode von Bambu Studio stehen als ungenutzter
  Text in der Bibliothek. Nur der **Bau** der App braucht Internetzugriff zum
  Herunterladen von Werkzeugen, Quellcode und Abhängigkeiten.

## Grenzen

- Slicy unterstützt den Filamentdruck. Laser- und Schneidmodul, Werkzeuge zum
  Zerschneiden von Modellen und zum Bearbeiten von Modifiern sowie das manuelle
  Bewegen der Achsen oder Einstellen der Temperaturen fehlen.
- Für ein Projekt gilt ein gemeinsames Druckprofil. Abweichende Optionen einzelner
  Platten aus einer 3MF-Datei siehst du beim Öffnen hinter ⓘ. Slicy übernimmt sie
  nicht. Die Düsengröße gilt für alle Hotends. Ein Filament, das die zugeordnete
  Düse nicht drucken kann, verhindert das Slicen. Schalte Stützen ein, damit
  erzwungene Stützen wirken. Bei zufälliger Nahtposition kann die Naht trotz
  Markierungen anders liegen.
- Slicy behält das Profil beim Neustart. Wenn Android die App beendet, kann ein
  ungesichertes Projekt verloren gehen. Eine gespeicherte Druckdatei ist kein
  vollständiger Ersatz für das ursprüngliche Projekt.
- Der STEP-Import unterstützt weder CAD-Farben noch Verweise auf externe
  Bauteildateien. Die umgewandelten Daten dürfen höchstens 128 MiB und vier
  Millionen Dreiecke umfassen. Bei großen Modellen kann die Qualität „Grob“
  helfen. Falls eine andere App Slicy nicht für „Öffnen mit“ anbietet, verwende
  „Dateien“ → „Datei öffnen“.
- Bei unbekanntem Druckermodell bleibt der Start gesperrt. Für Drucker mit
  Düsenwechsler (H2C, H3C, P3C) muss die Düsenzuordnung zur Platte geklärt sein.
  Bleibt die erforderliche Bestätigung aus, startet Slicy den Auftrag nicht.
  Gerade diese Modelle sind an echter Hardware noch nicht erprobt.
- Manche Drucker geben Dateien aus dem internen Speicher nicht frei. Auch bei
  mehrdeutigen Dateinamen oder fehlenden Angaben zur Platte kann die 3D-Ansicht
  unvollständig sein. Die Kamera braucht einen verschlüsselten Zugang, bei Video
  außerdem einen geeigneten Decoder auf dem Telefon. Manche Kameras lassen nur
  eine Liveansicht gleichzeitig zu.
- Für die 3D-Ansicht lädt Slicy Druckdateien bis **200 MiB** automatisch. Darüber
  fragt es nach. Meldet der Drucker keine Größe, stoppt die Übertragung an dieser
  Grenze und beginnt nach Bestätigung neu. Die Obergrenzen sind **1 GiB** pro
  Download und **256 MiB** für den G-Code der Platte. Auf dem Telefon müssen
  zusätzlich 16 MiB frei bleiben. Du kannst das Laden abbrechen, der Druck läuft
  weiter.
- Slicen, Malen, STEP-Import und die Anzeige langer Druckbahnen brauchen Zeit
  und Arbeitsspeicher. Für das Einlesen von G-Code rechnet Slicy mit dem
  16-Fachen der Dateigröße. Bei vielen Kreisbögen kann das zu wenig sein.
  Bei knappem Speicher kann Slicy auch kleinere Dateien ablehnen.
  Die 3D-Ansicht gibt nachgeladene Druckbahnen beim Auftragswechsel,
  am Druckende oder nach 30 Sekunden außerhalb der Ansicht frei.

## Der Verlauf

Slicy zeigt die neuesten **200 Aufträge** mit Drucker, Zeit, Platte, Schätzung,
Ergebnis und, falls vorhanden, einem Vorschaubild der Platte. „Erneut senden“
verwendet die damals gestartete Platte. Die Spulen und gegebenenfalls die
Düsenzuordnung prüft Slicy erneut. „Löschen“ und „Verlauf leeren“ entfernen
die Daten auf dem Telefon. Dateien auf dem Drucker bleiben erhalten.

Im privaten Speicher (`files/history/`) hat jeder Auftrag ein Verzeichnis.
Die Grenzen legt `core/history/JobStore.kt` fest.

| Datei | Inhalt und Grenze |
| --- | --- |
| `job.json` | Angaben zum Auftrag, JSON-Format 1 |
| `thumbnail.png` | Bild aus `Metadata/plate_<n>.png` der Druckdatei, höchstens 1 MiB |
| `print.gcode.3mf` | Bis zu 5 Druckdateien, zusammen höchstens 500 MiB |
| `scene.bin` und `scene_<n>.bin` | 3D-Daten der gestarteten und gegebenenfalls weiterer Platten, zusammen höchstens 300 MiB für den ganzen Verlauf |

Druckdateien und 3D-Daten werden getrennt vom neuesten Auftrag an gezählt.
Innerhalb eines Auftrags hat die gestartete Platte Vorrang. Passt eine Datei
nicht mehr ins jeweilige Budget, entfallen sie und die älteren Dateien dieser
Art. Der Eintrag selbst bleibt erhalten. Fehlen die 3D-Daten, steht an ihrer
Stelle das Bild der Platte, sofern es vorhanden ist.

Die 3D-Ansicht unter „Drucker“ verwendet die gespeicherten Daten nur für den
passenden Auftrag. Druckt der Drucker eine andere Platte derselben Datei und nennt
dabei den Auftrag oder die Datei, zeigt Slicy diese Platte aus ihren eigenen
gespeicherten 3D-Daten. Fehlen diese, versucht Slicy, die Druckbahnen der Platte
vom Drucker zu laden.

Die App sichert die Druckdatei schon beim Hochladen, je nach Dateisystem als
harten Link oder Kopie. Nimmt der Drucker den Auftrag nicht an, verwirft Slicy
die Kopie. Ein neu gesendeter Auftrag zählt mit seinen Dateien erneut. Slicy
schreibt neue Einträge zunächst in `.new-<id>/` und benennt sie nach Abschluss
um. Reste unvollständiger Schreib- und Löschvorgänge räumt die App beim nächsten
Start auf. Unlesbare Einträge überspringt sie. Diese zählen nicht zu den Grenzen
und bleiben bis „Verlauf leeren“ liegen.

### Wie Slicy das Ergebnis erkennt

Slicy folgt den Meldungen des verbundenen Druckers. Pro Seriennummer verfolgt die
App den neuesten offenen Auftrag. Ein neuer Start setzt ältere offene Aufträge
dieses Druckers auf „Unbekannt“.

- Stimmen Auftragsnummer und Drucker überein, erkennt Slicy den Auftrag auch
  nach einer langen Pause. Solange der Drucker ihn mit dieser Nummer weiterhin
  als aktiv meldet, läuft die Schätzung nicht ab. Nach einem Verbindungsabbruch
  bleiben mindestens fünf Minuten zum Wiederverbinden. Eine eindeutige Nummer
  kann auch nach einem Neustart einen nur wegen Zeitablaufs als „Unbekannt“
  markierten Auftrag wieder zuordnen.
- Fehlt die Nummer, kann der Name des Auftrags oder der Datei helfen. Diese
  Zuordnung gilt ab dem Senden für die doppelte geschätzte Druckzeit plus
  24 Stunden. Gleiche Namen können mehrdeutig sein. In den ersten fünf Minuten
  nach dem Start ignoriert Slicy unpassende Meldungen zum vorherigen Auftrag.
- **Fertig** meldet der Drucker oft noch nach dem Wiederverbinden. Für
  **Abgebrochen** zählt ein Stopp aus der App in den letzten zehn Minuten
  oder ein zum Auftrag gehörender Abbruch-Code. Ein alter Hinweis vom vorherigen
  Druck hat keinen Vorrang vor einem neuen Fehler des Auftrags.
- **Fehlgeschlagen** gilt bei einem eigenen Fehlercode oder wenn Slicy den
  Fehlschlag während der Verbindung gesehen hat. Ohne eigenen Fehlercode kann
  eine frische Abbruchmeldung das Ergebnis noch eine Minute lang korrigieren.
  Hat Slicy das Ende verpasst und reichen die Angaben nicht aus, bleibt es
  bei **Unbekannt**.

## Stand der Prüfung

Vor Version 2.2.0 haben acht spezialisierte Agenten die ganze App unabhängig
voneinander geprüft. Alle Befunde, die Korrekturen und die offenen Punkte stehen
im [Prüfbericht 2.2.0](docs/pruefbericht-2.2.0.md).

Slicy 2.2.0 hat **alle 1375 automatisierten Tests bestanden**: 694 App-Tests,
492 Netzwerktests und 189 Engine-Tests, keiner wurde übersprungen. Die App-Tests
umfassen auch die 3D-Darstellung und die Prüfung der Infoboxen auf Deutsch und
Englisch.

Version 2.2.1 ändert nur das Bild oben auf der Seite „Über die App“. Dafür liefen
ein neuer Test, der das Bild auf der Seite mit dem App-Icon vergleicht, die drei
Tests, die diese Seite zeigen, und Android Lint. Alles ist bestanden.

- Die Tests der Engine slicen Modelle auf dem PC und prüfen die erzeugten
  Druckdateien. Für STEP gibt es auch Tests mit dem statisch gelinkten
  Android-Kommandozeilenprogramm für ARM64 unter QEMU.
- Die Netzwerktests verwenden aufgezeichnete Statusmeldungen mehrerer
  Druckerfamilien und lokale Stellvertreter für MQTT, FTPS und die Kameras.
  Sie prüfen auch TLS, Zertifikatswechsel und Verbindungsabbrüche.
- Robolectric führt die App auf dem PC aus. Die Tests öffnen Dateien, malen,
  slicen, senden und verfolgen Drucke. Sie prüfen die deutschen und englischen
  Infoboxen und zeichnen 3D-Ansichten über Mesa. Für H.264 und H.265 prüft
  FFmpeg die Daten, die die App an den Videodecoder übergibt.
- Zur Prüfung gehören Android Lint, der Abgleich der APK mit Android 9,
  die Berechtigungen und die Kontrolle der nativen Bibliothek auf
  Netzwerkfunktionen. Einzelheiten stehen im [Prüfbericht 2.2.0](docs/pruefbericht-2.2.0.md)
  und in [den früheren Prüfberichten](docs/next-steps/reports/).

Beim Test auf dem PC brauchte der Start der Engine samt Laden des Katalogs
mit allen 16 Druckermodellen rund 0,4 Sekunden und bis zu 121 MB Speicher.
Mit den H2D-Profilen allein waren es rund 0,05 Sekunden und 33 MB. Die
ARM64-Bibliothek ist unter anderem durch den STEP-Import von 15,9 MB in
Version 1.0.0 auf 33,4 MB in Version 2.2.0 gewachsen.

**Für die automatischen Tests standen weder ein echtes Telefon noch ein echter
Drucker zur Verfügung.** Auf echter Hardware lief bisher nur Version 2.1.0, auf
einem Telefon an einem H2D: Dashboard, Kamerabild und 3D-Ansicht eines laufenden
Drucks funktionierten dort. Für die anderen 15 Modelle und für alle übrigen
Funktionen gibt es keine Bestätigung am Gerät.

Am Gerät zu prüfen bleiben Startzeit und Speicherbedarf mit allen Profilen,
Geschwindigkeit der 3D-Ansicht, Touch-Bedienung, STEP-Isolierung unter Android
sowie Videoausgabe über `MediaCodec` und Latenz auf anderen Telefonen. Auf
Druckerseite sind das vor allem Firmware, Kalibrierung und Hotend-Auswahl,
Speicherorte der Druckdateien, Kamera-Zertifikate und der tatsächliche Druck.
Beginne mit einem kleinen Teil und bleibe beim ersten Druck dabei.

## Aufbau

| Verzeichnis | Inhalt |
| --- | --- |
| `app/` | Android-App in Kotlin mit Jetpack Compose und OpenGL ES 3.0, Verlauf, STEP-Dienst und Kameradarstellung |
| `engine/` | Kotlin-Datenmodelle und JNI-Anbindung der Slicing-Engine |
| `printerlink/` | Druckersuche, MQTT, FTPS, JPEG, RTSPS und Zertifikatsprüfung |
| `native/` | C++-Anbindung von libslic3r und Open CASCADE Technology (OCCT), Patches, Build-Skripte und STEP-Beispiele |
| `scripts/` | Android-SDK einrichten, Stellvertreter-Drucker starten, APK prüfen |
| `docs/next-steps/` | Entwicklungsnotizen, Aufgaben und Berichte zu den einzelnen Schritten |

Slicy verwendet den Slicer-Kern von Bambu Studio `v02.09.02.65`.
`native/patches/bambustudio-headless.patch` ermöglicht den Bau ohne
Desktop-Oberfläche. Der STEP-Import nutzt OCCT 7.6.0 in einem eigenen,
isolierten Android-Prozess. Die fertige Bibliothek
`app/src/main/jniLibs/arm64-v8a/libslicy.so` und das Profilpaket
`app/src/main/assets/engine-resources.zip` samt Versionsdatei liegen im
Repository. So kannst du die APK ohne erneuten Bau der Engine erstellen.

## Selbst bauen

Für die APK brauchst du Linux, ein JDK 21, `curl` und `unzip`. Führe die
Befehle im Projektverzeichnis aus.

```sh
export ANDROID_HOME="$HOME/android-sdk"
scripts/setup-android-sdk.sh --without-ndk
./gradlew :app:assembleRelease
```

Die APK liegt unter `app/build/outputs/apk/release/app-release.apk`.
Gradle liest für die Signatur die Datei `keystore.properties` im
Projektverzeichnis. So gibst du darin deinen eigenen Schlüssel an.

```properties
storeFile=signing/slicy-release.jks
storePassword=…
keyAlias=slicy
keyPassword=…
```

Ohne diese Datei verwendet der Release-Build den Debug-Schlüssel. Bewahre
deinen Signaturschlüssel für spätere Updates sicher auf und halte ihn ebenso
wie die Passwörter aus dem Repository heraus.

### Die Engine neu bauen

Dafür brauchst du auch das NDK, Git, CMake, Ninja, einen C++-Compiler,
Make, Python 3 und die üblichen Werkzeuge zum Entpacken und Patchen.
Plane für den ersten Bau etwa eine Stunde oder mehr ein. Zusammen belegten
Quellen und Build-Verzeichnisse für Linux und Android bei der Prüfung rund
5 GiB in `native/.work/`. Das Android-SDK samt NDK, Gradle und dessen Cache
kommen hinzu. Mit `JOBS` kannst du den Arbeitsspeicherbedarf begrenzen.

```sh
export ANDROID_HOME="$HOME/android-sdk"
export JOBS=2
scripts/setup-android-sdk.sh
native/scripts/fetch-sources.sh
native/scripts/build-android-deps.sh
native/scripts/build-android.sh
python3 native/scripts/bundle-resources.py native/.work/src/BambuStudio/resources \
    native/.work/resources --zip app/src/main/assets/engine-resources.zip
./gradlew :app:assembleRelease
```

`build-android.sh` und `build-host.sh` rufen für STEP automatisch
`native/scripts/build-occt.sh android` bzw. `native/scripts/build-occt.sh host`
auf. Der erste OCCT-Bau braucht mit zwei parallelen Prozessen ungefähr
20 Minuten je Plattform. Fertige Bibliotheken werden wiederverwendet.
Das vollständige Profilpaket enthält 2874 Dateien, darunter `printer_ids.json`.

## Tests

### Engine und App auf dem PC

Die nötigen Linux-Pakete stehen am Anfang von `native/scripts/build-host.sh`.
Nach `fetch-sources.sh` kannst du die PC-Version der Engine mit JNI und
Kommandozeilenprogramm bauen. Ohne `--zip` erzeugt das Python-Skript nur den
Ressourcenordner für die Tests.

```sh
JOBS=2 native/scripts/build-host.sh
python3 native/scripts/bundle-resources.py native/.work/src/BambuStudio/resources \
    native/.work/resources
./gradlew :engine:test \
    -PslicyHostLib="$PWD/native/.work/build/host" \
    -PslicyResources="$PWD/native/.work/resources" \
    -PslicyStepSamples="$PWD/native/tests/data/step"
```

`-PslicyCli=<Datei>` wählt ein anderes passendes `slicy_cli`, das standardmäßig
neben der PC-Bibliothek liegt. `-PslicyModels=<Ordner>` ist der optionale Pfad
für zusätzliche Testmodelle. Für die STEP-Prüfung unter QEMU gib zusätzlich
`-PslicyArmCli="$PWD/native/.work/build/android-arm64-v8a/slicy_cli"` und
`-PslicyQemu=qemu-aarch64` an. Ohne den zweiten Schalter sucht Gradle nach
`qemu-aarch64-static`.

### Netzwerk, Kamera und 3D

Der Stellvertreter braucht **einen abgeschotteten Wegwerf-Container** mit
Root-Rechten, `iproute2`, `mosquitto` samt `mosquitto_passwd`, `vsftpd` und
OpenSSL. Das Skript legt einen lokalen Benutzer an und stellt Dienste mit
bekannten Test-Zugangsdaten bereit. Halte den Container vom normalen LAN
getrennt. Die Kameratests brauchen zusätzlich `ffmpeg` und `ffprobe` mit
Unterstützung für H.264 und H.265.

Für die 3D-Tests brauchst du Mesa mit EGL und OpenGL ES 3.0, unter Ubuntu
etwa `libegl1`, `libegl-mesa0`, `libgles2` und `libgl1-mesa-dri`. Die Shader
prüft `glslangValidator` aus `glslang-tools`. Mit `SLICY_GL_RIG=required`
schlägt die Prüfung bei fehlender Grafikunterstützung fehl. Die App-Tests
starten pro Testklasse eine eigene JVM mit bis zu 3 GiB Heap.

Die aufgezeichneten Druckermeldungen stammen aus `greghesp/ha-bambulab`,
Stand `aa4c92462011321c9e3194f5c105cd100f93d1af`. Setze `SAMPLES` auf den
Ordner `custom_components/bambu_lab/pybambu/mock_data` mit den
`MOCK-*.json`-Dateien. Die beiden Testläufe benutzen denselben Drucker und
müssen nacheinander laufen.

```sh
SAMPLES=/srv/ha-bambulab/custom_components/bambu_lab/pybambu/mock_data
ip addr add 192.168.77.1/32 dev lo
LAN_HOST=192.168.77.1 MQTT_PORT=8883 FTP_PORT=990 \
    scripts/lan-testserver.sh start /srv/slicy-lan
./gradlew :printerlink:test \
    -PprinterlinkIt=/srv/slicy-lan/it.properties \
    -PprinterlinkSamples="$SAMPLES"
SLICY_GL_RIG=required ./gradlew :app:testDebugUnitTest \
    -PslicyHostLib="$PWD/native/.work/build/host" \
    -PslicyLan=/srv/slicy-lan/it.properties \
    -PslicySamples="$SAMPLES" \
    -PslicyStepSamples="$PWD/native/tests/data/step" \
    -PslicySampleProject="$PWD/native/.work/src/BambuStudio/resources/calib/filament_flow/flowrate-test-pass1.3mf" \
    -PslicyShots=/srv/slicy-shots
scripts/lan-testserver.sh stop /srv/slicy-lan
```

`slicyShots` legt Bildschirmfotos der Testabläufe ab. Ohne Engine,
Stellvertreter oder Beispieldaten werden die jeweils davon abhängigen Tests
übersprungen. Die XML-Berichte stehen in `<Modul>/build/test-results/`.

### Die APK prüfen

Für den Abgleich mit Android 9 braucht das Prüfskript zusätzlich die
SDK-Plattform 28.

```sh
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platforms;android-28"
./gradlew :app:lintDebug :app:assembleDebug :app:assembleRelease
python3 scripts/check-android-api.py app/build/outputs/apk/debug/app-debug.apk
apk=app/build/outputs/apk/release/app-release.apk
python3 scripts/check-android-api.py "$apk"
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs "$apk"
"$ANDROID_HOME/build-tools/35.0.0/zipalign" -c -P 16 4 "$apk"
```

## Lizenz

Slicy steht unter der **GNU Affero General Public License, Version 3**
([LICENSE](LICENSE)), wie Bambu Studio. Die Bestandteile und ihre Lizenzen
nennt [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Beide Texte zeigt
die App unter „Profil“ → „Über die App“. Wer die App weitergibt, muss den
zugehörigen Quelltext mit anbieten. Er liegt in diesem Repository.

„Bambu Lab“, „Bambu Studio“ und die Modellnamen sind Bezeichnungen ihrer
jeweiligen Inhaber.
