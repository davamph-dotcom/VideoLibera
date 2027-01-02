# Changelog

## [2.7.0] - 2027-01-02

- **UI ibrida approvata (quarta app dopo CasaLibera 2.1.5,
  SuiteLibera 1.0.7 e VoceLibera 2.8.0)**. Schema A compatto:
  header ridotto con icona, stato (Converti, Editor, Karaoke,
  Scarica, Storie, Server casa) in una sola riga scorribile,
  chip di sezione piccoli in una riga orizzontale scorribile con
  etichette sempre intere (mai spezzate o troncate: a carattere
  grande la riga scorre), descrizione sezione in una riga
  scorribile e contenuto video/editor subito sotto a piena
  altezza, con margini ridotti.
- Schema B collassabile dichiarato solo dove il contenuto domina:
  nell'Editor anteprima e timeline restano sempre visibili in
  testa; controlli clip, montaggio automatico ed export stanno
  sotto, collassabili chiusi di default con titolo visibile e
  pulsante Mostra/Nascondi (anche in layout largo, colonna
  secondaria). Collassare non ferma lavori né perde il progetto:
  stato in EditorSession, avanzamento analisi/export sempre nella
  riga di stato in testa.
- Nessuna funzione rimossa: convertitore con preset e
  Fluidifica, editor con analisi locale, karaoke classico e IA,
  download YouTube con HDR dichiarato, divisione Storie/Stato,
  Server casa con consenso a ogni invio, Aspetto, Le tue app,
  Info/limiti e log copiabile invariati. Insets navbar/status
  bar e fine scroll sopra l'ingranaggio Aspetto invariati;
  stessa firma, aggiornamento diretto con dati preservati.

## [2.6.0] - 2027-01-01

- **Riorganizzazione UI (piano suite, una app alla volta)**:
  prima schermata Converti (azione principale), stato sempre
  visibile in testa (coda Converti, Editor, Karaoke, Scarica,
  Storie, Server casa) e menu "Cosa vuoi fare?" con una sezione
  alla volta: Converti, Editor, Karaoke, Scarica e Storie
  (sezione esistente conservata). Indietro da una sezione torna
  a Converti, da Converti chiede conferma uscita come prima.
- Nessuna funzione rimossa: convertitore con preset e
  Fluidifica, editor con analisi locale, karaoke classico e IA,
  download YouTube con HDR dichiarato, divisione Storie/Stato,
  Server casa con consenso a ogni invio, Aspetto, Le tue app,
  Info/limiti e log copiabile invariati.
- Campi e stato restano in memoria cambiando sezione: oltre a
  coda, progetto editor, base/testo karaoke, link Scarica e
  video Storie, ora anche aspetto/qualità/sfondo/preset karaoke,
  testo in modifica, posizione anteprima, canzone/lingua/testo
  Karaoke IA e scelta Telefono/Server casa dell'export Editor.
  Lavori in background e riproduzioni non si fermano.
- Etichette intere in FlowRow (a carattere grande i chip vanno
  a capo interi), contenuto con fine scroll sopra
  l'ingranaggio, ingranaggio Aspetto flottante in basso a destra
  sollevato sopra la barra di sistema; pressione lunga =
  pannello rapido come prima. Stessa firma, aggiornamento
  diretto con dati preservati.

## [2.5.2] - 2026-12-31

- Correzione karaoke IA/Server casa: un job appena avviato veniva
  dichiarato fallito con errore "null" al primo controllo di stato,
  perché il JSON `error: null` veniva letto come testo. Ora i campi
  nullable del server (errore, risultato, motore) sono interpretati
  correttamente e un job in esecuzione non risulta più fallito.
  Stessa firma, aggiornamento diretto con dati preservati.

## [2.5.1] - 2026-12-31

- Correzione regressione SuiteMotion all'apertura: la prima
  schermata poteva restare traslata a destra e tagliata fuori
  schermo. Il progresso iniziale della transizione ora parte
  assestato (0), con test di regressione dedicato. Pannello rapido
  e Karaoke IA invariati; stessa firma, aggiornamento diretto con
  dati preservati.

## [2.5.0] - 2026-12-31

- Pannello rapido (pilota interfaccia suite): pressione lunga
  sull'ingranaggio apre un pannello dal basso con tema
  Chiaro/Scuro/Sistema, animazioni Morbido/Fluido/Vivace con
  interruttore e sfondi, cambi immediati restando sulla sezione
  corrente e senza toccare i lavori in corso. Tocco normale =
  Aspetto completo come prima, link nel pannello per aprirlo.
  Chiusura con trascino in giù, tocco fuori o Indietro; entrata a
  molla SuiteMotion secondo preset (immediata con animazioni
  spente/ridotte). Suggerimento una tantum sotto l'ingranaggio,
  chiudibile e ricordato; azione accessibilità "Apri pannello
  rapido". Nessuna funzione esistente cambiata, stessa firma.

## [2.4.1] - 2026-12-31

- Nuova icona launcher: artwork suite approvato (pellicola con play e
  frecce luminose rosa/ciano su navy glossy) come icona adattiva a
  tutto campo, simbolo dentro la safe-zone con maschere
  tonda/squircle/quadrata. Solo icona: nessuna funzione, dato o
  permesso cambiato; stessa firma, aggiornamento diretto.

## [2.4.0] - 2026-12-31

- Karaoke IA da canzone completa: nuova scheda in Karaoke per caricare
  la canzone originale (cantante+base) e creare il video sincronizzato
  senza database testi. Il Server casa (consenso esplicito prima di
  ogni invio, progresso per fasi, annulla, motore dichiarato, nessun
  fallback silenzioso) separa voce/base e trascrive il canto parola
  per parola; lingua Automatico/Italiano/Inglese, testo facoltativo
  incollato/importato mappato sui tempi IA (dichiarato non
  allineamento acustico), audio finale Base/Originale/Base+voce guida.
- Editor di correzione frasi: confidenza con frasi dubbie evidenziate,
  ascolto da −2 s, modifica testo, nudge ±0,1/±0,3 s, offset globale,
  progetto salvato sul telefono, condivisione LRC avanzato + JSON
  (anche verso KaraokeLibera). Import LRC avanzato con tempi parola.
- Timer a 4 pallini fluidi prima di ogni frase dopo una pausa
  sufficiente: Sinistra (default)/Destra/Entrambi/Nessuno, durata
  Auto/2/3/4 s, in anteprima ed export con la stessa funzione di
  disegno; evidenziazione reale parola per parola quando i tempi
  esistono.
- SuiteMotion: motore animazioni approvato in AppStyler, preset
  Morbido/Fluido (default)/Vivace e toggle in Aspetto, correzioni
  anti-laggata al primo frame. Nessuna funzione o dato cambiato.
- Richiede aggiornamento del VideoLiberaServer sul notebook
  (pacchetto server con modulo karaoke IA e dipendenze separate).

## [2.3.1] - 2026-12-24

- Aggiornamenti OTA in Aspetto (controllo manuale, changelog,
  verifica SHA-256/pacchetto/versione/firma, conferma Android).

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
