# Prüfbericht Slicy 2.2.0

Stand: 21. Dezember 2026. Geprüft wurde der Stand von Version 2.1.1 (Commit `626f261`)
mit allen Arbeiten von Fable, Opus 5.5 und Codex. Behoben wurde im Branch
`claude/brave-bell-7lvphu`; das Ergebnis ist Version 2.2.0.

## Kurz gesagt

- Acht spezialisierte Prüf-Agenten haben den Code der ganzen App unabhängig voneinander
  gelesen und mit deinen Anforderungen und der Dokumentation verglichen. Sie meldeten
  62 Befunde. 6 davon betrafen einen Fehler, den ein anderer Prüfer schon gemeldet
  hatte; es bleiben **56 verschiedene Fehler**.
- **50 sind behoben, 4 teilweise behoben, 2 offen.** Jeder Befund wurde vor der
  Korrektur am Code nachgeprüft, und zu jeder Korrektur am Code gehört ein Test.
- Von den 4 schweren Fehlern sind 4 behoben. Der schlimmste: Wer am Ende des
  Hochladens auf «Abbrechen» tippte, bekam trotzdem einen Druck.
- Echte Abstürze fanden die Prüfer nur in Randfällen (Schichthöhe 0, Speichermangel beim
  Übergeben grosser Modelle). Meist tat die App still das Falsche: Pausen und Farbwechsel aus
  Bambu-Studio-Projekten gingen verloren, eine überschriebene Datei blieb beschädigt, eine
  intakte Verbindung wurde von der App selbst getrennt.
- Spuren der Arbeit mehrerer Agenten: übrig gebliebener, nicht mehr genutzter Code
  (privacy-09), veraltete Entwicklernotizen (privacy-06) und verschiedene Wörter für dieselbe
  Sache (ux-09). Alles behoben. Zwei Funktionen, die zwei Agenten unabhängig geschrieben
  hatten, rechnen gleich. Widersprüche, die das Verhalten ändern, fanden die Prüfer nicht.
- Datenschutz: Die App spricht weiterhin nur mit deinem Drucker im Heimnetz. Es gibt keinen
  fremden Server, keine Analyse und keine Absturzberichte. Die Prüfer fanden kleine Lücken:
  Beim Start fragte eine mitgelieferte Bibliothek die Google-Play-Dienste nach einer
  Emoji-Schrift (geschlossen), die Druckersuche lief auch in VPN-Tunnel (weitgehend
  geschlossen), und eine Berechtigung brauchte nichts (entfernt).
- Neu in 2.2.0 sind ausserdem dein neues App-Icon und ein Schalter für die Druckerlampe.
- Was echte Hardware braucht, konnte nicht geprüft werden: Ausser deinem H2D stand kein
  Drucker zur Verfügung, und kein Smartphone. Was du zuerst ausprobieren solltest, steht am
  Schluss.

## Wie geprüft wurde

1. **Prüfung.** Je ein Agent pro Bereich: Druckerkommunikation, Kamera, Slicing-Engine,
   Mal-Werkzeuge und STEP, App-Kern, Bedienung, 3D-Darstellung, Datenschutz mit Lizenzen
   und Dokumentation. Sie lasen den Code, verglichen ihn mit Bambu Studio, ha-bambulab und
   bambuddy und liessen Werkzeuge laufen: die Engine für alle Druckermodelle, den Statusleser
   über aufgezeichnete Meldungen echter Drucker, eine Analyse der fertigen APK. Jeder hielt
   auch fest, was er in Ordnung fand und was er nicht prüfen konnte.
2. **Behebung.** Acht Arbeitspakete, bearbeitet von Agenten in getrennten
   Arbeitsbereichen; ein weiterer Agent ergänzte Lizenztexte und Anleitung. Jeder Befund
   wurde zuerst am Code nachgeprüft und erst dann behoben. Zu jeder Korrektur am Code gehört
   ein Test; wo es ging, lief er auch gegen den alten Code und schlug dort fehl.
3. **Gegenprüfung.** Zwei weitere Agenten haben die Korrekturen der Druckerkommunikation und
   des App-Kerns unabhängig nachgelesen. Was sie fanden, ist ebenfalls behoben. Die übrigen
   Korrekturen (Slicing-Engine, Mal-Werkzeuge, Bedienung, 3D-Darstellung, Lizenzen und
   Anleitung) und meine Nacharbeiten nach dem Zusammenführen sind durch Tests abgesichert,
   aber von keinem weiteren Agenten nachgelesen.
4. **Schlussprüfung.** Alle automatischen Tests, Lint, die Engine für alle 16 Modelle auf dem
   PC und als Android-Version im ARM-Emulator, ein Mitschnitt des Netzwerkverkehrs gegen einen
   nachgebauten Drucker und die Prüfung der fertigen APK (Inhalt, Berechtigungen, Signatur).

## Ergebnis nach Bereichen

| Bereich | Befunde | behoben | teilweise behoben | offen |
|---|---:|---:|---:|---:|
| Druckerkommunikation | 7 | 7 | 0 | 0 |
| Kamera | 3 | 1 | 0 | 2 |
| Slicing-Engine | 10 | 10 | 0 | 0 |
| Mal-Werkzeuge und STEP-Import | 6 | 5 | 1 | 0 |
| App-Kern: Dateien, Hintergrunddienst, Verlauf | 12 | 11 | 1 | 0 |
| Bedienung | 9 | 8 | 1 | 0 |
| 3D-Darstellung und Druckfortschritt | 3 | 3 | 0 | 0 |
| Datenschutz, Lizenzen und Dokumentation | 6 | 5 | 1 | 0 |
| **Zusammen** | **56** | **50** | **4** | **2** |

Gezählt ist jeder Fehler einmal, auch wenn ihn zwei Prüfer gemeldet haben.

## Alle Befunde

Schweregrad: **schwer** heisst, ein Druck, eine Datei oder die Verbindung konnte ohne Warnung falsch ausgehen. **mittel** heisst, eine Funktion arbeitete falsch oder unnötig langsam. **gering** heisst, ein seltener Fall, ein Schönheitsfehler oder eine Lücke in der Dokumentation.

### Druckerkommunikation

**net-01** · schwer · **behoben**  
Problem: Abbrechen am Ende des Hochladens wurde ignoriert: Der Druck startete trotzdem.  
Korrektur: Ein Abbruch gilt jetzt bis zu dem Moment, in dem der Startbefehl hinausgeht. Danach startet nichts, und die eben hochgeladene Datei wird vom Drucker wieder gelöscht.

**net-02** · schwer · **behoben**  
Problem: Meldete sich ein verbundener Drucker 60 bis 75 Sekunden lang nicht, trennte die App ihre eigene, intakte Verbindung. Lief gerade ein Upload, endete er mit «Druckereinrichtung geändert», und der Auftrag startete nicht.  
Korrektur: Die App schickt einem stillen Drucker jetzt nach 15 Sekunden ohne Meldung ein kurzes Lebenszeichen (MQTT-Ping) und gibt eine intakte Verbindung nicht mehr selbst auf. Ein Drucker, der normal meldet wie der H2D, bekommt genau dasselbe wie vorher. Wie bei bambuddy wird eine Verbindung erst nach 90 Sekunden ohne jede Meldung neu aufgebaut, aber nie, während eine Datei übertragen wird oder ein Auftrag startet.  
Was bleibt: Ob ein echter Drucker auf den Ping antwortet, während er still ist, ist an Hardware nicht geprüft. Ein Drucker, der nie etwas meldet, wird etwa alle 92 Sekunden neu verbunden.

**net-03** · mittel · **behoben**  
Problem: Nahm der Drucker beim Hochladen keine Daten mehr an (ausgeschaltet, WLAN weg), liess sich das Hochladen weder abbrechen, noch endete es von selbst.  
Korrektur: Abbrechen beendet ein stehendes Hochladen jetzt innert weniger Sekunden. Nimmt der Drucker zwei Minuten lang keinen weiteren Datenblock an, gibt die App von selbst auf.  
Was bleibt: Antwortet der Drucker gar nicht mehr, kann ein Teil der Datei auf seinem Speicher bleiben. Ein Drucker, der weniger als etwa 550 Byte pro Sekunde annimmt, wird ebenfalls aufgegeben.

**net-04** · gering · **behoben**  
Problem: Nach 32 Antworten des Druckers in einer Sitzung sah die App die Antwort auf den Startbefehl nicht mehr.  
Korrektur: Die App erkennt die Antwort auf den Startbefehl jetzt auch nach vielen Antworten in einer Sitzung. Ein abgelehnter Druck wird sofort mit dem Grund des Druckers gemeldet statt nach zweieinhalb Minuten als «keine Antwort».

**net-05** · gering · **behoben**  
Problem: Brach die Verbindung ab, während die App auf eine Bestätigung des Druckers wartete, galt die Meldung als bestätigt.  
Korrektur: Ein Verbindungsabbruch zählt nicht mehr als Bestätigung. Danach versucht die App es nach 2, 4 und 8 Sekunden erneut statt endlos alle 2 Sekunden.

**net-06** · gering · **behoben**  
Problem: Bei einem von Hand bestätigten Zertifikat wurde eine vertippte Seriennummer als funktionierend gespeichert. Das Dashboard blieb danach ohne Hinweis leer.  
Korrektur: Bei einem von Hand bestätigten Zertifikat wartet die Prüfung vor dem Speichern bis 15 Sekunden auf die erste Meldung unter dieser Seriennummer. Kommt keine, weist die App auf eine vertippte Seriennummer hin.

**net-07** · gering · **behoben**  
Problem: Beendete der Drucker einen Upload nach dem letzten Byte mit einem Fehler, blieb die abgeschnittene Datei auf seinem Speicher, und die App zeigte den Grund des Druckers nicht an.  
Korrektur: Die App zeigt jetzt den Grund des Druckers («Der Drucker konnte die Datei nicht speichern») und löscht die abgeschnittene Datei.  
Was bleibt: Hier tut die App etwas mehr als bambuddy: Sie schickt einen Löschbefehl für genau die Datei, die sie eben geschrieben hat. Denselben Befehl schickt sie schon vor jedem Hochladen.

### Kamera

**camera-01** · gering · **offen**  
Problem: Bei Druckern mit Videostrom verschwindet das Livebild kurz («Verbinde mit Kamera …»), wenn die Ansicht wechselt, etwa beim Ein- und Ausschalten des Vollbilds.  
Korrektur: Nicht geändert, weil die Live-Kamera nach deiner Vorgabe unverändert bleiben soll.  
Was bleibt: Das Livebild baut sich beim Wechsel ins Vollbild und zurück kurz neu auf.

**camera-02** · gering · **behoben**  
Problem: Nach einer abgelehnten TLS-Neuaushandlung wartete ein länger laufender Stream 1 Sekunde, statt sich wie vorgesehen sofort neu zu verbinden.  
Korrektur: Nach einer abgelehnten Neuaushandlung verbindet sich die Kamera jetzt auch bei einem länger laufenden Stream sofort neu. Sonst ist an der Kamera nichts geändert, kein Byte und nichts am Lesen des Streams.  
Was bleibt: Ob ein H2D so spät neu aushandelt, ist nicht bekannt; an einem Drucker nicht ausprobiert.

**camera-03** · gering · **offen**  
Problem: Die Vollbild-Kameraansicht hält den Bildschirm nicht wach. Die Bildschirmsperre des Smartphones beendet das Livebild.  
Korrektur: Nicht geändert, weil die Live-Kamera nach deiner Vorgabe unverändert bleiben soll.  
Was bleibt: Im Vollbild schaltet sich der Bildschirm nach der eingestellten Zeit aus, und das Livebild endet. Abhilfe: Bildschirm-Zeitlimit des Smartphones verlängern.

### Slicing-Engine

**engine-01** · schwer · **behoben**  
Problem: Pausen, Filamentwechsel und eigener G-Code auf einer bestimmten Schicht gingen beim Öffnen eines Bambu-Studio-Projekts ohne Hinweis verloren.  
Korrektur: Pausen und Filamentwechsel, die ein Projekt auf bestimmten Schichten plant, bleiben jetzt bei ihrer Platte und werden wie in Bambu Studio gedruckt. Der Importdialog sagt, wenn einer weggelassen werden muss.  
Was bleibt: Eigener G-Code auf einer Schicht wird weiterhin nicht übernommen; der Importdialog weist jetzt darauf hin. Die App hat keinen Editor für diese Einträge, und beim Verschieben eines Objekts auf eine andere Platte wandern sie nicht mit. Nicht mit einer Datei aus Bambu Studio am PC verglichen: Bitte ein solches Projekt zuerst mit einem kleinen Teil am H2D ausprobieren.

**engine-02** · schwer · **behoben** (auch gemeldet als core-01)  
Problem: «Datei speichern» über eine bestehende, längere Datei kürzte diese nicht. Die gespeicherte Druckdatei war beschädigt (ab Android 10).  
Korrektur: Die App leert die gewählte Datei jetzt, bevor sie schreibt. Zusätzlich öffnet sie zuerst die Quelle und erst danach das Ziel, damit eine fehlende Quelle keine bestehende Datei leert.  
Was bleibt: Mit der Dateiauswahl eines echten Smartphones nicht ausprobiert.

**engine-03** · mittel · **behoben**  
Problem: Einstellungen wurden nicht auf ihren zulässigen Bereich geprüft. Schichthöhe 0 wurde angenommen und gespeichert; das nächste Slicen verbrauchte den ganzen Speicher, auch nach jedem Neustart.  
Korrektur: Schichthöhe 0, erste Schicht 0, maximale Volumengeschwindigkeit 0 und ähnliche unmögliche Werte werden jetzt wie in Bambu Studio mit «Ausserhalb des erlaubten Bereichs» abgelehnt. Ein falscher Wert, den eine ältere Version gespeichert hat, blockiert den Start nicht mehr; er wird mit dem bestehenden Hinweis verworfen.  
Was bleibt: Wie in Bambu Studio sind sehr kleine positive Schichthöhen (etwa 0,0001 mm) weiterhin erlaubt; das Slicen dauert dann sehr lange, lässt sich aber abbrechen.

**engine-04** · mittel · **behoben**  
Problem: Bei mehreren Platten schrieb jede Änderung die ganze Druckdatei neu. Das Slicen einer Platte schrieb sie zweimal.  
Korrektur: Bei mehreren Platten schreibt die App die Druckdatei nicht mehr nach jeder einzelnen Änderung neu (gemessen: 1,4 bis 2,2 Sekunden pro Verschieben), und «Diese Platte slicen» schreibt sie nur noch einmal. Muss die Datei beim Wechsel auf eine geslicte Platte nachgeschrieben werden, zeigt die App jetzt «Druckdatei wird geschrieben».

**engine-05** · mittel · **behoben**  
Problem: Das Zurücksetzen einer Einstellung schrieb den Standardwert der angezeigten Düsenart in alle Düsenarten. Auf H2D, H2D Pro, X2D und H2C mit gemischten Hotends druckte die andere Düse mit falschen Werten, die als unverändert angezeigt wurden.  
Korrektur: Auf Druckern mit zwei Hotend-Arten bekommt beim Zurücksetzen einer Einstellung wieder jede Hotend-Art ihren eigenen Wert (vorher etwa 500 statt 200 mm/s für das Standard-Hotend).

**engine-06** · mittel · **behoben**  
Problem: A1 mini, A1 und A2L zeigten bei jedem Slicen die Zeitraffer-Warnung, obwohl der Zeitraffer ausgeschaltet war.  
Korrektur: Wie in Bambu Studio stehen diese Warnung und die zum flüssigen Zeitraffer ohne Reinigungsturm jetzt auf der Sendeseite unter dem Zeitraffer-Schalter, und nur, solange er eingeschaltet ist. Alle anderen Warnungen bleiben unter dem Ergebnis.  
Was bleibt: Ein aus dem Verlauf erneut gesendeter Auftrag hat keine Warnungen gespeichert; dort erscheint keine Zeitraffer-Warnung.

**engine-07** · gering · **behoben**  
Problem: Nach dem Abbrechen von «Alle slicen» wirkten die fertigen Platten gesliced, liessen sich aber nicht senden oder speichern. Dazu erschien der falsche Hinweis «Zu wenig Speicher für die Vorschau».  
Korrektur: Nach dem Abbrechen von «Alle slicen» lassen sich die fertigen Platten speichern und senden. Eine vorher fertige Datei wird nicht mehr gelöscht, und die falsche Meldung über fehlenden Speicher erscheint nicht mehr.  
Was bleibt: Trifft der Abbruch das Schreiben ganz am Schluss, dauert er etwas länger, als die Arbeit fertig laufen zu lassen.

**engine-08** · gering · **behoben**  
Problem: «High Flow» wurde bei 13 Modellen auch für 0,2-mm-Düsen angeboten und bewirkte dort stillschweigend nichts.  
Korrektur: Für 0,2-mm-Düsen bietet die App nur noch Hotend-Arten an, die es in dieser Grösse gibt, wie die Menüs von Bambu Studio.

**engine-09** · gering · **behoben**  
Problem: Die Brücke zwischen App und Engine rief nach einer fehlgeschlagenen Speicheranforderung weitere Funktionen auf, obwohl der Fehler noch anstand. Bei Speichermangel konnte das zum Absturz führen.  
Korrektur: Die Brücke zwischen App und Engine hört bei Speichermangel beim ersten Teil auf, der keinen Platz mehr hat, und meldet den Mangel normal.  
Was bleibt: Der Absturz selbst liess sich ohne Android-Laufzeit nicht nachstellen.

**engine-10** · gering · **behoben**  
Problem: Fehlermeldungen, die die Engine selbst schreibt, erschienen nur auf Englisch, auch unter deutschen Titeln.  
Korrektur: Die Fehlermeldungen der Engine («Die Platte ist leer», «Platte 2: nicht geslict» und andere) erscheinen auf einem deutschen Smartphone jetzt auch deutsch.  
Was bleibt: Seltene interne Meldungen der Engine bleiben englisch.

### Mal-Werkzeuge und STEP-Import

**paint-01** · mittel · **behoben** (auch gemeldet als ux-02)  
Problem: «Letztes entfernen» löschte das letzte Filament mit einem Tipp und damit ohne Warnung alle damit gemalten Farben.  
Korrektur: Tippt man in der Filamentliste auf «Letztes entfernen», fragt die App jetzt zuerst, wenn ein Objekt oder bemalte Flächen dieses Filament brauchen. Das ⓘ sagt, was verloren geht. Ein unbenutztes Filament wird weiterhin mit einem Tippen entfernt.

**paint-02** · mittel · **behoben**  
Problem: STEP: Ein einzelner flacher Flächenkörper in der Datei liess den ganzen Import scheitern.  
Korrektur: Eine flache Fläche neben einem druckbaren Teil wird jetzt weggelassen, statt die ganze Datei abzulehnen. Eine Datei ganz ohne druckbaren Körper wird weiterhin abgelehnt.

**paint-03** · mittel · **behoben**  
Problem: STEP: Eine gesunde Umwandlung wurde nach 120 Sekunden ohne Fortschrittsmeldung als fehlgeschlagen gemeldet.  
Korrektur: Der Umwandler meldet sich jetzt alle zwei Sekunden; nur ein wirklich verstummter Umwandler gilt als fehlgeschlagen. Die Umwandlung läuft als Hintergrundaufgabe mit eigener Benachrichtigung («Umwandeln der STEP-Datei …»).  
Was bleibt: Auf einem Smartphone, das Hintergrund-Apps stark drosselt, nicht ausprobiert.

**paint-04** · gering · **behoben**  
Problem: Beim Malen hinterliess der erste Finger einer Zwei-Finger-Geste einen Farbtupfer.  
Korrektur: Ein neuer Pinselstrich wartet, bis sich der Finger wirklich bewegt, 100 ms liegt oder abhebt. Kommt in dieser Zeit ein zweiter Finger dazu, dreht und zoomt die Ansicht, ohne zu malen. Ein Antippen malt weiterhin einen Punkt.  
Was bleibt: Nicht auf einem Smartphone ausprobiert.

**paint-05** · gering · **behoben**  
Problem: STEP: Ein offener Flächenkörper wurde ohne die Warnung, die Bambu Studio gibt, wie ein Volumenkörper importiert.  
Korrektur: Nach einem STEP-Import sagt die App jetzt, wie viele offene Flächen als volle Körper gedruckt werden und wie viele flache Flächen weggelassen wurden. Das ⓘ erklärt, wie man das Modell im CAD-Programm schliesst.  
Was bleibt: Die Meldung nennt Anzahlen, keine Namen.

**paint-06** · gering · **teilweise behoben**  
Problem: Die Kontrolle auf Netzwerkfunktionen prüfte nur die Archive der STEP-Bibliothek, nicht die ausgelieferte Engine-Bibliothek.  
Korrektur: Der Android-Bau prüft die fertige Engine-Bibliothek jetzt vor dem Einbau auf Netzwerk- und Prozessfunktionen und bricht sonst ab. Die Bibliothek von 2.2.0 hat diese Prüfung bestanden.  
Was bleibt: Boost.Log wird weiterhin mit seinem syslog-Teil gebaut. Der Linker wirft diesen Code heraus, und die neue Prüfung stellt das bei jedem Bau sicher.

### App-Kern: Dateien, Hintergrunddienst, Verlauf

**core-02** · mittel · **behoben**  
Problem: Beim Öffnen wurde die ganze Datei ohne Grössengrenze kopiert, bevor ihr Typ geprüft wurde. Das Kopieren liess sich nicht abbrechen.  
Korrektur: Die App prüft jetzt die ersten Bytes einer Datei, bevor sie den Rest kopiert, und lehnt sofort ab, was kein Modell sein kann. Das Fenster «Öffnen …» hat jetzt «Abbrechen».  
Was bleibt: Eine Quelle, die weder liefert noch endet, wird erst verlassen, wenn sie wieder antwortet.

**core-03** · mittel · **teilweise behoben**  
Problem: Die Verbindungen waren nicht an das WLAN gebunden. In einem WLAN ohne Internet konnte der Drucker bei eingeschalteten mobilen Daten unerreichbar sein.  
Korrektur: Die Verbindungen zum Drucker (Status, Dateiübertragung, Kamera, Prüfung beim Hinzufügen) laufen jetzt über das WLAN oder Kabelnetz, in dem der Drucker liegt, auch wenn mobile Daten eingeschaltet sind und das WLAN kein Internet hat. In einem normalen WLAN ändert sich nichts.  
Was bleibt: Nicht auf einem Smartphone ausprobiert. Ist ein VPN aktiv, bindet die App bewusst nichts, damit ein Drucker über VPN erreichbar bleibt. Ein Smartphone könnte die Bindung verweigern; dann verbindet die App wie bisher.

**core-04** · mittel · **behoben** (auch gemeldet als privacy-01)  
Problem: Die mit der Oberflächenbibliothek gelieferte Emoji-Unterstützung fragte bei jedem Start den Schriftanbieter des Systems (Google-Play-Dienste) nach einer Emoji-Schrift.  
Korrektur: Der Startschritt der Emoji-Unterstützung ist abgeschaltet. Die App fragt beim Start keinen Schriftanbieter mehr. Die Texte der App enthalten keine Emoji, sichtbar ändert sich nichts.

**core-05** · mittel · **behoben** (auch gemeldet als ux-01, privacy-07)  
Problem: «Öffnen mit» bot Slicy für OBJ-Dateien nie an und für STL und 3MF nur bei einfachen Dateinamen.  
Korrektur: «Öffnen mit» bietet Slicy jetzt auch für OBJ an, und für STL, 3MF und OBJ mit denselben Namensmustern wie für STEP. Eine Datei, deren Name keine Endung hat, wird jetzt am mitgelieferten Dateityp erkannt.  
Was bleibt: Mit den Dateimanagern eines Smartphones nicht ausprobiert.

**core-06** · gering · **behoben**  
Problem: Schlug ein Senden genau beim Start des Hintergrunddienstes fehl, blieben die Benachrichtigung «Senden …» und die Wachhaltesperre bestehen.  
Korrektur: Endet eine Aufgabe genau beim Start des Hintergrunddienstes, beendet sich der Dienst jetzt selbst. Die Benachrichtigung bleibt nicht mehr stehen, und das Smartphone wird nicht mehr bis zu vier Stunden wach gehalten.

**core-07** · gering · **behoben**  
Problem: Ein anderswo gestarteter Auftrag mit Sonderzeichen im Titel wurde auf dem Drucker unter dem falschen Dateinamen gesucht.  
Korrektur: Die App sucht die Datei jetzt auch unter dem Namen, den der Drucker ihr gibt («Hase 2f Osterhase»), und mit aufgelösten Zeichencodes wie «&amp;». Titel ohne solche Zeichen werden genau wie vorher gesucht.  
Was bleibt: Die Schreibweise mit «2f» belegt nur eine Quelle (ha-bambulab). Es ändern sich nur lesende Anfragen an den Drucker. An einem Drucker nicht geprüft.

**core-08** · gering · **behoben**  
Problem: Die Datei, mit der Slicy geöffnet wurde, wurde ein zweites Mal importiert, wenn man die App aus den zuletzt verwendeten Apps wieder öffnete (Android 9 bis 11).  
Korrektur: Auf Android 9 bis 11 landet ein Modell nicht mehr ein zweites Mal auf der Platte, wenn die App aus den zuletzt verwendeten Apps wieder geholt wird.

**core-09** · gering · **behoben**  
Problem: Hatte Android die App im Hintergrund beendet, wurden gemerkte Eingaben eines früheren Dialogs auf eine andere Datei oder einen anderen Auftrag angewendet.  
Korrektur: Auswahlen von früher (Häkchen im Importfenster, Spulen auf der Sendeseite, Malwerte) erscheinen nach einem Neustart der App durch Android nicht mehr für eine andere Datei.

**core-10** · gering · **behoben**  
Problem: Ein Modell mit sehr langem Namen in nicht lateinischer Schrift (über etwa 83 chinesische, japanische oder koreanische Zeichen) liess sich nicht öffnen.  
Korrektur: Lange Namen in Chinesisch, Japanisch, Koreanisch, Thai oder Hindi lassen sich jetzt öffnen. Der Name der Kopie wird nach Bytes gekürzt, die Endung bleibt.

**core-11** · gering · **behoben**  
Problem: Verknüpfungen der Form file:// wurden für «Öffnen mit» angeboten, liessen sich aber praktisch nie lesen. Angezeigt wurde eine rohe Systemmeldung.  
Korrektur: Darf Slicy eine Datei nicht lesen, sagt die App das jetzt verständlich und erklärt hinter ⓘ, wie man sie stattdessen öffnet.

**core-12** · gering · **behoben**  
Problem: Unlesbare Verlaufsordner liessen sich nur entfernen, solange mindestens ein lesbarer Auftrag vorhanden war.  
Korrektur: Das Menü «Verlauf löschen» erscheint jetzt auch, wenn nur noch unlesbare Ordner übrig sind.  
Was bleibt: Die leere Liste weist nicht darauf hin, dass unlesbare Ordner da sind; es erscheint nur das Menü.

**core-13** · gering · **behoben**  
Problem: Bei vollem Speicher fehlte ein gestarteter Druck im Verlauf, ohne jede Meldung.  
Korrektur: Die App meldet jetzt kurz, dass der Auftrag gestartet ist, aber nicht im Verlauf gespeichert werden konnte, und fragt, ob der Speicher voll ist. Mit wieder genug Platz wird der nächste Auftrag gespeichert.

### Bedienung

**ux-03** · mittel · **behoben**  
Problem: Der Dialog «Größe» lehnte bei einem aus Metern umgerechneten Modell seinen eigenen Startwert ab. So ein Objekt liess sich nur auf ein Zehntel oder weniger verkleinern.  
Korrektur: Der erlaubte Bereich richtet sich jetzt nach der aktuellen Grösse der Kopie (ein Zehntel bis das Zehnfache, dazu immer 1 bis 10000 %). Ein Komma wird angenommen, und das ⓘ erklärt die grossen Zahlen bei umgerechneten Modellen.

**ux-04** · gering · **behoben**  
Problem: «Von der Platte entfernen» löschte ein Objekt mit allen Kopien und mit der letzten Kopie auch seine Malmarkierungen, ohne Rückfrage.  
Korrektur: Das Papierkorb-Symbol fragt jetzt zuerst, wenn mehr als eine Kopie oder bemalte Markierungen verloren gingen. Das ⓘ sagt, was verloren geht. Ein einzelnes, unbemaltes Objekt wird weiterhin mit einem Tippen entfernt.

**ux-05** · gering · **behoben**  
Problem: Pause und Fortsetzen gaben keine Rückmeldung und waren nicht gesperrt, bis der Drucker den neuen Zustand meldete. Ein fehlgeschlagener Befehl wurde verschluckt.  
Korrektur: «Pausieren» und «Fortsetzen» sind nach dem Antippen ausgegraut, bis der Drucker den neuen Zustand meldet, höchstens 10 Sekunden lang. Erreicht ein Befehl den Drucker nicht (Pausieren, Fortsetzen, Abbrechen oder die Lampe), sagt die App das jetzt, und die Schaltfläche ist sofort wieder bereit.  
Was bleibt: Die 10 Sekunden sind eine Ermessensfrage; Bambu Studio sperrt seine Schaltflächen nicht.

**ux-06** · gering · **behoben**  
Problem: Schlugen mehrere Dateien fehl, zeigte die App nur den letzten Fehler.  
Korrektur: Können mehrere gleichzeitig geöffnete Dateien nicht gelesen werden, zeigt die App jetzt jede Fehlermeldung der Reihe nach. Eine offene Meldung bleibt auch beim Drehen des Bildschirms stehen.

**ux-07** · gering · **behoben**  
Problem: Masse wurden auf eine Nachkommastelle gerundet, wo zwei nötig sind: Die untere Grenze 0,01 erschien als «0». Ausserdem stand «MB» neben «MiB».  
Korrektur: Grenzwerte behalten ihre Nachkommastellen (0.01), Schichthöhen zeigen Hundertstel (0,28 und 0,36), «OK» bei unveränderter Grösse ändert nichts mehr, und Dateigrössen stehen in MiB und KiB wie in den übrigen Texten.  
Was bleibt: Grenzwerte stehen auch im Deutschen mit Punkt (0.01), wie der Wert der Engine im selben Feld.

**ux-08** · gering · **teilweise behoben**  
Problem: Barrierefreiheit: Die 22 Farbfelder des Filamentdialogs hatten keine Beschreibung und keinen Auswahlzustand. Einige Zeilen waren kleiner als die empfohlene Tippfläche.  
Korrektur: Jede Farbe wird jetzt mit ihrem Farbcode vorgelesen, und die gewählte ist markiert. Zeilen mit Häkchen oder Plattenwahl sind mindestens 48 dp hoch, und die Kopienzahl wird als Schaltfläche zum Eintippen vorgelesen.  
Was bleibt: Die Farbpunkte behalten Grösse und Abstand, damit das Aussehen gleich bleibt. Ihre Tippfläche bleibt deshalb bei etwa 42 statt 48 dp. Mit TalkBack auf einem Smartphone nicht ausprobiert.

**ux-09** · gering · **behoben**  
Problem: Deutsche Texte nannten dasselbe je nach Bildschirm verschieden, etwa Telefon, Handy und Smartphone oder Kopien und Exemplare.  
Korrektur: Die deutschen Texte sagen jetzt überall «Smartphone» (wie du selbst), «Drucker-Einstellungen» (wie der Titel des Bildschirms), «Display des Druckers» und «Kopien».

**ux-10** · gering · **behoben**  
Problem: Anleitung: «Mit + kommt eine weitere Platte hinzu» passte nicht zum Bildschirm mit nur einer Platte. Dort öffnet das einfache + eine Datei.  
Korrektur: Die Anleitung beschreibt jetzt, wo die Schaltfläche für eine weitere Platte ist.

**ux-11** · gering · **behoben**  
Problem: Verlauf: «Heute» und «Gestern» wurden einmal berechnet und blieben nach Mitternacht stehen.  
Korrektur: Die Uhrzeit wird jetzt jedes Mal neu genommen, wenn der Verlauf wieder in den Vordergrund kommt.  
Was bleibt: Bleibt die Liste über Mitternacht offen, ohne dass die App in den Hintergrund geht, wechseln die Überschriften erst beim nächsten Mal.

### 3D-Darstellung und Druckfortschritt

**gl-01** · mittel · **behoben**  
Problem: Druckreihenfolge «Objekt für Objekt»: Ab dem zweiten Objekt zeigte die 3D-Ansicht die falschen Teile als gedruckt.  
Korrektur: Bei «Objekt für Objekt» zeigt die 3D-Ansicht fertige Objekte jetzt ganz, spätere noch nicht und das Objekt in Arbeit bis zu seiner eigenen Schicht, in der Modell- und der Bahnenansicht. Aufträge, die Schicht für Schicht gedruckt werden, sehen aus wie vorher.  
Was bleibt: Kennt die App die Schichtliste eines Auftrags nicht, zeigt sie wie bisher eine Höhe für alle Objekte. Ältere Verlaufseinträge solcher Aufträge zeigen die Objekte bis zum Schluss als nicht begonnen. Neue Einträge solcher Aufträge kann Version 2.1.1 nicht mehr in 3D zeigen, falls du zurückwechselst. An einem Drucker nicht geprüft.

**gl-02** · gering · **behoben** (auch gemeldet als privacy-04)  
Problem: 3D-Daten der anderen Platten wurden bei jedem Senden geschrieben und auf das Speicherbudget angerechnet, aber von keinem Teil der App gelesen.  
Korrektur: Druckt der Drucker eine andere Platte einer aus Slicy gesendeten Datei und nennt dabei den Auftrag oder die Datei, zeigt das Dashboard diese Platte jetzt aus ihren eigenen gespeicherten 3D-Daten. Die Daten werden also genutzt.  
Was bleibt: Schon vorher so und nicht geändert: Der Verlaufseintrag der gesendeten Platte kann sein Ergebnis vom Druck einer anderen Platte derselben Datei übernehmen.

**gl-03** · gering · **behoben**  
Problem: Jede neue Auftragsansicht zeichnete zuerst kurz eine leere Platte von 350 × 320 mm, die zu keinem Auftrag gehört.  
Korrektur: Eine neue 3D-Ansicht zeigt sofort die Platte des Auftrags in der richtigen Grösse und ergänzt die Objekte, sobald sie berechnet sind.

### Datenschutz, Lizenzen und Dokumentation

**privacy-02** · gering · **teilweise behoben**  
Problem: Die Druckersuche wurde auch in VPN-Tunnel gesendet und nahm Antworten von dort an.  
Korrektur: Die Druckersuche lässt VPN-Tunnel jetzt aus. WLAN, Kabel und USB-Netzwerkadapter werden wie bisher durchsucht.  
Was bleibt: Die Empfangsseite der Suche hört weiterhin auf allen Adressen, weil sich die Drucker per Broadcast melden. Wer bei offener Suchseite gezielt eine Meldung durch einen Tunnel schickt, erscheint in der Liste. Den Zugangscode bekommt so ein Gerät wegen der Zertifikatsprüfung trotzdem nicht.

**privacy-03** · gering · **behoben**  
Problem: Die Berechtigungen für Netzwerk- und WLAN-Status waren angemeldet und beschrieben, aber von keinem Code benutzt.  
Korrektur: Die Berechtigung «WLAN-Verbindungen abrufen» ist entfernt, weil nichts sie braucht. «Netzwerkverbindungen abrufen» bleibt: Die App braucht sie jetzt für die Verbindung über das WLAN (core-03).

**privacy-05** · gering · **behoben**  
Problem: Die Lizenzhinweise nannten die mitgelieferten Bibliotheken, enthielten aber nicht deren Copyright-Vermerke und Lizenztexte.  
Korrektur: THIRD_PARTY_NOTICES.md enthält jetzt die Copyright-Vermerke und Lizenztexte aller mitgelieferten Bestandteile. Die Datei ist auch in der App zu lesen, unter «Bestandteile und ihre Lizenzen».  
Was bleibt: Fünf rechtliche Fragen sind offen (siehe unten).

**privacy-06** · gering · **behoben**  
Problem: Die Entwicklernotizen unter docs/next-steps beschrieben noch den Stand 2.0.0 und führten Erledigtes als offen.  
Korrektur: docs/next-steps ist als historischer Stand gekennzeichnet.

**privacy-08** · gering · **behoben**  
Problem: Die Anleitung sagte noch, die App sei nur mit simulierten Druckern getestet.  
Korrektur: Die Anleitung sagt jetzt, was an deinem H2D bestätigt ist (Dashboard, Kamera, 3D-Ansicht) und was nicht.

**privacy-09** · gering · **behoben**  
Problem: Übrig gebliebener Code, den nichts mehr aufruft.  
Korrektur: Vier Teile Code, die nichts mehr aufrief, sind entfernt: zwei in der Drucker- und Engine-Anbindung, zwei in der Oberfläche. Sichtbar ändert sich nichts.

## Neu in 2.2.0 ausser den Korrekturen

- **App-Icon:** Dein Icon (dritte Fassung) ist unverändert in alle Android-Varianten
  übernommen: Startbildschirm mit runder und eckiger Maske, das einfarbige Symbol für
  Android 13 und neuer und das Symbol in der Benachrichtigung.
- **Druckerlampe:** Im Dashboard steht neben dem Zahnrad ein Lampen-Schalter, sobald der
  Drucker verbunden ist. Er schaltet die Kammerbeleuchtung mit demselben Befehl, den
  Bambu Studio schickt. Bei Druckern mit zwei Lampen (H2-Reihe) schaltet er beide.
  Der Schalter zeigt den gewünschten Zustand sofort und danach den, den der Drucker meldet.
  An deinem H2D noch nicht ausprobiert.

## Druckermodelle

Slicy kennt 16 Modelle: X1 Carbon, X1, X1E, P1P, P1S, A1 mini, A1, H2D, H2D Pro, H2S, P2S,
H2C, X2D, A2L, H3C und P3C.

- **Slicing:** Alle 16 Modelle in allen vier Düsengrössen mit Standardprofil geslict, auf
  dem PC und mit der Android-Engine im ARM-Emulator (Ergebnis unten bei den Tests).
- **Druckdatei:** Einträge wie bei Bambu Studio, geprüft für eine und für mehrere Platten und
  für Drucker mit zwei Düsen oder Düsenwechsler.
- **Kommunikation:** Modellcodes, Seriennummern-Präfixe, Kalibrieroptionen, Lüfter und
  Kameraart aller 16 Modelle stimmen mit den Druckerbeschreibungen von Bambu Studio überein.
  Der Statusleser lief über aufgezeichnete Meldungen von 12 Modellen (A1, A2L, H2C, H2D,
  H2D Pro, H2S, H3C, P1P, P2S, P3C, X1C, X2D). Für A1 mini, P1S, X1 und X1E gab es keine
  Aufzeichnung.
- **Am echten Drucker bestätigt:** nur dein H2D (Dashboard, Kamera, 3D-Ansicht mit 2.1.0).
  Drei Punkte lassen sich nur an Hardware klären: welche Form der Dateiadresse jede Firmware
  annimmt, die Fachzuordnung beim A2L und bei den Düsenwechslern von H3C und P3C, und ob jede
  A1-Firmware den verschlüsselten Datenkanal annimmt.

## Was die Prüfer in Ordnung fanden (Auszug)

- **Druckerkommunikation:** Jede Verbindung geht nur an die eingerichtete private
  IPv4-Adresse, ohne Namensauflösung. Der Zugangscode geht erst nach der
  Zertifikatsprüfung hinaus. Der Startbefehl und die Düsenzuordnung stimmen Feld für Feld
  mit Bambu Studio und bambuddy überein. Der Zugangscode liegt verschlüsselt im
  Android-Keystore und erscheint nie in einem Protokoll.
- **Kamera:** Jedes Modell bekommt die Kameraart, die Bambu Studio vorsieht. Adressen aus
  Meldungen des Druckers werden nie übernommen. Jedes Bild hat Grössen- und
  Speichergrenzen, und Verbindungen, Threads und Decoder werden auf jedem Weg freigegeben.
- **Slicing-Engine:** 64 von 64 Kombinationen aus Modell und Düse druckbar. «Abbrechen» hält
  innert Millisekunden an und hinterlässt keine Dateireste. Ein Lauf mit vier Benchys
  braucht auf dem PC höchstens 268 MiB Arbeitsspeicher. Deutsche Texte der Engine kommen übersetzt an.
- **Mal-Werkzeuge und STEP:** Farbe, Stützen und Naht wirken im G-Code. Rückgängig und
  Wiederholen stellen exakt wieder her, und die Bemalung übersteht Speichern und
  Wiederöffnen. Die STEP-Umwandlung läuft in einem abgeschotteten Prozess ohne Netzwerk,
  und ihr Ergebnis wird danach noch einmal geprüft: 14 beschädigte oder manipulierte
  Ergebnisse wurden abgelehnt.
- **3D-Darstellung:** Der Fortschritt folgt der Schichtnummer des Druckers, auch bei
  variablen Schichthöhen. Alle 11 Shader übersetzen fehlerfrei. Gezeichnet wird nur bei einer
  Eingabe oder bei neuen Daten, das schont den Akku.
- **App-Kern:** Drehen, Hintergrunddienst, Benachrichtigungen und das Ende der App durch
  Android sind abgedeckt. Temporäre Kopien werden auf jedem Weg gelöscht. Die native
  Bibliothek ist für Smartphones mit 16-KB-Speicherseiten vorbereitet.
- **Datenschutz:** In der App gibt es keine WebView, keinen HTTP-Client und keine Analyse-
  oder Absturzbibliothek, und in der APK steht kein fremder Server. Die Engine-Bibliothek
  enthält keine Netzwerkfunktion. Die App-Daten sind vom Backup und von der
  Geräteübertragung ausgenommen. Im Repository liegen weder Schlüssel noch Zugangscode,
  Seriennummer oder E-Mail-Adresse.
- **Bedienung:** Alle Texte sind in beiden Sprachen vollständig. Jede Erklärung steht nur
  hinter ⓘ. Der Textkontrast liegt bei mindestens 6,7:1. Jede löschende Aktion fragt nach
  (die zwei Ausnahmen sind behoben).

## Was nicht geprüft werden konnte

- **Echte Drucker:** Ausser deinen Rückmeldungen zum H2D lief nichts an einem echten
  Drucker. Hochladen, Druckstart, Lampe, Kamera und Statusmeldungen der anderen Modelle sind
  gegen Quellcode, Aufzeichnungen und einen nachgebauten Drucker geprüft, nicht an Hardware.
- **Smartphone:** Es gab kein Smartphone und keinen Android-Emulator. Nicht geprüft sind deshalb
  Grafikchips (Adreno, Mali), der Videodecoder der Kamera, Berührungsgesten, sehr grosse
  Schrift, TalkBack, Dateimanager anderer Hersteller, echte VPNs und das Verhalten von
  Android 17 bei der Frage nach dem lokalen Netzwerk.
- **Bambu Studio am PC** liess sich hier nicht ausführen. Die Druckdateien sind mit dessen
  Quellcode verglichen, nicht Byte für Byte mit einer Datei aus Bambu Studio.
- **Netzwerkverkehr der laufenden App auf dem Smartphone** wurde nicht mitgeschnitten. Der
  Mitschnitt in der Schlussprüfung zeigt den Verkehr der Netzwerkschicht auf dem PC gegen
  den nachgebauten Drucker.
- Die Engine-Bibliothek wurde auf ihre Einsprungstellen geprüft, nicht Befehl für Befehl
  disassembliert.

## Offene rechtliche Fragen

Die Lizenzhinweise sind jetzt vollständig. Fünf Punkte kann ich nicht abschliessend
beurteilen; sie betreffen Teile, die Bambu Studio selbst so mitliefert:

1. `igl/ply.h` trägt einen eigenen Hinweis der Stanford University.
2. Die Farbmischung (FilamentMixer) nennt Werte, die «Mixbox» nachbilden; Mixbox ist für
   kommerzielle Nutzung lizenzpflichtig.
3. Ein Teil von NLopt (Luksan) trägt den Vermerk «Not for redistribution».
4. LDL und COLAMD bitten in ihrer Lizenz um eine Quellenangabe in Veröffentlichungen.
5. libnoise steht je nach Quelle unter GPL-2 oder LGPL-2.1.

Die Fragen betreffen die Weitergabe der App und ihres Quelltexts. Weil dein Repository
öffentlich ist, solltest du sie klären lassen, bevor du Slicy breiter verteilst.

## Bitte zuerst ausprobieren

1. Ein kleines Teil drucken und dabei Dashboard, 3D-Ansicht und Kamera beobachten.
2. Die neue **Lampe** im Dashboard aus- und wieder einschalten.
3. Während des Hochladens auf **Abbrechen** tippen: Es darf kein Druck starten.
4. Ein Projekt aus Bambu Studio mit einer **Pause** oder einem **Filamentwechsel** auf einer
   Schicht öffnen und mit einem kleinen Teil drucken (engine-01).
5. Falls dein Router einmal kein Internet hat: Mit eingeschalteten mobilen Daten sollte
   Slicy den Drucker trotzdem erreichen (core-03).
6. Beim Malen mit zwei Fingern zoomen und drehen: Es sollte kein Farbtupfer entstehen
   (paint-04).

## Testergebnisse der Schlussprüfung

Alle Läufe auf dem zusammengeführten Stand von Version 2.2.0. Die Testläufe fanden vor den zwei
Lint-Ausnahmen und der neuen Versionsnummer statt; beides ändert kein Verhalten.

| Prüfung | Ergebnis |
|---|---|
| App-Tests (Robolectric; die 3D-Tests zeichnen mit Mesa) | 694 bestanden, 0 fehlgeschlagen, 0 übersprungen (vor der Prüfung 541) |
| Netzwerkteil (gegen nachgebaute Drucker für MQTT, FTPS und Kamera) | 492 bestanden, 0 fehlgeschlagen, 0 übersprungen (vorher 454) |
| Slicing-Engine (auf dem PC; STEP auch mit der ARM-Version im Emulator) | 189 bestanden, 0 fehlgeschlagen, 0 übersprungen (vorher 175) |
| Android Lint | 0 Fehler, 0 Warnungen, 10 Hinweise auf neuere Versionen von Bauwerkzeugen und Bibliotheken |
| Alle 16 Modelle in allen vier Düsengrössen, Engine auf dem PC | 64 von 64 ohne Problem |
| Alle 16 Modelle mit 0,4-mm-Düse, Android-Engine im ARM-Emulator | 16 von 16 ohne Problem |
| Netzwerkmitschnitt während der App-Durchläufe | 51 Durchlauftests der App, alle bestanden. Verbindungen nur zum nachgebauten Drucker (MQTT, FTPS, beide Kameraarten) und innerhalb des PCs, kein anderes Ziel |
| Fertige APK | Signatur gültig, mit dem Schlüssel von 1.0.0, 2.0.0 und 2.1.1; Version 2.2.0 (Code 5); Berechtigungen wie in der Anleitung, ohne «WLAN-Verbindungen abrufen»; Engine-Bibliothek identisch mit der geprüften und für 16-KB-Speicherseiten ausgerichtet; alle 1035 genutzten Android-Funktionen gibt es schon in Android 9 |

- Neu sind 205 Tests: 153 in der App, 38 im Netzwerkteil und 14 in der Engine.
- Lint meldete zuerst einen Fehler und eine Warnung, beide Fehlalarme: Die Startkomponente,
  die core-04 abschaltet, stammt aus einer Bibliothek, und der Text mit der Zahl der Kopien
  beim Entfernen erscheint nur ab zwei Kopien. Beide Stellen sind mit dieser Begründung von
  der Lint-Prüfung ausgenommen.
