# Fox Remote 🦊

PS5-Bildschirm aufs Handy holen und die Konsole vom Handy aus steuern (Remote Play), im Fox-Stil. Design by Mr.Fox.

## Was die App kann

- Findet deine PS5 (oder PS4) im WLAN und weckt sie aus dem Ruhemodus
- Koppeln mit dem 8-stelligen Code von der Konsole
- Zeigt die Oberfläche der PS5 live auf dem Handy, bis 1080p mit 60 fps
- Tasten auf dem Bildschirm, oder ein echter Controller (DualSense, DualShock 4, Xbox …)
- Unterwegs spielen über das PlayStation Network
- In-App-Update: Einstellungen › App-Update

## Einrichten

1. Auf der PS5: **Einstellungen › System › Remote Play › Remote Play aktivieren**
2. Zum Aufwecken: in den Energiespar-Einstellungen **„Mit dem Internet verbunden bleiben“** und **„Einschalten der PS5 über das Netzwerk aktivieren“** einschalten
3. Fox Remote öffnen, Konsole antippen, drei Schritte zum Koppeln folgen (Sony-Anmeldung für die Konto-ID, dann Code von **Einstellungen › System › Remote Play › Gerät verknüpfen** eingeben)

## Download

Neueste APK: [Releases](https://github.com/Djlover007/Fox-Remote/releases/latest)

## Gejailbreakte PS5 ohne PSN

Im Menü „Konsole hinzufügen“ › **PS5 ohne PSN (Jailbreak)**:

1. **Konto offline aktivieren (einmalig):** Fox Remote startet [websrv](https://github.com/ps5-payload-dev/websrv), überträgt [OffAct](https://github.com/ps5-payload-dev/offact) per FTP nach `/data/homebrew/OffAct` und öffnet es auf dem Fernseher. Dort Konto wählen, vorgeschlagene ID bestätigen, PS5 neu starten.
2. **Code holen und koppeln:** Fox Remote schickt [rp-get-pin](https://github.com/idlesauce/ps5-remoteplay-get-pin) an den Payload-Loader (Port 9021), liest Code und Konto-ID aus und koppelt sofort. Alternativ zeigt [LinkDev](https://github.com/ps5-payload-dev/linkdev) beides auf dem Fernseher.

Die Payloads werden zur Laufzeit direkt von den GitHub-Releases ihrer Entwickler geladen.

## Herkunft und Lizenz

Fox Remote basiert auf [Momiji](https://github.com/yazanj082/momiji) von Yazan Jarrar, das auf Chiaki und chiaki-ng aufbaut. Lizenz: AGPL-3.0 (siehe `COPYING` und `LICENSES`). Der Quellcode bleibt deshalb öffentlich. Original-Beschreibung: `README.momiji.md`.

Nicht mit Sony Interactive Entertainment verbunden. PlayStation und PS5 sind Marken von Sony Interactive Entertainment.
