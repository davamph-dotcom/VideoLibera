# Changelog

## [2.3.1] - 2026-12-24

- Aggiornamenti OTA: sezione Aggiornamenti in Aspetto, controllo manuale via update.json, download con verifica SHA-256/package/firma e conferma Android (niente installazione silenziosa).


## [2.3.0] - 2026-12-22

- Client VideoLibera Server (Server casa sul notebook, porta 8790,
  ffmpeg/NVENC): configurazione URL/token nella card Server casa
  (ingranaggio), token salvato solo cifrato AES-GCM/KeyStore, test
  connessione con identità servizio e motore dichiarato, avviso
  connessione smart Tailscale/LAN/HTTP pubblico, import QR
  (fotocamera di sistema o foto del QR) oppure valori manuali dal TXT
  del server sul Desktop.
- Converti: scelta elaborazione Telefono / Server casa per file, con
  gli stessi parametri (formato/codec, risoluzione, fps, bitrate,
  taglio, rotazione, crop) mappati sul protocollo server. FLAC/WAV,
  Fluidifica 30→60 fps e frequenza/canali audio restano locali,
  dichiarati in UI.
- Editor: export sul Server casa per clip video singola con taglio;
  timeline multi-clip, foto/audio, velocità/volume/testo/sottotitoli
  restano rendering locale dichiarato.
- Consenso esplicito prima di ogni upload con dimensione e
  destinazione; upload a blocchi con ripresa, progresso e notifica in
  background, motore NVENC/CPU dichiarato, download risultato con
  ripresa in Download/VideoLibera, annulla reale (job annullato e
  cancellato sul server). Server non raggiungibile: l'app lo dichiara
  e propone l'elaborazione sul telefono, mai fallback silenzioso.
  Fuori casa via Tailscale: se la connessione è in relay l'upload di
  video grandi può essere lento.

## [2.2.0] - 2026-12-21

- Prima pubblicazione pubblica del codice sorgente su GitHub.
- Repository pubblicato con licenza GPL-3.0.
