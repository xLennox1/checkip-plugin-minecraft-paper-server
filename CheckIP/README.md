# CheckIP 2.0 (Paper-Plugin)

Staff-Werkzeuge für deinen Server:

| Befehl | Zweck | Permission |
|---|---|---|
| `/checkip <Name>` | verknüpfte Accounts (gleiche IP), **Banns**, **VPN/Proxy-Status** | `checkip.use` |
| `/moneylog <Name> [Seite]` | Geld-Bewegungen eines Spielers | `checkip.moneylog` |
| `/cmdlog <Name> [Seite]` | die letzten Befehle eines Spielers | `checkip.cmdlog` |
| `/checkip money log <Name> [Seite]` | Geld-Log (Alias) | `checkip.moneylog` |
| `/checkip cmd log <Name> [Seite]` | Befehls-Log (Alias) | `checkip.cmdlog` |
| `/massban <Name>` | gemeinsame-IP-Accounts anzeigen; optional mit `exclude`/`include` anpassen, dann `confirm` | `checkip.massban` |
| `/checkip import` | alte Logins aus `logs/` übernehmen | `checkip.admin` |
| `/checkip reload` | Config neu laden | `checkip.admin` |

Weitere Rechte: `checkip.showip` (IPs im Chat sehen, nur wenn `show-ips: true`), `checkip.notify` (Meldung bei VPN-Join).
Alle sind standardmäßig nur für OPs. Für dein Team z. B. `lp group <Gruppe> permission set checkip.use true`.

Bei jedem Beitritt prüft CheckIP, ob der Spieler dieselbe IP wie bereits bekannte Accounts verwendet, und meldet Treffer an Teammitglieder mit `checkip.notify`. Die automatische Erkennung nutzt nur gespeicherte Login-Daten (seit Installation oder Import). Optional kann `bans.auto-ban-linked-alts: true` einen neu beigetretenen Spieler bannen, wenn ein bereits gebannter Account dieselbe IP verwendet hat. Standardmäßig ist dies deaktiviert. VPN-IP-Treffer (wenn erkannt) und `ignored-ips` lösen keinen automatischen Bann aus. Gemeinsame Anschlüsse können zu Fehlalarmen führen; teste die Erkennung daher zunächst ohne Auto-Bann.

`/massban <Name>` zeigt vor dem Bann die Liste aller direkt über bekannte, nicht ignorierte IPs verknüpften Accounts einschließlich des Ziel-Accounts. Mit `/massban exclude <Account>` schließt du einzelne Treffer aus, mit `/massban include <Account>` nimmst du sie wieder auf. Erst `/massban confirm` führt den Bann der ausgewählten Accounts aus; die Bestätigung gilt 30 Sekunden und wird erneuert, wenn sich die Trefferliste geändert hat (Ausschlüsse werden dann zurückgesetzt). Indirekte Treffer und erkannte VPN-IPs werden nicht einbezogen. Der Befehl benötigt `checkip.massban` (standardmäßig OP). Prüfe die Vorschau sorgfältig: Spieler in Haushalten oder gemeinsam genutzten Netzwerken können dieselbe IP haben.

Das Audit-Log ist standardmäßig aktiviert (`logs.audit.enabled`) und zeichnet u. a. `/checkip`-Abfragen, Log-Ansichten, Import/Reload sowie Massenbann-Vorschau, Ausschlüsse und Bestätigungen mit Akteur und Ziel auf. Es enthält keine IP-Adressen und wird nach `logs.audit.retention-days` Tagen gelöscht. Dateien liegen unter `plugins/CheckIP/logs/audit/`.

## Bauen

JDK 21 + Maven: `mvn clean package`, dann `target/CheckIP-2.0.0.jar` in `plugins`. Die alte Version einfach ersetzen:
Daten und Config bleiben erhalten, neue Optionen kommen automatisch mit Standardwerten
(um sie in der `config.yml` zu sehen, die Datei umbenennen und neu erzeugen lassen).

## /checkip

* zeigt den Account, die verknüpften Accounts (mit online/offline/**gebannt**, zuletzt gesehen) und eine Zeile
  "Gebannte Accounts"; gebannte stehen in der Liste oben.
* **Bann-Quellen:** die normale Server-Bannliste und, wenn installiert, **LiteBans**. Andere Ban-Plugins werden nur erkannt,
  wenn sie in die Server-Bannliste schreiben.
* **VPN/Proxy:** die IPs werden über einen Reputationsdienst geprüft (Standard ip-api.com, alternativ proxycheck.io).
  Ergebnisse werden gespeichert, jede IP wird nur selten angefragt. Neue Spieler werden beim Join geprüft; das Team bekommt
  eine Meldung (`checkip.notify`). Bei `/checkip` für ältere Spieler läuft die Prüfung im Hintergrund, in ein paar Sekunden den Befehl
  einfach nochmal ausführen.
  Optional bannen `vpn.auto-ban-players: true` und `vpn.auto-ban-reason` Spieler automatisch, sobald eine VPN-/Proxy-IP bestätigt erkannt wurde. Das ist standardmäßig deaktiviert und setzt `vpn.enabled: true` sowie `vpn.check-on-join: true` voraus. Hosting- und Mobilfunk-Erkennung richten sich nach `vpn.flag-hosting` bzw. `vpn.flag-mobile`.
* **Was ein VPN bedeutet:** Hinter einem VPN sieht der Server nicht die echte IP, deshalb kann man darüber keine Accounts
  zuverlässig zusammenführen. Das Plugin erkennt das VPN, markiert es und behandelt Treffer über VPN-IPs vorsichtig:
  Sie erscheinen nicht als sichere Verknüpfung, sondern getrennt unter **"Unsichere Treffer"**
  (`vpn.ignore-vpn-ips-in-links`, `vpn.show-uncertain`). So gibt es keine Fehlalarme, aber du siehst trotzdem, wer dieselbe VPN-IP nutzt.
  Wer immer ein VPN nutzt, wird nur als "VPN" geflaggt, nicht aufgedeckt. Kein Dienst erkennt alle VPNs.

## Money-Log

Funktioniert mit jedem **Vault**-Economy-Plugin (EssentialsX, CMI, XConomy ...). Vault meldet selbst keine Transaktionen, daher
vergleicht das Plugin alle 2 Sekunden die Kontostände der Online-Spieler (`logs.money.poll-interval-ticks`).

* Jede Änderung wird mit alt/neu, Zeit und - wenn kurz davor ein Befehl lief - dem Befehl (z. B. `/pay Kumpel 500`) gespeichert.
* Gleich große Gewinne und Verluste zweier Spieler im selben Durchlauf werden als **Überweisung** erkannt ("an Kumpel" / "von Kumpel").
* Änderungen, während jemand offline ist (z. B. Zahlung an einen Offline-Spieler), werden beim nächsten Join erkannt.
* Grenzen: Mehrere Änderungen innerhalb eines Intervalls werden zusammengefasst. Die genaue Quelle (Shop, Plugin) kennt Vault nicht.
  Die Coins aus dem Strength-SMP-Plugin sind keine Vault-Währung und stehen hier nicht drin.
* Ohne Vault-Economy zeigt `/moneylog` einen Hinweis.

## Befehls-Log

* Alle Befehle der Spieler mit Zeit, Welt und Position (Hover); Klick kopiert den Befehl. Blockierte Befehle sind markiert.
* **Nie gespeichert** werden Befehle aus `logs.commands.ignored` (`/login`, `/register`, ... - Passwörter!).
* **Ohne Inhalt gespeichert** werden Befehle aus `logs.commands.redacted` (`/msg`, `/tell`, `/r` ...). Wenn dein Team Privatnachrichten
  einsehen soll, nimm sie aus der Liste (Datenschutz beachten).
* Aufbewahrung: 30 Tage (`retention-days`), Money-Log 90 Tage. Alte Tagesdateien werden automatisch gelöscht.

## Datenschutz

IP-Adressen, Befehle und Kontostände sind personenbezogene Daten. Weise in der Datenschutzerklärung darauf hin und vergib die
Rechte nur an vertrauenswürdige Teammitglieder. **Die VPN-Prüfung sendet IPs an einen externen Dienst** (`vpn.enabled: false` schaltet das ab).
ip-api.com ohne Key ist nur für nicht-kommerzielle Nutzung erlaubt und läuft unverschlüsselt (HTTP); `PROXYCHECK` nutzt HTTPS.

## Dateien

```
plugins/CheckIP/config.yml
plugins/CheckIP/data.tsv            Accounts und IPs
plugins/CheckIP/vpn-cache.tsv       VPN-Ergebnisse je IP
plugins/CheckIP/balances.tsv        letzte bekannte Kontostände
plugins/CheckIP/logs/money/*.tsv    Money-Log (eine Datei pro Tag)
plugins/CheckIP/logs/commands/*.tsv Befehls-Log (eine Datei pro Tag)
plugins/CheckIP/logs/audit/*.tsv    Audit-Log für sensible Aktionen (eine Datei pro Tag)
```

## Hinter einem Proxy (BungeeCord/Velocity)

Ohne IP-Forwarding sieht der Server nur die Proxy-IP. Aktiviere das Forwarding oder trage die Proxy-IP unter `ignored-ips` ein.
