# CheckIP 3.1.0 für Paper 1.21.11

CheckIP vergleicht Accounts, verwaltet Profilbanns und Chatsperren und führt Teamprotokolle. Du brauchst Java 21. Vault und LiteBans sind optional.

[Plugin herunterladen](https://github.com/FightyArchive/CheckIP-Paper/releases/tag/v3.1.0) · [Vorlagen ansehen](src/main/resources/reasons.yml)

## 21 vorgefertigte Gründe

`/checkip reasons` oder `/checkip gruende` zeigt alle verfügbaren Vorlagen. Mit `/checkip reasons ban` oder `/checkip reasons mute` kannst du die Liste eingrenzen. Nach dem Spielernamen schlägt Tab passende Kürzel und Zeitangaben vor.

| Befehl | Ergebnis mit den Standardwerten |
|---|---|
| `/checkip mute Alex spam` | 30 Minuten Chatsperre wegen wiederholter Nachrichten |
| `/checkip ban Alex hacking` | 30 Tage Bann wegen unerlaubter Spielhilfen |
| `/checkip ban Alex 3d #griefing` | Der Text der Vorlage gilt für drei Tage. Die Vorlage bleibt unverändert. |
| `/checkip reasons set mute spam 45m Wiederholter Chat-Spam` | Ändert Dauer und Text der Vorlage für künftige Fälle |
| `/checkip reasons set ban event 2h Störung eines Events` | Legt eine neue Vorlage an |
| `/checkip reasons remove ban event` | Entfernt die neue Vorlage |

**Im Spiel bearbeiten** geht mit `checkip.reasons.edit` (standardmäßig OP). Klicke in der Liste auf eine Vorlage. CheckIP füllt den Bearbeitungsbefehl in deiner Chatzeile aus. Ändere Dauer oder Text und drücke Enter zum Speichern. Ein neues Kürzel erstellt eine weitere Vorlage. Für die Anwendung gelten weiterhin `checkip.ban` und `checkip.mute`.

Die 11 Bannvorlagen sind `hacking`, `xray`, `autoclicker`, `griefing`, `diebstahl`, `scamming`, `duping`, `bugusing`, `teaming`, `spawnkill` und `bannumgehung`. Die 10 Mute-Vorlagen sind `spam`, `caps`, `beleidigung`, `provokation`, `werbung`, `diskriminierung`, `drohung`, `belaestigung`, `daten` und `impersonation`. Die Zeiten sind Vorschläge. Passe sie vor dem ersten Einsatz an deine Serverregeln an.

Änderungen werden sofort in `plugins/CheckIP/reasons.yml` gespeichert. Aktive Strafen bleiben unberührt. Für manuelle Dateiänderungen gibt es `/checkip reload`. Kürzel bestehen aus 1–24 Zeichen, beginnen mit einem Buchstaben und erlauben a–z, 0–9, Bindestrich und Unterstrich. `perm` und `permanent` sind reserviert.

## Installation und Update von 2.0 oder 3.0

1. Stoppe den Server. Sichere den Ordner `plugins/CheckIP/` und die bisherige Plugin-JAR außerhalb von `plugins/`. Das Backup der alten Version kann IP-Adressen enthalten. Bewahre es geschützt auf.
2. Ersetze die bisherige CheckIP-JAR durch `plugins/CheckIP-3.1.0.jar`. Lass nur eine Version im Pluginordner.
3. Setze in der `server.properties` des Servers [`log-ips=false`](https://docs.papermc.io/paper/reference/server-properties/#log-ips), wenn auch Paper selbst Spieleradressen in seinen Login-Logs ausblenden soll. Prüfe eigene Proxys und andere Plugins separat.
4. Starte den Server. Prüfe die Konsole auf Meldungen von CheckIP. Teste mit einem zweiten Account zunächst `/checkip mute Alex 30s Test`, dann `/checkip unmute Alex`. Ersetze Alex jeweils durch den Spielernamen.

Beim ersten Start wandelt CheckIP die alten Klartextadressen in `data.tsv` und `vpn-cache.tsv` in servergebundene HMAC-SHA-256-Kennungen um. Die gespeicherten Verknüpfungen bleiben damit vergleichbar. Lokale Loopback-Adressen werden ausgelassen. **Sichere die neu erzeugte Datei `ip.key` gemeinsam mit den Daten.** Bei fehlendem oder unpassendem Schlüssel für eine bereits umgestellte Kontodatei bricht der Start ab. Stelle dann das zusammengehörige Dateipaar wieder her. Für ein Downgrade brauchst du die alte Datensicherung.

Deine bisherige `config.yml` bleibt erhalten. Fehlende Einträge bekommen die eingebauten Standardwerte. Die aktuelle Vorlage steht im Quellcode unter `src/main/resources/config.yml`. Nach Änderungen an dieser Datei im Pluginordner genügt `/checkip reload`.

## Banns und Mutes

Nutze die ausgeschriebenen Befehle mit `/checkip`, wenn andere Plugins oder Minecraft ebenfalls `/ban` oder `/mute` registrieren. Die Kurzformen `/ban`, `/unban`, `/mute` und `/unmute` sind ebenfalls enthalten.

| Beispiel | Wirkung | Berechtigung |
|---|---|---|
| `/checkip ban Alex 7d Griefing` | Sperrt das Profil für sieben Tage und wirft den Spieler vom Server | `checkip.ban` |
| `/checkip ban Alex perm Regelverstoß` | Sperrt das Profil dauerhaft | `checkip.ban` |
| `/checkip unban Alex` | Hebt den Paper-Profilbann auf | `checkip.unban` |
| `/checkip mute Alex 30m Spam` | Sperrt Chat und Nachrichtenbefehle für 30 Minuten | `checkip.mute` |
| `/checkip mute Alex perm Beleidigungen` | Sperrt den Chat dauerhaft | `checkip.mute` |
| `/checkip unmute Alex` | Hebt den CheckIP-Mute auf | `checkip.unmute` |

- Ohne Vorlage ist die Dauer Pflicht. Nutze eine positive Zahl mit `s` (Sekunden), `m` (Minuten), `h` (Stunden), `d` (Tage) oder `w` (Wochen). Das Maximum sind 3650 Tage. Nur `perm` und `permanent` erzeugen eine dauerhafte Sperre.
- Der Grund ist optional und darf bis zu 160 Zeichen lang sein. Ohne Angabe gilt `moderation.default-reason`. Angezeigte Zeiten nutzen die Zeitzone des Servers.
- Die Befehle verwenden die UUID. Online-Spieler und bekannte Offline-Spieler sind möglich. Eine bestehende Sperre muss zuerst aufgehoben werden. Selbstmoderation ist gesperrt.
- Banns stehen in Papers [Profil-Bannliste](https://jd.papermc.io/paper/1.21.11/org/bukkit/ban/ProfileBanList.html). `/checkip unban` kann dort auch Banns anderer Quellen aufheben. LiteBans wird nur für die Anzeige und die optionale Erkennung abgefragt. Für seine eigenen Sperren bleibt LiteBans zuständig.
- Mutes werden in `mutes.tsv` gespeichert und gelten nach Neustarts weiter. CheckIP blockiert den Paper-Chat und Befehle aus `mutes.blocked-commands`, auch mit Präfix wie `/minecraft:msg`. Ergänze eigene Befehle und Aliase von Chat-Plugins. Eigene Chatkanäle, die diese Ereignisse umgehen, sowie Sprachchat werden separat verwaltet.
- Alle Rechte sind standardmäßig OPs vorbehalten. Gib Teammitgliedern nur die jeweils benötigten Rechte. Für das Aufheben einer Sperre gibt es ein separates Recht.

## Konten und Protokolle

| Befehl | Wirkung | Berechtigung |
|---|---|---|
| `/checkip Alex` | Letzter Login, verknüpfte Accounts, Online-, Bann- und Mute-Status | `checkip.use` |
| `/massban Alex` | Erstellt eine Vorschau der direkt verknüpften Accounts | `checkip.massban` |
| `/cmdlog Alex 1` | Zeigt die zuletzt verwendeten Befehle und markiert blockierte Befehle | `checkip.cmdlog` |
| `/moneylog Alex 1` | Zeigt Änderungen des Vault-Kontostands | `checkip.moneylog` |
| `/checkip import` | Liest erkennbare Logins aus vorhandenen Paper-Logs ein | `checkip.use` und `checkip.admin` |
| `/checkip reload` | Lädt die Konfiguration neu | `checkip.use` und `checkip.admin` |

Bei `/checkip Alex` sehen Moderatoren mit dem jeweiligen Sperr- oder Entsperrrecht zusätzlich Grund und Endzeit von Paper-Banns und CheckIP-Mutes. Teammitglieder mit `checkip.notify` erhalten Hinweise zu gemeinsamen Anschlüssen und erkannten VPNs.

**Ein gemeinsamer Anschluss beweist keinen Zweitaccount.** Prüfe die Vorschau besonders bei Familien und geteilten Netzwerken. Mit `/massban exclude Sam` nimmst du einen Account aus der Auswahl, mit `/massban include Sam` wieder auf. Du selbst bleibst ausgeschlossen. `/massban confirm` sperrt die Auswahl dauerhaft. Die Vorschau gilt 30 Sekunden. Bei einer geänderten Trefferliste musst du die Auswahl erneut prüfen und bestätigen. Erkannte VPN-Adressen, ignorierte Adressen und indirekte Treffer sind ausgeschlossen. Automatische Banns sind in der Standardkonfiguration deaktiviert.

`/checkip cmd log Alex` und `/checkip money log Alex` sind ebenfalls möglich. Die Listen unter `logs.commands.ignored` und `logs.commands.redacted` steuern, welche Befehle ganz entfallen oder nur ohne Inhalt gespeichert werden. Ergänze Befehle für Passwörter und private Nachrichten eigener Plugins. Das Money-Log nutzt Vault und vergleicht periodisch die Kontostände. Gleich große Gegenbuchungen sind ein Hinweis auf eine Überweisung. Mehrere Änderungen innerhalb eines Intervalls können zusammenfallen.

## IP-Schutz und VPN-Prüfung

- CheckIP zeigt weder Spieleradressen noch die Vergleichskennungen an. Auch alte Einstellungen wie `show-ips: true` und das frühere Recht `checkip.showip` ändern das nicht.
- CheckIP filtert IPv4- und IPv6-Adressen auch aus neuen Befehls-, Money- und Audit-Einträgen, Moderationsgründen und der Anzeige alter Protokolle einschließlich der Kopierfunktion. Bereits gespeicherte Logdateien, Backups, manuelle Einträge in `ignored-ips` und die Logs anderer Software bleiben unverändert. Vermeide persönliche Daten in Freitexten. Für den Import braucht CheckIP alte Login-Zeilen, die noch Adressen enthalten.
- Accountnamen, Kennungen, Befehle und Kontostände sind sensible Daten. Schütze den Pluginordner samt Schlüssel. Wer Zugriff auf den Schlüssel hat, kann bekannte Adressen mit Kennungen abgleichen.
- Externe VPN-Abfragen sind auch beim Update standardmäßig aus. Nur wenn du `vpn.allow-external-requests: true` setzt, kann eine aktuelle Spieleradresse über HTTPS an den konfigurierten Anbieter gehen. `PROXYCHECK` ist die neue Voreinstellung. `IP_API` braucht einen Pro-Schlüssel. Ein altes `vpn.enabled: false` schaltet Abfragen weiterhin ab. Frühere Adressen lassen sich aus dem Kontenindex nicht erneut abfragen.
- Hinter einem Proxy muss die Adressweiterleitung korrekt eingerichtet sein. Sonst kann CheckIP alle Spieler demselben Anschluss zuordnen. Nimm die Proxy-Adresse ggf. in `ignored-ips` auf.

## Bauen und prüfen

Mit JDK 21 und Maven im Ordner `CheckIP` den Befehl `mvn clean package` ausführen. Die Datei entsteht unter `target/CheckIP-3.1.0.jar`. JUnit und Mockito werden nur für die Tests verwendet. Die Tests simulieren die Schnittstellen von Paper und verwenden temporäre Dateien. Die Kompatibilität mit den Plugins deines konkreten Servers lässt sich am besten auf einem Testserver prüfen.

Grundlage ist [CheckIP 2.0.0 von xLennox1](https://github.com/xLennox1/checkip-plugin-minecraft-paper-server/tree/7397045ab8dde0a4f73eb7e5d825380b2cbba90c/CheckIP).
