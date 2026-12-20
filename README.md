<p align="center"><img src="docs/logo.svg" width="140" alt="meshchōsei logo – MeshCore & ZephCore repeater configurator"></p>

# meshchōsei – MeshCore & ZephCore LoRa Repeater Configurator for Android

<p align="center">
  <a href="https://github.com/meshchosei/meshchosei/releases/latest"><b>⬇ Download the latest APK</b></a> ·
  <a href="https://meshchosei.github.io/meshchosei/">Project page</a> ·
  <a href="#deutsch">Deutsch</a>
</p>

**meshchōsei** (調整, Japanese for “tuning, fine adjustment”) is a free, open-source native Android app (Kotlin, Jetpack Compose) for configuring and maintaining **MeshCore** and **ZephCore** LoRa mesh repeaters – directly via **USB-OTG** serial, or remotely over **LoRa** through a **companion node** (BLE/USB) using remote admin. Built for off-grid mesh networks, ham radio and community LoRa operators. UI in English, German, Dutch and French, switchable without restart.

## Features

- **USB serial (OTG) and Bluetooth LE** connection: CH340, CP210x, FTDI, nRF52 CDC, ESP32, RP2040 and more; remote admin login to any repeater in the mesh via a companion node.
- **Auto-detection** of role (repeater/companion), firmware and feature set.
- **Startup scan:** strictly sequential read of hardware, radio, identity, routing, filters and regions, with every reply validated and matched to its command (tagged replies over LoRa).
- **Mesh-care mode:** temporarily lowers TX power during maintenance (`tempradio`); the firmware restores it on its own, even if the app disconnects.
- **Radio & region:** LoRa frequency, bandwidth, spreading factor, coding rate, TX power and duty cycle with country presets and compliance limits (EU ETSI EN 300 220).
- **Hardware & antenna:** board detection, antenna and cable-loss presets, ERP/EIRP calculator, power source (battery/USB/solar), status LEDs.
- **Identity & location:** node name, owner info, coordinates on an OpenStreetMap map, admin/guest passwords, keys.
- **Routing & adverts:** forwarding, path hash mode, loop detection, advert intervals, multi-ACKs and full **region management** (`region home/default/put/remove/allowf/denyf`).
- **Packet filters:** blacklist (Dutch MeshCore filter) and whitelist for channels, path prefixes, senders, text, hops and packet age, with dry-run. Repeater firmware from **1.19.1** with the DMC filter (e.g. `1.19.1-bw2`) uses the `dmc …` commands.
- **CLI console** with a complete, translated command reference and automatic retry over LoRa.
- **Backup & restore** of all settings, regions and filter lists as JSON; restore only sends what differs.
- **Firmware / OTA update** for nRF52 boards via the integrated official **Nordic BLE DFU** library: pick a DFU `.zip`, send `start ota` to the connected repeater or scan for a device in DFU mode, confirm by slider and follow the four phases with percentage and transfer rate.
- **Companion node configuration (2.0):** name, radio profile with presets, TX power, location from phone GPS or map, path hash mode, telemetry sharing, auto-add, BLE PIN, private key import/export, and the channel and direct messages decrypted by the node.
- **MCP AI bridge (2.0):** right-hand sidebar that starts a local MCP server on the phone's Wi-Fi (foreground service, bearer token, read-only by default; every write must be confirmed on the phone), so CLAUDiA or Claude Code can reach the paired LoRa node.
- **Confirmed saves:** a change counts as saved only once the repeater acknowledges it.
- **Bauhaus UI** with light and dark mode.

## Supported Firmwares & Hardware Profiles

| Firmware | Support |
|---|---|
| **MeshCore** (repeater, companion) | full: CLI variables, regions, remote admin via companion |
| **ZephCore** (repeater, companion) | full, plus packet filters (blacklist/whitelist) and LED control |
| **Dutch MeshCore** (filter) | DMC filter: `filter …`, or `dmc …` on repeater firmware from 1.19.1 (e.g. `1.19.1-bw2`) |
| **jhuebert/MeshCore** (community fork) | CLI reference & autocomplete: rule-based packet filter, battery guard, power/RX duty cycle, Radio2, ham mode, MeshClock, fleet scripts, bot, LoRa/online OTA, MQTT observer |
| **Sweden-Mesh LOU** (community fork) | CLI reference & autocomplete: auto-reply (`ar`), signed remote command (`rc`), signed pull OTA |

meshchōsei also knows the extra CLI commands of popular community forks such as **jhuebert/MeshCore** and **Sweden-Mesh (LOU)**. They are marked with their origin in the CLI help and autocomplete; critical ones (e.g. `ota apply`, `filter clear`) are never retried automatically over LoRa.

Built-in hardware profiles (transceiver, max TX power, typical pigtail loss): Heltec WiFi LoRa 32 V3/V3.2, RAK4631 WisBlock, Seeed XIAO nRF52840 / ESP32-S3 + Wio-SX1262, Seeed SenseCAP Solar Node P1/P1-Pro, Seeed Wio Tracker L1, LilyGO T-Beam / T-Beam Supreme, LilyGO LoRa32 T3-S3, Elecrow ThinkNode M1/M2, B&Q Station G2, plus a generic profile for any SX1262 board. Physically tested so far on the Seeed Wio Tracker L1; other boards are auto-detected or can be selected manually.

## Download & Installation

1. Download the APK from the **[latest release](https://github.com/meshchosei/meshchosei/releases/latest)**.
2. On your Android phone (Android 8.0 / API 26 or newer), allow installing apps from this source and open the APK.
3. Connect your repeater with a USB-OTG cable, or pair a MeshCore/ZephCore companion node via Bluetooth, and start the scan.

Build from source: JDK 17, Android SDK 34 – `./gradlew assembleDebug`.

## Versions

Android and desktop share one version number since **2.0**: `2.0` = major version, `2.x` (e.g. `2.1`) = new features, `2.0.x` (e.g. `2.0.1`) = bug fixes only. Each release on GitHub contains the Android APK and the Linux packages; both apps check `releases/latest` on start (offline: silently nothing) and only show a hint when a newer version exists.

### New in 2.0.6

- **`dmc` filter commands:** repeater firmware from 1.19.1 with the DMC filter is detected (`dmc ver`); filter pages, backup/restore, CLI help and suggestions then use `dmc …`. Older firmware keeps `filter …`.
- **Desktop:** the CLI suggestions and help switch to `dmc …` as well.
- **Clearer errors:** rejected filter commands state the cause and the next step; `Filter: error …` no longer counts as confirmation.

## Linux desktop (v2.0.6)

A landscape desktop app for Linux (Compose for Desktop, folder `linux/`, Gradle module `:desktop`) that shares the protocol, parser, hardware database, backup and translation code with the Android app. **Download** from the **[v2.0.6 release](https://github.com/meshchosei/meshchosei/releases/tag/v2.0.6)**: `meshchosei_2.0.6_amd64.deb` (PC, x86_64) or `meshchosei_2.0.6_arm64.deb` (Raspberry Pi 4/5 with 64-bit Raspberry Pi OS / Debian `arm64`). The `arm64` package is built automatically by CI on a native ARM64 runner (tests + `--selftest` of the packaged app, `.github/workflows/linux-arm64.yml`).

- **Connection:** USB serial (`/dev/ttyUSB*`, `/dev/ttyACM*`, jSerialComm) to a repeater or companion, or **Bluetooth LE** (BlueZ/D-Bus, PIN pairing in the app). Remote admin of repeaters over LoRa via a companion.
- **Repeater:** configuration, neighbours, CLI console with help, backup (JSON), clock, passwords, **position & map** (OpenStreetMap), **antenna & EIRP calculator** (EU/DE sub-band limits).
- **Companion node:** info, searchable contact list (reset path / delete), **decrypted channel and direct messages**, **node configuration** (name, radio profile with presets, TX power, position, path hash mode, telemetry sharing, auto-add, BLE PIN, private key import/export).
- **Firmware flasher (nRF52840, no external tools):** UF2 via the bootloader drive (found and mounted automatically with `udisksctl`) and nRF52 DFU `.zip` natively over USB serial (Nordic serial DFU in Kotlin).
- **AI bridge (MCP):** optional local MCP server + JSON-RPC on `127.0.0.1`, token-protected; every write action needs confirmation in the app (radio changes always). The private key is never available via MCP.

```bash
./gradlew :desktop:run                 # start (needs a full JDK with AWT, e.g. openjdk-21-jdk – not *-headless)
./gradlew :desktop:test                # unit tests (MCP tools, write guard, HTTP bridge, serial decoder)
./gradlew :desktop:packageDeb          # -> linux/build/compose/binaries/main/deb/meshchosei_2.0.6_amd64.deb
```

**Install** (Debian/Ubuntu, without `sudo`):

```bash
su -                                   # root shell
dpkg -i meshchosei_2.0.6_amd64.deb     # installs to /opt/meshchosei/
usermod -aG dialout <user>             # USB access to /dev/ttyUSB*, /dev/ttyACM*
exit                                   # then log out and back in
```

Details (permissions, MCP setup for Claude Code / Claude Desktop / Gemini CLI): see the German section [Linux-Desktop](#linux-desktop) and [`STYLE_GUIDE.md` §6](STYLE_GUIDE.md).

## License

Free software under the **GNU General Public License v3.0**. Provided without any warranty, developed with AI assistance. You are responsible for complying with your local radio regulations.

Third-party components: Jetpack Compose & Material 3 (Apache 2.0), usb-serial-for-android (MIT), Nordic Android DFU Library `no.nordicsemi.android:dfu` (BSD-3-Clause, Nordic Semiconductor ASA), OpenStreetMap map tiles (ODbL). See [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

---

<a id="deutsch"></a>

# meshchōsei – Konfigurator für MeshCore- und ZephCore-LoRa-Repeater (Deutsch)

**meshchōsei** (調整, jap. „Abstimmung, Feineinstellung“) ist eine native Android-App zur Konfiguration und Wartung von **MeshCore**- und **ZephCore**-LoRa-Repeatern, direkt per **USB-OTG** oder drahtlos über einen **Companion-Node** (BLE/USB) mit **Remote-Admin über LoRa**.

Oberfläche in **Deutsch, Englisch, Niederländisch und Französisch**, umschaltbar ohne Neustart.

**Download:** die aktuelle APK gibt es unter **[Releases → neueste Version](https://github.com/meshchosei/meshchosei/releases/latest)** (Android 8.0 oder neuer).

---

## Hauptfunktionen

| Bereich | Was die App kann |
|---|---|
| **Verbindung** | USB-Serial-OTG (CH340, CP210x, FTDI, nRF52-CDC, ESP32, RP2040 …) oder Companion-Node per BLE/USB; Remote-Admin-Login auf einen Repeater im Mesh. Automatische Erkennung von Rolle (Repeater/Companion), Firmware und Funktionsumfang. |
| **Start-Scan** | Ein streng sequentieller Durchlauf liest Hardware, Funk, Identität, Routing, Filter und Regionen einmal vollständig ein; jede Antwort wird geprüft und eindeutig ihrem Befehl zugeordnet (über LoRa mit `XX\|`-Antwort-Tags). |
| **Mesh-Schonmodus** | Senkt für Wartungsarbeiten die Sendeleistung temporär (`tempradio`); die Firmware stellt nach Ablauf selbstständig wieder her, auch wenn die App die Verbindung verliert. |
| **Hardware & Antenne** | Board-Erkennung, Antennen- und Kabeldämpfungs-Presets, ERP/EIRP-Berechnung, Versorgung (Akku/USB/Solar), Status-LEDs. |
| **Funk & Region** | LoRa-Parameter (Frequenz, Bandbreite, SF, CR), TX-Leistung und Duty-Cycle mit Länder-Presets und Compliance-Grenzen. |
| **Identität & Standort** | Name, Besitzer-Info, Koordinaten auf OpenStreetMap-Karte, Admin-/Gast-Passwort, Schlüssel. |
| **Routing & Adverts** | Weiterleitung, Pfad-Hash-Modus, Schleifen-Erkennung, Advert-Intervalle, Multi-ACKs sowie die komplette **Regionen-Verwaltung** (`region home/default/put/remove/allowf/denyf`). |
| **Paket-Filter** | Blacklist (Dutch-MeshCore-Filter) und Whitelist: Kanäle, Pfad-Präfixe, Absender, Texte, Hops, Paketalter, Dry-Run. `filter RESET` ist durch Slide-to-Confirm geschützt. Repeater-Firmware ab **1.19.1** mit DMC-Filter (z. B. `1.19.1-bw2`) wird mit den `dmc …`-Befehlen bedient. |
| **CLI-Konsole** | Freie Befehlseingabe mit vollständiger, übersetzter Befehlsübersicht; über LoRa ein automatischer Retry und klare Timeout-Meldung. |
| **Backup & Wiederherstellung** | JSON-Backup aller Variablen, Regionen und Filterlisten; Wiederherstellung per Abgleich (nur Abweichungen werden gesendet). |
| **Node-Konfiguration (2.0)** | Companion-Node: Name, Funkprofil mit Presets, Sendeleistung, Standort per Smartphone-GPS oder Karte, Pfad-Hash-Modus, Telemetrie teilen, Auto-Add, BLE-PIN, privaten Schlüssel importieren/exportieren sowie die vom Node entschlüsselten Kanal- und Direktnachrichten. |
| **MCP-KI-Brücke (2.0)** | Rechte Seitenleiste: lokaler MCP-Server im WLAN des Smartphones (Vordergrund-Dienst, Bearer-Token, standardmäßig nur lesend, jede Änderung wird auf dem Smartphone bestätigt) – damit erreichen CLAUDiA oder Claude Code den gekoppelten LoRa-Node. |
| **Firmware / OTA** | Firmware-Update für nRF52-Boards mit der integrierten, offiziellen **Nordic BLE DFU**-Bibliothek: DFU-`.zip` wählen, `start ota` an den verbundenen Repeater senden oder ein Gerät im DFU-Modus suchen, per Schieberegler bestätigen; Fortschritt in vier Phasen mit Prozent und Übertragungsrate. ESP32-Boards werden erkannt und nicht in den Nordic-Ablauf geschickt. |

Alle Änderungen gelten erst als gespeichert, wenn der Repeater sie **bestätigt** hat. Speichern-Buttons zeigen jederzeit, ob ungespeicherte Änderungen vorliegen.

### Versionen

Android und Desktop tragen seit **2.0** dieselbe Versionsnummer: `2.0` = Hauptversion, `2.x` (z. B. `2.1`) = neue Funktionen, `2.0.x` (z. B. `2.0.1`) = reine Fehlerkorrekturen. Jedes GitHub-Release enthält die Android-APK und die Linux-Pakete. Beide Apps prüfen beim Start `releases/latest` (offline: still nichts) und zeigen nur dann einen Hinweis, wenn eine neuere Version vorliegt.

### Neu in 2.0.6

- **`dmc`-Filterbefehle:** Repeater-Firmware ab 1.19.1 mit DMC-Filter wird erkannt (`dmc ver`); Filter-Seiten, Backup/Wiederherstellung, CLI-Hilfe und Vorschläge verwenden dann `dmc …`. Ältere Firmware bekommt weiter `filter …`.
- **Desktop:** CLI-Vorschläge und Befehls-Hilfe wechseln ebenfalls auf `dmc …`.
- **Klare Fehlermeldungen:** Abgelehnte Filter-Befehle nennen Ursache und nächsten Schritt; `Filter: error …` gilt nicht mehr als Bestätigung.

---

## Unterstützte Firmwares

| Firmware | Unterstützung |
|---|---|
| **MeshCore** (Repeater, Companion) | vollständig: CLI-Variablen, Regionen, Remote-Admin über Companion |
| **ZephCore** (Repeater, Companion) | vollständig, zusätzlich Paket-Filter (Blacklist/Whitelist) und LED-Steuerung |
| **Dutch MeshCore** (Filter) | DMC-Filter: `filter …`, ab Repeater-Firmware 1.19.1 (z. B. `1.19.1-bw2`) `dmc …` |
| **jhuebert/MeshCore** (Community-Fork) | CLI-Hilfe & Autovervollständigung: regelbasierter Paket-Filter, Akku-Schutz, Power/RX-Duty-Cycle, Radio2, Ham-Modus, MeshClock, Fleet-Skripte, Bot, LoRa-/Online-OTA, MQTT-Observer |
| **Sweden-Mesh LOU** (Community-Fork) | CLI-Hilfe & Autovervollständigung: Auto-Reply (`ar`), signierte Fernbefehle (`rc`), signierter Pull-OTA |

meshchōsei kennt zusätzlich die CLI-Befehle beliebter Community-Forks wie **jhuebert/MeshCore** und **Sweden-Mesh (LOU)**. In CLI-Hilfe und Autovervollständigung tragen sie ihren Herkunftsvermerk; kritische Befehle (z. B. `ota apply`, `filter clear`) werden über LoRa nie automatisch wiederholt.

Das Verhalten der App wird laufend gegen die Quelltexte von MeshCore und ZephCore geprüft. Wo eine Anforderung der Firmware widerspricht, folgt die App der Firmware.

## Hinterlegte Board-Profile (Hardware-Datenbank)

Für folgende Boards sind Hardware-Profile (Transceiver, maximale TX-Leistung und typische Pigtail-Dämpfung) anhand der Herstellerdaten und Firmware-Board-Strings hinterlegt (bislang physisch getestet mit dem Seeed Wio Tracker L1; weitere Boards werden automatisch erkannt oder können manuell gewählt werden):

- Heltec WiFi LoRa 32 V3 / V3.2
- RAK4631 / WisBlock
- Seeed XIAO nRF52840 / ESP32-S3 + Wio-SX1262
- Seeed SenseCAP Solar Node P1 / P1-Pro
- Seeed Wio Tracker L1
- LilyGO T-Beam / T-Beam Supreme
- LilyGO LoRa32 T3-S3
- Elecrow ThinkNode M1 / M2
- B&Q Station G2 (SX1262 + PA)
- sowie jedes andere SX1262-Board (generisches Profil)

---

## Bauhaus-UI

Die Oberfläche folgt einer strengen, an das Bauhaus angelehnten Formensprache (Details in [`STYLE_GUIDE.md`](STYLE_GUIDE.md)):

- **Farben:** Signalrot (Primäraktionen), Kobaltblau (Information), Ocker (Warnung) auf Carbon/Off-White, mit Hell- und Dunkelmodus.
- **Formen:** einheitlich `BauhausCornerShape` (2 dp): Karten, Buttons, Dialoge, Badges und eckige Schalter. Einzige runde Ausnahme ist das USB/BT-Verbindungs-Badge.
- **Bedienung:** genau ein roter Speichern-Button pro Karte, kurze einzeilige Button-Beschriftungen, Braille-Spinner für laufende Vorgänge, Scroll-Hinweise bei überlaufendem Inhalt.

---

## Bauen

Voraussetzungen: JDK 17, Android SDK 34 (minSdk 26 / Android 8.0).

```bash
./gradlew testDebugUnitTest   # Unit-Tests
./gradlew assembleDebug       # Debug-APK: app/build/outputs/apk/debug/app-debug.apk
```

Weitere Dokumente: [`ROADMAP.md`](ROADMAP.md) (Versionen), [`STYLE_GUIDE.md`](STYLE_GUIDE.md) (Design- und Protokollregeln), [`PRIVACY.md`](PRIVACY.md) (Datenschutz).

<a id="linux-desktop"></a>
## Linux-Desktop (v2.0.6)

**Download** im **[Release v2.0.6](https://github.com/meshchosei/meshchosei/releases/tag/v2.0.6)**: `meshchosei_2.0.6_amd64.deb` (PC, x86_64) oder `meshchosei_2.0.6_arm64.deb` (Raspberry Pi 4/5 mit 64-Bit-Raspberry-Pi-OS / Debian `arm64`). Das `arm64`-Paket baut die CI automatisch auf einem nativen ARM64-Runner (Tests + `--selftest` des fertigen Pakets, `.github/workflows/linux-arm64.yml`).

**Funktionen:**
- **Verbindung:** USB-Seriell (`/dev/ttyUSB*`, `/dev/ttyACM*`) zu Repeater oder Companion, oder **Bluetooth LE** (BlueZ, PIN-Kopplung in der App). Remote-Admin von Repeatern über LoRa per Companion.
- **Repeater:** Konfiguration, Nachbarn, CLI-Konsole mit Hilfe, Backup (JSON), Uhrzeit, Passwörter, **Position & Karte** (OpenStreetMap), **Antenne & EIRP** (Grenzwerte der EU/DE-Teilbänder).
- **Companion-Node:** Info, durchsuchbare Kontaktliste (Pfad zurücksetzen, Löschen), **entschlüsselte Kanal- und Direktnachrichten**, **Node-Konfiguration** (Name, Funkprofil mit Presets, Sendeleistung, Position, Pfad-Hash-Modus, Telemetrie teilen, Auto-Add, BLE-PIN, privaten Schlüssel importieren/exportieren).
- **Firmware-Flasher (nRF52840, ohne Zusatzprogramme):** UF2 über das Bootloader-Laufwerk (wird automatisch per `udisksctl` eingehängt) und nRF52-DFU-`.zip` nativ über USB-Seriell (Nordic Serial DFU in Kotlin).
- **KI-Brücke (MCP):** optionaler lokaler MCP-Server + JSON-RPC auf `127.0.0.1` mit Token; jede schreibende Aktion braucht eine Bestätigung in der App (Funkparameter immer). Der private Schlüssel ist über MCP nie erreichbar.

Eigenständige Desktop-App im Querformat (Compose for Desktop) im Ordner `linux/` (Gradle-Modul `:desktop`). Sie kompiliert die Android-freien Dateien der App (Protokoll, Parser, Board-Datenbank, Backup, Bauhaus-Theme) direkt aus `app/src/main/java` mit und nutzt `i18n.json` (DE/EN/NL/FR) plus `linux/src/main/resources/desktop-i18n.json`. Die Android-App bleibt unverändert.

**Voraussetzungen zum Bauen:** JDK 21. Für `./gradlew :desktop:run` muss es ein JDK **mit** AWT/Grafik sein (`openjdk-21-jdk`, nicht `*-headless`); `runDistributable` und das `.deb` bringen ihre eigene Runtime mit.

```bash
./gradlew :desktop:run                 # App starten (Fenster 1200 × 760 dp; braucht JDK mit AWT)
./gradlew :desktop:runDistributable    # Alternative: startet das gebündelte Runtime-Image (läuft auch mit headless-JDK)
./gradlew :desktop:test                # Unit-Tests: MCP-Tools, Schreibschutz, HTTP-Brücke, Seriell-Decoder
./gradlew :desktop:createDistributable # lauffähiges Bundle: linux/build/compose/binaries/main/app/meshchosei/bin/meshchosei
./gradlew :desktop:packageDeb          # Paket: linux/build/compose/binaries/main/deb/meshchosei_2.0.6_amd64.deb
```

### Installation (Debian-Paket, ohne `sudo`)

```bash
su -                                            # Root-Shell (Root-Passwort)
dpkg -i /pfad/zu/meshchosei_2.0.6_amd64.deb     # installiert nach /opt/meshchosei/
apt-get -f install                              # nur falls dpkg fehlende Abhängigkeiten meldet
usermod -aG dialout <benutzer>                  # USB-Zugriff auf /dev/ttyUSB*, /dev/ttyACM* (Arch: Gruppe uucp)
exit
```

Danach einmal ab- und wieder anmelden, damit die Gruppe `dialout` wirkt (Prüfen: `groups`). Gestartet wird über den Menüeintrag *meshchosei* (Kategorien `Network;HamRadio;Utility;`) oder `/opt/meshchosei/bin/meshchosei`. Für BLE muss BlueZ laufen (`systemctl status bluetooth`); PIN-geschützte Nodes koppelt die App selbst – die PIN wird beim Verbinden in einem Dialog abgefragt. Deinstallation als root: `dpkg -r meshchosei`.

### KI-Brücke (MCP / JSON-RPC)

Im Menü unten (oder unter *Basis → KI-Brücke*) per Bauhaus-Schalter einschalten. Der Server lauscht **nur** auf `http://127.0.0.1:47913/mcp`, verlangt ein Bearer-Token (in der App kopierbar) und prüft `Host`/`Origin` gegen DNS-Rebinding.

| Client | Einbindung |
| --- | --- |
| Claude Code | `claude mcp add --transport http meshchosei http://127.0.0.1:47913/mcp --header "Authorization: Bearer <TOKEN>"` |
| Claude Desktop | `claude_desktop_config.json`: `{"mcpServers":{"meshchosei":{"command":"/opt/meshchosei/bin/meshchosei","args":["--mcp-stdio"]}}}` – Adapter zur laufenden App |
| Gemini CLI | `~/.gemini/settings.json`: `{"mcpServers":{"meshchosei":{"httpUrl":"http://127.0.0.1:47913/mcp","headers":{"Authorization":"Bearer <TOKEN>"}}}}` |
| Skripte | JSON-RPC direkt: `{"jsonrpc":"2.0","id":1,"method":"get_connection_status"}` |

**Tools – lesen (sofort):** `list_ports`, `get_connection_status`, `get_repeater_config`, `get_companion_info`, `get_neighbors`, `get_logs`, `export_backup_json`, `get_companion_config`, `get_companion_contacts`, `get_companion_messages`.
**Tools – steuern (geschützt):** `connect_device`, `login_repeater`, `set_repeater_param`, `send_advert`, `reboot_device`, `set_companion_config` (Funkprofil und Sendeleistung immer mit Bestätigung), `send_companion_message` (Kanal- oder Direktnachricht, `text` + `channel` bzw. `recipient`, höchstens 120 Zeichen).

Schreibschutz-Stufen: *Nur lesen* · *Bestätigen* (Standard, jede steuernde Aktion als Rückfrage in der App) · *Freigeben* (kritische Aktionen wie Funkparameter, Sendeleistung, Weiterleitung, Neustart brauchen trotzdem immer ein OK). `prv.key` und Passwörter sind über die Brücke immer gesperrt; gespeicherte Repeater-Passwörter nutzt `login_repeater`, ohne sie der KI zu zeigen.

---

## Hinweis

Diese Software wurde mit KI-Unterstützung entwickelt und wird **ohne jegliche Gewährleistung** bereitgestellt. Du bist selbst dafür verantwortlich, die in deinem Land geltenden Funkvorschriften einzuhalten (in der EU: ETSI EN 300 220 und nationale Frequenzpläne).

## Lizenz

meshchōsei ist freie Software unter der **GNU General Public License v3.0 (GPLv3)**. Du darfst sie nutzen, untersuchen, verändern und unter denselben Bedingungen weitergeben.

Verwendete Bibliotheken: Jetpack Compose & Material 3 (Apache 2.0), usb-serial-for-android (MIT), Nordic Android DFU Library `no.nordicsemi.android:dfu` (BSD-3-Clause, Nordic Semiconductor ASA). Kartendaten © OpenStreetMap-Mitwirkende (ODbL). Details und Lizenztexte: [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

🄯2026 AHGH
