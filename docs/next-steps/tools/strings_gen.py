#!/usr/bin/env python3
"""Writes values/strings.xml and values-de/strings.xml from one table and checks them against the code."""
import os, re, sys

ROOT = "/home/user/Slicy/app/src/main"

S = [
 ("", "general"),
 ("open_with_label", "Slice with Slicy", "Mit Slicy slicen"),
 ("notification_channel_work", "Running tasks", "Laufende Aufgaben"),
 ("work_slicing", "Slicing…", "Slicen …"),
 ("work_sending", "Sending to the printer…", "Senden an den Drucker …"),
 ("action_add", "Add", "Hinzufügen"),
 ("action_arrange", "Arrange", "Anordnen"),
 ("action_back", "Back", "Zurück"),
 ("action_cancel", "Cancel", "Abbrechen"),
 ("action_clear_plate", "Clear plate", "Platte leeren"),
 ("action_close", "Close", "Schließen"),
 ("action_delete", "Remove from the plate", "Von der Platte entfernen"),
 ("action_deselect", "Deselect", "Auswahl aufheben"),
 ("action_more", "More", "Mehr"),
 ("action_ok", "OK", "OK"),
 ("action_open_file", "Open file", "Datei öffnen"),
 ("action_reset", "Reset", "Zurücksetzen"),
 ("action_reset_view", "Reset view", "Ansicht zurücksetzen"),
 ("action_save_file", "Save file", "Datei speichern"),
 ("action_send", "Send to printer", "An Drucker senden"),
 ("action_show_result", "Show result", "Ergebnis zeigen"),
 ("action_slice", "Slice", "Slicen"),
 ("action_take_over", "Apply", "Übernehmen"),

 ("", "notices and errors"),
 ("notice_cancelled", "Cancelled", "Abgebrochen"),
 ("notice_busy", "Please wait until the running task has finished", "Bitte warten, bis die laufende Aufgabe fertig ist"),
 ("notice_not_all_inside", "Not everything lies completely on the build plate", "Nicht alles liegt vollständig auf der Druckplatte"),
 ("notice_copies_limited", "The plate is full: number limited to %1$d", "Die Platte ist voll: Anzahl auf %1$d begrenzt"),
 ("notice_arrange_no_room", "Not all objects fit onto the build plate", "Nicht alle Objekte passen auf die Druckplatte"),
 ("notice_file_saved", "File saved", "Datei gespeichert"),
 ("notice_file_not_saved", "The file could not be saved", "Die Datei konnte nicht gespeichert werden"),
 ("error_generic", "Something went wrong", "Etwas ist schiefgegangen"),
 ("error_empty_plate", "The build plate is empty", "Die Druckplatte ist leer"),
 ("error_outside_plate", "An object does not lie completely on the build plate", "Ein Objekt liegt nicht vollständig auf der Druckplatte"),
 ("error_validation", "This cannot be printed as it is", "So lässt sich das nicht drucken"),
 ("error_slicing", "Slicing failed", "Slicen fehlgeschlagen"),
 ("error_export", "The print file could not be written", "Die Druckdatei konnte nicht geschrieben werden"),
 ("error_file", "The file could not be read", "Die Datei konnte nicht gelesen werden"),
 ("error_file_type", "This is not an STL, 3MF or OBJ file", "Das ist keine STL-, 3MF- oder OBJ-Datei"),
 ("error_file_empty", "The file contains no printable object.", "Die Datei enthält kein druckbares Objekt."),
 ("error_memory", "Not enough memory", "Nicht genug Arbeitsspeicher"),

 ("", "start"),
 ("starting_title", "Preparing the slicer", "Slicer wird vorbereitet"),
 ("starting_text", "At the first start the printer and filament profiles are unpacked. This takes a moment.",
  "Beim ersten Start werden die Drucker- und Filamentprofile entpackt. Das dauert einen Moment."),
 ("failed_title", "The slicer could not be started", "Der Slicer konnte nicht gestartet werden"),
 ("failed_text", "The app cannot work without it. Restarting the app or the phone often helps; otherwise free some storage space.",
  "Ohne ihn kann die App nicht arbeiten. Oft hilft es, die App oder das Telefon neu zu starten; sonst Speicherplatz freigeben."),
 ("busy_slicing", "Slicing", "Slicen"),
 ("busy_opening", "Reading the file", "Datei wird gelesen"),
 ("busy_importing", "Placing the objects", "Objekte werden platziert"),
 ("busy_arranging", "Arranging", "Anordnen"),
 ("busy_working", "One moment…", "Einen Moment …"),
 ("busy_cancelling", "Cancelling…", "Wird abgebrochen …"),

 ("", "opening files"),
 ("import_summary", "Objects: %1$d · triangles: %2$s", "Objekte: %1$d · Dreiecke: %2$s"),
 ("import_made_for", "Made for: %1$s", "Erstellt für: %1$s"),
 ("import_which_plate", "Which plate?", "Welche Platte?"),
 ("import_all_plates", "All plates", "Alle Platten"),
 ("import_plate", "Plate %1$d · objects: %2$d", "Platte %1$d · Objekte: %2$d"),
 ("import_use_filaments", "Use the filaments of the file", "Filamente der Datei übernehmen"),
 ("import_use_settings", "Use the print settings of the file (%1$d changed)", "Druckeinstellungen der Datei übernehmen (%1$d geändert)"),
 ("import_unit_meters", "The object is tiny. The file probably gives its sizes in metres instead of millimetres.",
  "Das Objekt ist winzig. Vermutlich stehen die Maße in der Datei in Metern statt in Millimetern."),
 ("import_unit_inches", "The object is very small. The file probably gives its sizes in inches instead of millimetres.",
  "Das Objekt ist sehr klein. Vermutlich stehen die Maße in der Datei in Zoll statt in Millimetern."),
 ("import_convert_meters", "Convert from metres", "Aus Metern umrechnen"),
 ("import_convert_inches", "Convert from inches", "Aus Zoll umrechnen"),

 ("", "workspace"),
 ("preview_title", "Print preview", "Druckvorschau"),
 ("view_failed", "The 3D view does not work on this device: %1$s", "Die 3D-Ansicht funktioniert auf diesem Gerät nicht: %1$s"),
 ("clear_plate_title", "Clear the plate?", "Platte leeren?"),
 ("clear_plate_text", "All objects are removed from the plate. The files themselves are not touched.",
  "Alle Objekte werden von der Platte entfernt. Die Dateien selbst bleiben unverändert."),
 ("empty_title", "Open an STL or 3MF file", "STL- oder 3MF-Datei öffnen"),
 ("empty_text", "The model is prepared for the H2D on this phone and sent to the printer over your own Wi-Fi network. Nothing leaves your network.",
  "Das Modell wird auf diesem Telefon für den H2D vorbereitet und über das eigene WLAN an den Drucker gesendet. Nichts verlässt das eigene Netz."),
 ("legend_left_limit", "Limit of the left nozzle", "Grenze der linken Düse"),
 ("legend_right_limit", "Limit of the right nozzle", "Grenze der rechten Düse"),
 ("nozzle_left", "Left nozzle", "Linke Düse"),
 ("nozzle_right", "Right nozzle", "Rechte Düse"),
 ("plate_cool", "Cool Plate", "Cool Plate (kalte Platte)"),
 ("plate_engineering", "Engineering Plate", "Engineering Plate (technische Platte)"),
 ("plate_high_temp", "High Temp Plate (smooth PEI)", "High Temp Plate (glattes PEI)"),
 ("plate_textured", "Textured PEI Plate", "Texturierte PEI-Platte"),
 ("plate_supertack", "Cool Plate SuperTack", "Cool Plate SuperTack"),

 ("", "an object on the plate"),
 ("object_unnamed", "Object", "Objekt"),
 ("object_size", "%1$s × %2$s × %3$s mm", "%1$s × %2$s × %3$s mm"),
 ("object_outside", "This object does not lie completely on the build plate, or it is outside the area that its nozzle reaches.",
  "Dieses Objekt liegt nicht vollständig auf der Druckplatte oder außerhalb des Bereichs, den seine Düse erreicht."),
 ("object_copies", "Number", "Anzahl"),
 ("object_copies_hint", "The copies are placed next to each other automatically.", "Die Exemplare werden automatisch nebeneinander platziert."),
 ("object_lay_flat", "Auto-orient", "Ausrichten"),
 ("object_rotate", "%1$s +%2$d°", "%1$s +%2$d°"),
 ("object_scale", "Size", "Größe"),
 ("object_scale_hint", "Size in percent of the original.", "Größe in Prozent des Originals."),
 ("object_filament", "Filament", "Filament"),
 ("object_multicolor", "multi-coloured object", "mehrfarbiges Objekt"),

 ("", "preview"),
 ("preview_layer", "Layer %1$d / %2$d · %3$s mm", "Schicht %1$d / %2$d · %3$s mm"),
 ("preview_time", "Print time", "Druckzeit"),
 ("preview_filament", "Filament", "Filament"),
 ("preview_layers", "Layers", "Schichten"),
 ("preview_not_printable", "This result cannot be printed.", "Dieses Ergebnis lässt sich nicht drucken."),
 ("preview_no_paths", "The preview of the print paths does not fit into the memory of this device. The print file is complete nevertheless.",
  "Die Vorschau der Druckbahnen passt nicht in den Speicher dieses Geräts. Die Druckdatei ist trotzdem vollständig."),
 ("preview_filament_changes", "Filament changes: %1$d", "Filamentwechsel: %1$d"),
 ("preview_color_by_filament", "Filament colours", "Filamentfarben"),

 ("", "settings"),
 ("settings_none", "There is nothing to set here for the current profile.", "Für das aktuelle Profil gibt es hier nichts einzustellen."),
 ("settings_printer_default", "As in the printer profile", "Wie im Druckerprofil"),
 ("settings_on", "On", "Ein"),
 ("settings_off", "Off", "Aus"),
 ("settings_modified", "modified", "geändert"),
 ("settings_default_is", "Default: %1$s", "Vorgabe: %1$s"),
 ("settings_range", "Allowed: %1$s to %2$s", "Erlaubt: %1$s bis %2$s"),
 ("settings_min", "At least %1$s", "Mindestens %1$s"),
 ("settings_max", "At most %1$s", "Höchstens %1$s"),
 ("settings_invalid", "Not a valid value", "Kein gültiger Wert"),
 ("settings_out_of_range", "Outside the allowed range", "Außerhalb des erlaubten Bereichs"),
 ("settings_reset_one", "Back to %1$s", "Zurück auf %1$s"),
 ("process_title", "Print settings", "Druckeinstellungen"),
 ("process_essentials", "Essentials", "Wichtigstes"),
 ("process_profile", "Profile", "Profil"),
 ("process_layer_height", "Layer height %1$s mm", "Schichthöhe %1$s mm"),
 ("process_change_warning", "Changing the profile discards the modified settings.", "Beim Wechsel des Profils gehen die geänderten Einstellungen verloren."),
 ("reset_title", "Reset the settings?", "Einstellungen zurücksetzen?"),
 ("reset_process_text", "All print settings go back to the values of the profile.", "Alle Druckeinstellungen erhalten wieder die Werte des Profils."),
 ("reset_filament_text", "All settings of this filament go back to the values of its profile.",
  "Alle Einstellungen dieses Filaments erhalten wieder die Werte seines Profils."),
 ("machine_title", "Nozzles and plate", "Düsen und Druckplatte"),
 ("machine_printer_differs", "The printer reports other nozzles:\n%1$s", "Der Drucker meldet andere Düsen:\n%1$s"),
 ("machine_nozzle_diameter", "Nozzle size", "Düsengröße"),
 ("machine_nozzle_size", "%1$s mm nozzle", "%1$s-mm-Düse"),
 ("machine_nozzle_hint", "The size applies to both nozzles. It has to match the nozzles that are installed.",
  "Die Größe gilt für beide Düsen. Sie muss zu den eingebauten Düsen passen."),
 ("machine_nozzle_kind", "Nozzle type", "Düsenart"),
 ("machine_nozzle", "Nozzle", "Düse"),
 ("machine_plate", "Build plate", "Druckplatte"),
 ("machine_plate_hint", "The kind of plate determines the bed temperature and the first layers. It has to match the plate that lies in the printer.",
  "Die Art der Platte bestimmt die Betttemperatur und die ersten Schichten. Sie muss zur eingelegten Platte passen."),
 ("filaments_title", "Filaments", "Filamente"),
 ("filaments_intro", "The filaments that are printed with. With several filaments, every object can get its own.",
  "Die Filamente, mit denen gedruckt wird. Bei mehreren Filamenten kann jedes Objekt sein eigenes bekommen."),
 ("filament_settings", "Filament settings", "Filament-Einstellungen"),
 ("filament_add", "Add filament", "Filament hinzufügen"),
 ("filament_remove_last", "Remove the last", "Letztes entfernen"),
 ("filament_in_printer", "Loaded in the printer", "Im Drucker eingelegt"),
 ("filament_sync_title", "Use the filaments of the printer?", "Filamente des Druckers übernehmen?"),
 ("filament_sync_text", "The filament list is replaced by the spools that are loaded in the printer. Objects keep their filament number.",
  "Die Filamentliste wird durch die im Drucker eingelegten Spulen ersetzt. Objekte behalten ihre Filamentnummer."),
 ("filament_number", "Filament %1$d", "Filament %1$d"),
 ("filament_material", "Material", "Material"),
 ("filament_color", "Colour", "Farbe"),
 ("filament_color_code", "Colour code", "Farbcode"),
 ("filament_nozzle", "Printed with", "Gedruckt mit"),
 ("filament_nozzle_hint", "The spool has to be loaded on the side of this nozzle.", "Die Spule muss auf der Seite dieser Düse eingelegt sein."),
 ("filament_search", "Search", "Suchen"),

 ("", "printers"),
 ("printer_title", "Printer", "Drucker"),
 ("printer_add", "Add printer", "Drucker hinzufügen"),
 ("printer_edit", "Edit printer", "Drucker bearbeiten"),
 ("printer_none", "No printer has been set up yet. The app finds printers in the same Wi-Fi network; the IP address can be entered by hand as well.",
  "Noch ist kein Drucker eingerichtet. Die App findet Drucker im selben WLAN; die IP-Adresse lässt sich auch von Hand eingeben."),
 ("printer_saved", "My printers", "Meine Drucker"),
 ("printer_help_title", "What the printer needs", "Das braucht der Drucker"),
 ("printer_help_text",
  "1. On the printer's screen, open the settings and switch on “LAN Only Mode”. The printer then no longer connects to the Bambu Lab cloud.\n"
  "2. On the same page, switch on “Developer Mode”. Without it the printer accepts print jobs from Bambu Lab's own software only.\n"
  "3. The page also shows the IP address and the access code that this app asks for.\n"
  "4. Plug a USB stick into the printer: the print file is stored on it before the print starts.\n"
  "5. Phone and printer have to be in the same Wi-Fi network.",
  "1. Am Bildschirm des Druckers in den Einstellungen den Modus „Nur LAN“ (LAN Only) einschalten. Der Drucker verbindet sich dann nicht mehr mit der Bambu-Lab-Cloud.\n"
  "2. Auf derselben Seite den Entwicklermodus (Developer Mode) einschalten. Ohne ihn nimmt der Drucker Druckaufträge nur von Bambu Labs eigener Software an.\n"
  "3. Dort stehen auch die IP-Adresse und der Zugangscode, nach denen diese App fragt.\n"
  "4. Einen USB-Stick in den Drucker stecken: Darauf wird die Druckdatei abgelegt, bevor der Druck beginnt.\n"
  "5. Telefon und Drucker müssen im selben WLAN sein."),
 ("printer_help_privacy", "The app talks to the printer directly and only inside your own network. The access code is stored encrypted on this phone.",
  "Die App spricht direkt mit dem Drucker und nur innerhalb des eigenen Netzes. Der Zugangscode wird verschlüsselt auf diesem Telefon gespeichert."),
 ("printer_not_developer_mode", "The printer does not accept commands from this app: Developer Mode is switched off. It is found in the printer's settings, next to LAN Only Mode.",
  "Der Drucker nimmt keine Befehle dieser App an: Der Entwicklermodus ist ausgeschaltet. Er findet sich in den Einstellungen des Druckers beim Modus „Nur LAN“."),
 ("printer_no_storage", "There is no USB stick in the printer. One is needed for sending print files.",
  "Im Drucker steckt kein USB-Stick. Er wird gebraucht, um Druckdateien zu senden."),
 ("printer_bad_storage", "The printer cannot write to its USB stick. It may be defective, full, or formatted in a way the printer cannot use.",
  "Der Drucker kann seinen USB-Stick nicht beschreiben. Er ist möglicherweise defekt, voll oder für den Drucker unpassend formatiert."),
 ("printer_messages", "The printer reports: %1$s. Its screen shows what that means.", "Der Drucker meldet: %1$s. Was das bedeutet, zeigt sein Bildschirm."),
 ("printer_filaments", "Filaments in the printer", "Filamente im Drucker"),
 ("printer_firmware", "Firmware %1$s", "Firmware %1$s"),
 ("printer_wifi", "Wi-Fi %1$s", "WLAN %1$s"),
 ("printer_remove", "Remove printer", "Drucker entfernen"),
 ("printer_remove_text", "“%1$s” is removed from this app. Nothing changes on the printer itself.", "„%1$s“ wird aus dieser App entfernt. Am Drucker selbst ändert sich nichts."),

 ("", "connection"),
 ("link_closed", "Not connected", "Nicht verbunden"),
 ("link_connect", "Connect", "Verbinden"),
 ("link_connecting", "Connecting…", "Verbindung wird aufgebaut …"),
 ("link_unreachable", "The printer does not answer at %1$s. Is it switched on, and in the same Wi-Fi network as this phone?",
  "Der Drucker antwortet unter %1$s nicht. Ist er eingeschaltet und im selben WLAN wie dieses Telefon?"),
 ("link_access_code", "The printer rejects the access code. The current code is shown on the printer's screen.",
  "Der Drucker lehnt den Zugangscode ab. Den aktuellen Code zeigt der Bildschirm des Druckers."),
 ("link_certificate_unknown", "The app cannot verify that this device is a Bambu Lab printer: its certificate is unknown.",
  "Die App kann nicht prüfen, ob dieses Gerät ein Bambu-Lab-Drucker ist: Sein Zertifikat ist unbekannt."),
 ("link_certificate_changed", "The device identifies itself differently than before: its certificate has changed.",
  "Das Gerät weist sich anders aus als bisher: Sein Zertifikat hat sich geändert."),
 ("link_serial_mismatch", "A printer with another serial number answers at this address: %1$s.",
  "Unter dieser Adresse meldet sich ein Drucker mit einer anderen Seriennummer: %1$s."),
 ("link_not_local", "This is not an address of a home network. The app only connects to devices in the local network.",
  "Das ist keine Adresse eines Heimnetzes. Die App verbindet sich nur mit Geräten im lokalen Netz."),
 ("link_connection_lost", "The connection was lost.", "Die Verbindung ist abgebrochen."),
 ("link_failed", "The connection failed.", "Die Verbindung ist fehlgeschlagen."),
 ("link_failed_detail", "The connection failed: %1$s", "Die Verbindung ist fehlgeschlagen: %1$s"),
 ("link_permission", "Android may be blocking the access: allow this app to reach devices in the local network (app settings, permissions).",
  "Möglicherweise blockiert Android den Zugriff: in den App-Einstellungen unter Berechtigungen den Zugriff auf Geräte im lokalen Netzwerk erlauben."),
 ("link_retrying", "The app keeps trying.", "Die App versucht es weiter."),
 ("link_retry", "Try now", "Jetzt versuchen"),

 ("", "what the printer is doing"),
 ("state_unknown", "Waiting for the status of the printer…", "Warte auf den Status des Druckers …"),
 ("state_idle", "Ready", "Bereit"),
 ("state_preparing", "Preparing the print", "Druck wird vorbereitet"),
 ("state_printing", "Printing", "Druckt"),
 ("state_paused", "Paused", "Pausiert"),
 ("state_finished", "Print finished", "Druck fertig"),
 ("state_failed", "The last print was stopped or has failed", "Letzter Druck abgebrochen oder fehlgeschlagen"),
 ("print_layer", "layer %1$d / %2$d", "Schicht %1$d / %2$d"),
 ("print_remaining", "%1$s left", "noch %1$s"),
 ("print_temperature", "%1$s %2$d °C", "%1$s %2$d °C"),
 ("print_bed", "Bed", "Bett"),
 ("print_chamber", "Chamber", "Kammer"),
 ("print_pause", "Pause", "Pausieren"),
 ("print_resume", "Resume", "Fortsetzen"),
 ("print_stop", "Stop the print", "Druck abbrechen"),
 ("print_stop_title", "Stop the print?", "Druck abbrechen?"),
 ("print_stop_text", "The print cannot be continued afterwards.", "Der Druck lässt sich danach nicht fortsetzen."),
 ("tray_ams", "AMS %1$s", "AMS %1$s"),
 ("tray_ams_ht", "AMS HT %1$s", "AMS HT %1$s"),
 ("tray_slot", "%1$s · slot %2$d", "%1$s · Fach %2$d"),
 ("tray_external", "External spool", "Externe Spule"),
 ("tray_external_left", "External spool, left", "Externe Spule links"),
 ("tray_external_right", "External spool, right", "Externe Spule rechts"),
 ("tray_empty", "empty", "leer"),
 ("tray_unknown", "unknown", "unbekannt"),

 ("", "certificates"),
 ("certificate_show", "Show certificate", "Zertifikat ansehen"),
 ("certificate_title", "Trust this device?", "Diesem Gerät vertrauen?"),
 ("certificate_text", "The device at %1$s presents a certificate that the app cannot trace back to Bambu Lab. If this is certainly your own printer, the certificate can be accepted. The app remembers it and warns if it ever changes.",
  "Das Gerät unter %1$s weist sich mit einem Zertifikat aus, das die App nicht auf Bambu Lab zurückführen kann. Wenn das sicher der eigene Drucker ist, kann das Zertifikat akzeptiert werden. Die App merkt es sich und warnt, falls es sich einmal ändert."),
 ("certificate_changed_title", "The certificate has changed", "Das Zertifikat hat sich geändert"),
 ("certificate_changed_text", "The device at %1$s presents another certificate than the one that was accepted. That happens after a firmware update or a factory reset of the printer – or if another device answers in its place. Accept the new certificate only if this is certainly your own printer.",
  "Das Gerät unter %1$s weist sich mit einem anderen Zertifikat aus als dem bisher akzeptierten. Das passiert nach einem Firmware-Update oder dem Zurücksetzen des Druckers – oder wenn ein anderes Gerät an seiner Stelle antwortet. Das neue Zertifikat nur akzeptieren, wenn das sicher der eigene Drucker ist."),
 ("certificate_serial", "Serial number in the certificate: %1$s", "Seriennummer im Zertifikat: %1$s"),
 ("certificate_fingerprint", "Fingerprint (SHA-256):", "Fingerabdruck (SHA-256):"),
 ("certificate_accept", "Accept", "Akzeptieren"),

 ("", "adding a printer"),
 ("form_title", "Connection", "Verbindung"),
 ("form_ip", "IP address", "IP-Adresse"),
 ("form_ip_hint", "e.g. 192.168.1.50 – shown in the network settings of the printer", "z. B. 192.168.1.50 – steht in den Netzwerk-Einstellungen des Druckers"),
 ("form_ip_invalid", "Please enter the IP address of the printer, for example 192.168.1.50.", "Bitte die IP-Adresse des Druckers eingeben, zum Beispiel 192.168.1.50."),
 ("form_code", "Access code", "Zugangscode"),
 ("form_code_hint", "shown on the printer's screen, next to LAN Only Mode", "steht am Bildschirm des Druckers beim Modus „Nur LAN“"),
 ("form_code_missing", "Please enter the access code.", "Bitte den Zugangscode eingeben."),
 ("form_serial", "Serial number (optional)", "Seriennummer (optional)"),
 ("form_serial_hint", "normally the app reads it from the printer", "liest die App normalerweise selbst vom Drucker"),
 ("form_serial_missing", "Please enter the serial number of the printer. It is shown in the printer's settings under device information.",
  "Bitte die Seriennummer des Druckers eingeben. Sie steht in den Einstellungen des Druckers bei den Geräteinformationen."),
 ("form_name", "Name (optional)", "Name (optional)"),
 ("form_other_model", "This is a %1$s. The app prepares prints for the H2D only and does not send to other models.",
  "Das ist ein %1$s. Die App bereitet Drucke nur für den H2D vor und sendet nicht an andere Modelle."),
 ("form_save", "Check and save", "Prüfen und speichern"),
 ("form_checking", "Asking the printer…", "Drucker wird gefragt …"),
 ("discovery_title", "Found in the Wi-Fi network", "Im WLAN gefunden"),
 ("discovery_known", "already set up", "bereits eingerichtet"),
 ("discovery_cloud", "LAN Only Mode is off", "Modus „Nur LAN“ ist aus"),
 ("discovery_failed", "Searching is not possible right now. Is Wi-Fi switched on? The IP address can be entered below as well.",
  "Die Suche ist gerade nicht möglich. Ist das WLAN eingeschaltet? Die IP-Adresse lässt sich auch unten eingeben."),
 ("discovery_searching", "Searching for printers… If none shows up, enter the IP address below.",
  "Suche nach Druckern … Erscheint keiner, die IP-Adresse unten eingeben."),
 ("discovery_pick", "Tap a printer to take over its address.", "Einen Drucker antippen, um seine Adresse zu übernehmen."),

 ("", "sending"),
 ("send_title", "Send to printer", "An Drucker senden"),
 ("send_nothing", "Nothing has been sliced yet.", "Es wurde noch nichts gesliced."),
 ("send_no_printer", "No printer has been set up yet.", "Noch ist kein Drucker eingerichtet."),
 ("send_offline", "The printer is not connected. A tap on the printer shows why.", "Der Drucker ist nicht verbunden. Ein Tipp auf den Drucker zeigt, warum."),
 ("send_printer_busy", "The printer is busy with another print.", "Der Drucker ist mit einem anderen Druck beschäftigt."),
 ("send_other_model", "This file was sliced for the %1$s, but the printer is a %2$s.", "Diese Datei wurde für den %1$s erstellt, der Drucker ist aber ein %2$s."),
 ("send_nozzle_size", "Sliced for %1$s mm nozzles, but the printer has a %2$s mm nozzle. Change the nozzle size under “Nozzles and plate” and slice again.",
  "Erstellt für %1$s-mm-Düsen, im Drucker sitzt aber eine %2$s-mm-Düse. Die Düsengröße unter „Düsen und Druckplatte“ anpassen und neu slicen."),
 ("send_nozzle_differs", "The printer reports other nozzle types than the ones this was sliced for (%1$s). The print may still succeed, but flow and speed are not tuned for them.",
  "Der Drucker meldet andere Düsenarten als die, für die erstellt wurde (%1$s). Der Druck kann trotzdem gelingen, Fluss und Tempo sind aber nicht darauf abgestimmt."),
 ("send_filament_missing", "At least one filament has no spool in the printer. Load a matching spool or choose one below.",
  "Für mindestens ein Filament ist keine Spule im Drucker. Eine passende Spule einlegen oder unten eine auswählen."),
 ("send_filaments", "Spools", "Spulen"),
 ("send_options", "Before the print", "Vor dem Druck"),
 ("send_bed_leveling", "Bed levelling", "Druckbett vermessen"),
 ("send_bed_leveling_hint", "The printer measures the plate so that the first layer sticks evenly.", "Der Drucker vermisst die Platte, damit die erste Schicht gleichmäßig haftet."),
 ("send_flow_calibration", "Flow dynamics calibration", "Flussdynamik kalibrieren"),
 ("send_flow_calibration_hint", "The printer measures how the filament flows, for cleaner corners and seams.", "Der Drucker misst, wie das Filament fließt – für sauberere Ecken und Nähte."),
 ("send_nozzle_offset", "Nozzle offset calibration", "Düsenversatz kalibrieren"),
 ("send_nozzle_offset_hint", "The printer measures the offset between its two nozzles. Useful after a nozzle has been changed.",
  "Der Drucker misst den Versatz zwischen seinen beiden Düsen. Sinnvoll nach einem Düsenwechsel."),
 ("send_timelapse", "Record a timelapse", "Zeitraffer aufnehmen"),
 ("send_start", "Send and print", "Senden und drucken"),
 ("send_note", "The file is transferred over your Wi-Fi network to the USB stick in the printer; the print starts right afterwards. Please make sure beforehand that the build plate is empty.",
  "Die Datei wird über das eigene WLAN auf den USB-Stick im Drucker übertragen, danach startet der Druck sofort. Bitte vorher sicherstellen, dass die Druckplatte leer ist."),
 ("send_choose_spool", "Spool for filament %1$d (%2$s)", "Spule für Filament %1$d (%2$s)"),
 ("send_no_spools", "The printer reports no spool for this nozzle.", "Der Drucker meldet keine Spule für diese Düse."),
 ("send_spool_none", "no matching spool – tap to choose", "keine passende Spule – zum Auswählen tippen"),
 ("send_spool_from", "from %1$s: %2$s", "aus %1$s: %2$s"),
 ("send_spool_unknown", "The printer does not know what is on this spool.", "Der Drucker weiß nicht, was auf dieser Spule ist."),
 ("send_spool_other_material", "This spool holds %1$s, but the print was sliced for %2$s.", "Auf dieser Spule ist %1$s, erstellt wurde der Druck aber für %2$s."),
 ("send_uploading", "Sending the file", "Datei wird gesendet"),
 ("send_progress", "%1$s of %2$s", "%1$s von %2$s"),
 ("send_starting", "Starting the print", "Druck wird gestartet"),
 ("send_starting_text", "The file is on the printer. Waiting for the printer to confirm the start…", "Die Datei ist auf dem Drucker. Warte auf die Bestätigung des Druckers …"),
 ("send_done", "The print has started", "Der Druck ist gestartet"),
 ("send_done_text", "The printer has accepted the job. It now heats up and calibrates, then it prints.", "Der Drucker hat den Auftrag angenommen. Er heizt jetzt auf und kalibriert, danach druckt er."),
 ("send_failed", "That did not work", "Das hat nicht geklappt"),
 ("send_failed_access_code", "The printer rejected the access code. The current code is shown on the printer's screen; it can be corrected in the printer settings of this app.",
  "Der Drucker hat den Zugangscode abgelehnt. Den aktuellen Code zeigt der Bildschirm des Druckers; in den Drucker-Einstellungen dieser App lässt er sich korrigieren."),
 ("send_failed_storage", "The printer could not store the file. Is there a USB stick in the printer, and is there space left on it?",
  "Der Drucker konnte die Datei nicht speichern. Steckt ein USB-Stick im Drucker, und ist darauf noch Platz?"),
 ("send_failed_connection", "The connection to the printer broke. Please look at the printer to see what happened before sending again.",
  "Die Verbindung zum Drucker ist abgebrochen. Bitte vor einem neuen Versuch am Drucker nachsehen, was passiert ist."),
 ("send_failed_not_signed", "The printer ignores the start command because Developer Mode is switched off. Switch it on in the printer's settings (next to LAN Only Mode) and send again. The file is already on the USB stick and can also be started on the printer itself.",
  "Der Drucker ignoriert den Startbefehl, weil der Entwicklermodus ausgeschaltet ist. Ihn in den Einstellungen des Druckers (beim Modus „Nur LAN“) einschalten und erneut senden. Die Datei liegt bereits auf dem USB-Stick und lässt sich auch direkt am Drucker starten."),
 ("send_failed_refused", "The printer has refused the print.", "Der Drucker hat den Druck abgelehnt."),
 ("send_failed_no_answer", "The file is on the printer, but the printer did not confirm the start. Please look at the printer: the print may be running; otherwise the file can be started there from the USB stick.",
  "Die Datei ist auf dem Drucker, er hat den Start aber nicht bestätigt. Bitte am Drucker nachsehen: Vielleicht läuft der Druck; sonst lässt sich die Datei dort vom USB-Stick starten."),
 ("send_show_printer", "Show printer", "Drucker anzeigen"),
 ("option_auto", "Automatic", "Automatisch"),
 ("option_auto_detail", "the printer decides whether it is needed", "der Drucker entscheidet, ob es nötig ist"),
 ("option_on", "On", "Ein"),
 ("option_off", "Off", "Aus"),

 ("", "about"),
 ("about_title", "About this app", "Über die App"),
 ("about_version", "Version %1$s", "Version %1$s"),
 ("about_summary", "Slicy prepares STL and 3MF files for the Bambu Lab H2D right on the phone and sends them to the printer over the local network – without a PC and without a cloud.",
  "Slicy bereitet STL- und 3MF-Dateien direkt auf dem Telefon für den Bambu Lab H2D vor und sendet sie über das lokale Netz an den Drucker – ohne PC und ohne Cloud."),
 ("about_privacy_title", "The data stays here", "Die Daten bleiben hier"),
 ("about_privacy_text",
  "• Models are sliced on this phone. No file, no setting and no statistic goes to any server.\n"
  "• The app contains no advertising, no usage analysis and no crash reporting.\n"
  "• Network connections exist to the printer that was set up only – and only if its address belongs to a local network. The connections are encrypted.\n"
  "• The access code of the printer is stored encrypted on this phone. The data of the app is excluded from Android's cloud backup.\n"
  "• Android demands the “Internet” permission for every network connection, also inside the home network; the app does not use it for anything else.",
  "• Modelle werden auf diesem Telefon gesliced. Keine Datei, keine Einstellung und keine Statistik geht an irgendeinen Server.\n"
  "• Die App enthält keine Werbung, keine Nutzungsanalyse und keine Absturzberichte.\n"
  "• Netzwerkverbindungen gibt es nur zum eingerichteten Drucker – und nur, wenn seine Adresse zu einem lokalen Netz gehört. Die Verbindungen sind verschlüsselt.\n"
  "• Der Zugangscode des Druckers wird verschlüsselt auf diesem Telefon gespeichert. Die Daten der App sind vom Cloud-Backup von Android ausgenommen.\n"
  "• Android verlangt die Berechtigung „Internet“ für jede Netzwerkverbindung, auch im Heimnetz; für etwas anderes nutzt die App sie nicht."),
 ("about_engine_title", "Slicing engine", "Slicing-Engine"),
 ("about_engine_text", "Slicing is done by the engine of Bambu Studio %1$s (libslic3r), with Bambu Lab's profiles for the H2D. It runs completely inside this app.",
  "Gesliced wird mit der Engine von Bambu Studio %1$s (libslic3r) und den Profilen von Bambu Lab für den H2D. Sie läuft vollständig in dieser App."),
 ("about_license_title", "Licence", "Lizenz"),
 ("about_license_text", "Slicy is free software under the GNU Affero General Public License, version 3. Whoever receives the app is entitled to its complete source code; it is part of the project that the app was built from. The app comes without any warranty.",
  "Slicy ist freie Software unter der GNU Affero General Public License, Version 3. Wer die App erhält, hat Anspruch auf den vollständigen Quelltext; er gehört zu dem Projekt, aus dem die App gebaut wurde. Die App wird ohne jede Gewährleistung bereitgestellt."),
 ("about_license_show", "Licence text", "Lizenztext"),
 ("about_notices_show", "Components and their licences", "Bestandteile und ihre Lizenzen"),
 ("about_disclaimer_title", "An independent project", "Ein unabhängiges Projekt"),
 ("about_disclaimer_text", "Slicy is not a product of Bambu Lab and is not connected with Bambu Lab in any way. “Bambu Lab”, “Bambu Studio” and “H2D” are names of their respective owners. Use at your own risk: always check the preview before printing, and do not leave a running printer unattended.",
  "Slicy ist kein Produkt von Bambu Lab und steht in keiner Verbindung zu Bambu Lab. „Bambu Lab“, „Bambu Studio“ und „H2D“ sind Namen ihrer jeweiligen Inhaber. Nutzung auf eigene Gefahr: vor dem Druck immer die Vorschau prüfen und einen laufenden Drucker nicht unbeaufsichtigt lassen."),
]


def escape(text):
    out = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    out = out.replace("\\", "\\\\").replace("'", "\\'").replace('"', '\\"').replace("\n", "\\n")
    if out[:1] in "@?":
        out = "\\" + out
    return out


def write(path, column, header):
    lines = ['<?xml version="1.0" encoding="utf-8"?>', "<resources>"]
    if header:
        lines.append(header)
    first = True
    for row in S:
        if row[0] == "":
            if not first:
                lines.append("")
            lines.append("    <!-- %s -->" % row[1])
        else:
            lines.append('    <string name="%s">%s</string>' % (row[0], escape(row[column])))
        first = False
    lines.append("</resources>")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")


def placeholders(text):
    return sorted(re.findall(r"%\d+\$[sd]", text))


keys = [row[0] for row in S if row[0]]
assert len(keys) == len(set(keys)), [k for k in keys if keys.count(k) > 1]
bad = False
for row in S:
    if row[0] and placeholders(row[1]) != placeholders(row[2]):
        print("placeholders differ:", row[0]); bad = True
    if row[0] and re.search(r"%(?!\d+\$[sd])", row[1] + row[2]):
        print("stray percent sign:", row[0]); bad = True

used = set()
for base, _, files in os.walk(os.path.join(ROOT, "kotlin")):
    for name in files:
        with open(os.path.join(base, name), encoding="utf-8") as f:
            used.update(re.findall(r"R\.string\.([a-z0-9_]+)", f.read()))
with open(os.path.join(ROOT, "AndroidManifest.xml"), encoding="utf-8") as f:
    used.update(re.findall(r"@string/([a-z0-9_]+)", f.read()))
used.discard("app_name")
missing = sorted(used - set(keys))
unused = sorted(set(keys) - used)
if missing:
    print("MISSING:", missing); bad = True
if unused:
    print("UNUSED:", unused); bad = True
if bad:
    sys.exit(1)

write(os.path.join(ROOT, "res/values/strings.xml"), 1, '    <string name="app_name" translatable="false">Slicy</string>\n')
write(os.path.join(ROOT, "res/values-de/strings.xml"), 2, "")
print("ok:", len(keys), "strings")
