# VideoLibera

Sesta app della suite di Davide: convertitore audio/video e creatore di
video karaoke, originale, gratuito e open source (GPL-3.0), tutto sul
telefono senza account né pubblicità.

## Interfaccia (v2.7.0, UI ibrida)
Schema A compatto: header ridotto, stato in una sola riga scorribile
e chip di sezione piccoli in una riga scorribile (etichette intere),
contenuto video/editor subito sotto a piena altezza. Una sezione alla
volta: Converti (prima schermata), Editor, Karaoke, Scarica, Storie.
Schema B collassabile solo nell'Editor, dove anteprima e timeline
dominano e restano sempre visibili: controlli clip, montaggio
automatico ed export sotto, collassabili con "Mostra". Campi e lavori
restano in memoria cambiando sezione; ingranaggio Aspetto in basso a
destra sopra la barra di sistema (pressione lunga = pannello rapido
tema/animazioni/sfondo).

## Convertitore
- Import/share/open-with audio e video, metadati sorgente, coda con
  progresso e annullamento.
- Video: MP4 H.264/AAC, WebM VP9/Opus se gli encoder hardware del
  telefono li supportano (MediaCodec/MediaMuxer, pipeline GL originale).
  Risoluzione preset, fps, bitrate video/audio, stima dimensione,
  taglio inizio/fine, rotazione, crop/letterbox.
- Audio: MP3 (jump3r/LAME LGPL-2.1), M4A/AAC, OGG/Opus (encoder del
  dispositivo), FLAC/WAV (encoder originali). Estrazione audio da video.
- Combinazioni non supportate dichiarate in UI. Niente FFmpeg
  (FFmpegKit è ritirato): AVI/MKV in uscita e codec rari non inclusi in v1.

## Karaoke
- **Crea da canzone completa (IA, v2.4.0)**: canzone originale con
  cantante e base → il Server casa (notebook, consenso esplicito prima
  di ogni invio) separa voce/base (MDX), trascrive il canto parola per
  parola (faster-whisper medium, VAD off) e restituisce progetto
  sincronizzato senza database testi. Testo fornito facoltativo mappato
  sui tempi della trascrizione (dichiarato: non è allineamento acustico
  forzato). Editor di correzione frasi con confidenza, ascolto da −2 s,
  nudge ±0,1/±0,3 s, offset globale; audio finale base / originale /
  base+voce guida; export LRC avanzato e JSON progetto (condivisibili
  verso KaraokeLibera). Modelli scaricati separatamente sul server solo
  su consenso, mai in APK/repository.
- Base da VoceLibera ("Crea video karaoke") o AudioLibera, o file locale;
  voce guida opzionale regolabile/esclusa.
- Testi sincronizzati da LRCLIB (gratuito, senza chiave, scaricati su
  richiesta, fonte attribuita) con match artista/titolo/durata e avviso
  se la durata non combacia; import .lrc/.txt (anche LRC avanzato con
  tempi parola), editor, offset ms, tap-sync.
- Anteprima sincronizzata, export MP4 16:9/9:16/1:1 720p/1080p con
  sfondo gradiente animato o immagine, waveform, titolo/artista,
  timer a 4 pallini fluidi prima di ogni frase (sinistra/destra/
  entrambi/nessuno, durata Auto/2/3/4 s), evidenziazione parola per
  parola con tempi reali quando disponibili, altrimenti stima
  progressiva nella riga dichiarata.
- Animazioni interfaccia SuiteMotion (v2.4.0): preset
  Morbido/Fluido (default)/Vivace in Aspetto, toggle dedicato,
  anti-laggata al primo frame.
- Musixmatch non incluso (richiede chiave/licenza personale): futuro.
- I testi appartengono ai rispettivi autori/editori: se pubblichi il
  video, verifica i diritti.

## Contratto suite
ACTION_SEND audio/* con extra `com.davide.suite.ORIGIN`, `TITLE`,
`ARTIST`, `DURATION_MS`, `GUIDE_URI` (voce guida), `MODE=karaoke`.

## Build
Kotlin/Jetpack Compose, min SDK 26, target 35. La firma release usa una
keystore stabile fuori dal sorgente (`una cartella privata fuori dal repository/`): chi compila
dai sorgenti deve usare la propria chiave.

Licenza: GPL-3.0 (vedi LICENSE). Componenti di terzi: vedi NOTICE.

## v1.3.0 — VP8/VP9 in ingresso, TV Box, fino a 4K60
- Ingresso WebM/MKV con VP8/VP9 + Opus/Vorbis (es. file scaricati da
  YouTube; nessun download YouTube integrato) via decoder di sistema:
  nome decoder, hardware/software, max risoluzione/fps e profili
  mostrati in UI; decoder assente o limite superato = errore chiaro
  nel log. Nessun fallback software libvpx integrato (richiederebbe
  build nativa NDK e validazione sul telefono).
- Preset TV Box 1080p/720p: MP4 H.264 High@4.1 max 30 fps, AAC-LC
  stereo 48 kHz, bitrate sicuri, faststart (moov davanti a mdat,
  offset stco/co64 corretti). Nessun deinterlace dedicato dichiarato.
- Export convertitore e karaoke fino a 1440p/2160p (4K) a 60 fps se
  l'encoder reale (H.264/HEVC/VP9) lo dichiara: combinazioni non
  supportate disabilitate e spiegate, bitrate consigliati (4K60
  H.264 ~50 Mbps, HEVC ~27 Mbps), stima dimensione, avviso
  calore/batteria/spazio. La risoluzione è un massimo: niente
  upscale silenzioso di sorgenti più piccole.

## v1.3.1 — Chiarezza VP9 ingresso/uscita
La scheda Converti distingue esplicitamente "Puoi convertire DA
(decoder in ingresso)" VP8/VP9/Opus/Vorbis con SÌ/NO, nome e limiti, da
"Puoi esportare IN (encoder in uscita)" H.264/HEVC/VP9/AAC/Opus.
VP9 in uscita NO significa solo non poter creare WebM/VP9; non impedisce
di leggere un WebM VP9 (es. YouTube) e convertirlo in MP4 H.264 per TV
Box, se il decoder VP9 in ingresso è presente.
- Muxer robusto (log vivo MTK, C0049S03.MP4 writeSampleData error):
  causa probabile campioni audio pendenti scaricati fuori ordine dopo
  campioni più nuovi + PTS feed ripetuti + possibile riordino B-frame.
  Fix: MuxTrackWriter unico (PTS negativi normalizzati, monotonia
  garantita con correzioni loggate, flag EOS rimossi, offset
  normalizzato, pendenti ordinati per PTS, scrittura diretta dopo
  start), PTS audio avanzati dai frame reali, B-frame disattivati
  (API>=29), log sorgente/destinazione/formati traccia csd e, in caso
  di errore residuo, traccia/PTS/size/flags/formato nel log copiabile.

## v1.4.0 — Scarica da YouTube + condivisione link
- Prima sezione "Scarica": incolla link o condividi da altre app
  (Condividi → "Scarica con VideoLibera", ACTION_SEND text/plain;
  apertura link YouTube ACTION_VIEW): sezione aperta con link
  precompilato e analisi automatica dei formati reali (risoluzione,
  fps, codec H.264/VP9/AV1, HDR/SDR, bitrate, dimensione, solo
  video/audio/combinati; audio migliore compatibile o scelto,
  lingua se disponibile).
- Motore: NewPipeExtractor v0.27.1 (GPL-3.0, libreria di NewPipe;
  vedi NOTICE). Nessun account/cookie, nessun bypass DRM/login/età/
  regione: errori chiari. Le firme di YouTube cambiano: se l'analisi
  smette di funzionare serve aggiornare la libreria.
- Download con progresso/velocità/ETA/annulla/ripresa Range,
  verifica dimensione, unione senza ricodifica quando il contenitore
  lo consente (MP4 H.264/AV1+AAC, WebM VP9+Opus; AV1 in MP4 solo
  API 34+, altrimenti file separati dichiarati; niente MKV perché
  MediaMuxer non lo scrive). Salvataggio Download/VideoLibera.
  Dopo il download: pulsanti Converti e Preset TV Box 1080p.
- Solo contenuti propri/licenziati/uso personale consentito,
  rispetto di copyright e termini YouTube (disclaimer in sezione).

## Editor timeline e montaggio automatico (v2.0.0)
Scheda Editor originale (nessun codice Concat): import multiplo
video/foto/audio, progetto autosalvato, timeline con miniature e zoom,
anteprima scalabile (telefono/mezza finestra/tablet/desktop), dividi,
trim, riordina, duplica, elimina, undo/redo, volume, velocità
(l'altezza audio cambia), testo/sottotitolo per clip, export MP4
H.264/AAC 16:9/9:16/1:1 fino a 2160p e 60 fps se l'encoder lo dichiara.

Montaggio automatico da prompt italiano: analisi locale del segnale
(cambi scena, movimento, nitidezza, volti con API Android quando
disponibile, energia/silenzio audio) e parser a regole per durata,
punti salienti, silenzi, ritmo, formato, volti, movimento e testo.
Genera una proposta modificabile con motivazioni, mai distruttiva.
Non è un LLM e non capisce la semantica: i pacchetti modello pesanti
sono architettura dichiarata, non inclusi finché licenza, hash e
validazione sul telefono non sono a posto.

## v2.1.4 — Dividi per Storie/Stato
- Nuova scheda "Storie" + alias menu Condividi/Apri con
  "Dividi per Storie/Stato con VideoLibera" (solo video/*).
- Preset Instagram 60 s, WhatsApp 90 s, personalizzato
  15/30/60/90 s; anteprima elenco parti numerate con miniature,
  confini e durate (decimi); inquadratura originale o verticale
  9:16 crop (centro) / letterbox (bande nere), max 1080×1920,
  originale lato lungo max 1920, mai upscale.
- Re-encode MP4 H.264 + AAC 192 kbps sempre dichiarato: è
  necessario per confini accurati (il taglio senza ricodifica
  cadrebbe solo ai keyframe, parti oltre il limite e audio
  tagliato a caso). Confini contigui senza perdita audio: video
  al fotogramma (seek keyframe precedente, B-frame lookahead),
  audio decodificato solo per segmento e tagliato al campione
  con silenzio di sync se la traccia non copre il segmento.
  Parti piene da limite-0,1 s (margine anti-sforamento
  contenitore); coda finale <2 s ridistribuita. Durata reale di
  ogni parte misurata sul file prodotto e mostrata/loggata.
- Salvataggio in Download/VideoLibera/Storie appena ogni parte è
  pronta (errore/annulla a metà: parti fatte restano, parte in
  corso scartata); condivisione sequenziale una alla volta in
  ordine (con torna-indietro e pulsanti per parte) o tutte
  insieme (ACTION_SEND_MULTIPLE; alcune app accettano un solo
  video o riordinano, dichiarato in UI).
- Lavoro in background con foreground service/notifica esistenti
  (fase parte N, %, ETA, Annulla), errori chiari in UI + log
  tecnico. Limiti: piattaforme possono cambiare limiti e
  ricomprimono comunque; DRM/codec non decodificabili dal
  telefono = errore dichiarato; HDR in uscita SDR con resa
  dipendente dal decoder.

## v2.1.5 — Condividi app
- Aspetto (ingranaggio header): card "Condividi VideoLibera" dopo
  "Le tue app" (suite completa: GuidedDebloat, All the Way Transfer,
  VoceLibera, TrascriviLibera, AudioLibera, KaraokeLibera).
- Prepara l'APK installato base + eventuali split in cache con nome
  versione, dimensioni e SHA-256 (pacchetto e singoli file); menu di
  sistema Quick Share/Bluetooth/Wi-Fi Direct quando disponibili
  (ACTION_SEND / SEND_MULTIPLE con grant FileProvider).
- Salva in Download/VideoLibera: APK singolo oppure ZIP
  base-e-split con LEGGIMI-installazione.txt e SHA256SUMS.txt
  (split da installare insieme, mai il solo base). Android 8/9:
  WRITE_EXTERNAL_STORAGE maxSdk 28; da Android 10 MediaStore.
- QR locale temporaneo: server HTTP sulla rete locale con token
  casuale, scadenza 10 minuti, pagina di installazione con SHA-256,
  download con ripresa Range (206), conteggio download, Ferma QR /
  Aggiorna indirizzo QR. Stessa Wi-Fi oppure hotspot temporaneo di
  sistema; nessun cloud.
- Nota dichiarata in card/LEGGIMI/pagina QR/testo condiviso:
  requisiti Android 8.0+ arm64; i modelli AI scaricabili per
  l'analisi semantica non sono inclusi nell'APK condiviso e si
  scaricano in app solo se servono.
- Editor, analisi semantica, lettore fuori app e lavori in
  background invariati.

## v2.1.8 — HDR YouTube 4K60 recuperato
- Diagnosi: il client VisionOS restituiva già gli itag HDR (VP9
  Profile 2 330-337, AV1 HDR 694-702, es. 337/701 a 2160p60 con
  BT.2020/PQ), ma NewPipeExtractor li scartava perché assenti dalla
  sua tabella itag: in app restavano solo formati SDR.
- Fix: lettura della stessa risposta VisionOS grezza (helper
  pubblico della libreria) per
  integrare i formati video con URL diretto scartati dall'extractor,
  con mime/codec, qualityLabel e colorInfo reali. Nessun account,
  cookie o bypass DRM/login/età/regione; formati con
  signatureCipher/cipher ignorati e loggati.
- UI: etichette HDR PQ/HLG 10-bit quando dichiarate, VP9 Profile 2 /
  AV1 10-bit, primarie/trasferimento colore, filtro Solo HDR/Solo SDR,
  Massima qualità preferisce HDR a pari risoluzione/fps.
- Merge senza ricodifica: VP9 HDR+Opus in WebM, AV1 HDR+AAC in MP4
  (API 34+), formato sorgente intero al muxer con standard/transfer/
  range e HDR static info loggati; se l'unione fallisce, video HDR e
  audio salvati separati senza conversione a SDR.
- Log tecnico: ogni formato grezzo VisionOS (itag, dimensioni, fps,
  mime, colorInfo, HDR, url/cipher) senza URL firmati.
- Nota libreria: NewPipeExtractor v0.27.2 è stato provato ma richiede
  metadati Kotlin 2.5.0 incompatibili con il toolchain Kotlin 2.0.21
  del progetto e non aggiunge comunque gli itag HDR; resta v0.27.1
  con il recupero grezzo VisionOS, che è la correzione effettiva.

## v2.2.0 — Fluidifica 30→60 fps (interpolazione movimento)
- In Converti, per sorgenti 24-30 fps MP4 H.264/HEVC: opzione
  "Fluidifica 30→60 fps" con qualità Veloce/Qualità. Fotogrammi
  intermedi sintetizzati con optical flow classico a blocchi
  (piramide + block matching su luminanza ridotta) e warp/blend YUV
  parallelo a piena risoluzione fino a 4K60 se l'encoder lo dichiara.
  Non è AI e non sono frame duplicati; sui tagli scena niente morph.
- Durata/audio invariati (AAC ricodificato sincronizzato), colore SDR
  sorgente preservato; HDR 10 bit e video ruotati dichiarati non
  supportati in questa modalità. Progresso/annulla/notifica dai
  lavori background esistenti; log con coppie/s, ms moto/warp,
  intermedi e tagli scena.
- Artefatti possibili su occlusioni e movimenti rapidi; a 4K
  elaborazione lunga (stima prudente 10-30× la durata): provare
  prima una clip breve.

## v2.3.0 — Server casa (VideoLibera Server, porta 8790)
- Client per il server sul notebook (ffmpeg, NVENC se disponibile):
  card Server casa nell'ingranaggio con URL/token (token cifrato
  AES-GCM/KeyStore), test con identità servizio e motore dichiarato,
  avviso Tailscale/LAN/HTTP pubblico, import QR o valori manuali dal
  TXT sul Desktop.
- Converti: scelta Telefono / Server casa per file, stessi parametri
  (formato/codec, risoluzione, fps, bitrate, taglio, rotazione, crop).
  FLAC/WAV, Fluidifica e frequenza/canali audio restano locali,
  dichiarati. Editor: server per clip video singola con taglio;
  timeline multi-clip resta locale dichiarata.
- Consenso esplicito prima dell'upload (dimensione/destinazione),
  upload a blocchi con ripresa, progresso/notifica background, motore
  NVENC/CPU dichiarato, download risultato con ripresa in
  Download/VideoLibera, annulla reale. Server giù: proposta di
  elaborazione locale, mai silenziosa. Via Tailscale in relay
  l'upload di video grandi può essere lento; a casa la LAN è meglio.

## Pubblicazione GitHub

- Versione corrente: **2.7.0**
- Storico delle versioni: [CHANGELOG.md](CHANGELOG.md)
- Licenza: [GPL-3.0](LICENSE). Chi riusa o modifica il codice deve mantenere il progetto open source secondo i termini della licenza.
- La chiave di firma e le sue password non sono incluse: per compilare una release occorre configurare una propria firma in `keystore.properties` (file escluso da Git).
- Alcuni asset binari non sono inclusi nello snapshot sorgente: vedi [ASSETS.md](ASSETS.md).
