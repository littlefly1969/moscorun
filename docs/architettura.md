# Architettura proposta

La base applicativa è ASP.NET Core su .NET 10 LTS con PostgreSQL e un cruscotto React servito dalla stessa applicazione. Kotlin è il ponte Android e ospiterà l'adattatore Bluetooth della bilancia; il server non richiede un controller Bluetooth. I dettagli di prodotto e installazione sono in `prodotto.md` e `deploy-linux.md`.

## Architettura attuale e percorso BLE previsto

```
Android / BLE  ──Bearer mr1_…──▶ POST /api/v1/ingest/weighings ─┐
App Android    ──Bearer mr1_…──▶ POST /api/v1/ingest/workouts ──┤   ASP.NET Core (.NET 10)
Browser ──cookie di sessione──▶ /api/auth, /api/v1/* ───────────┼─▶ Domain ─▶ EF Core ─▶ PostgreSQL
        ◀── cruscotto React (file statici, stessa origine) ─────┘
```

- **Monolite modulare** in tre progetti: `Domain` (regole pure e testabili), `Infrastructure` (EF Core, Identity, migrazioni, schema `moscorun`), `Api` (endpoint minimal API raggruppati per funzionalità).
- **Due modi di autenticazione:** cookie ASP.NET Core Identity per le persone, token per dispositivo (`mr1_<id>_<segreto>`) per gli agenti. Le policy impediscono gli usi incrociati.
- **Contratto OpenAPI 3.1** generato in build in `contracts/` e usato per generare il client TypeScript.
- **Comandi operativi** nella stessa immagine: `migrate` (migrazioni + amministratore iniziale) e `healthcheck`.
- **Chiavi Data Protection nel database:** le sessioni sopravvivono ad aggiornamenti e riavvii.

API principali:

| Metodo e percorso | Chi | Scopo |
| --- | --- | --- |
| `POST /api/auth/login`, `/logout`, `GET /api/auth/me` | persona | Sessione del cruscotto |
| `POST /api/v1/ingest/weighings` | dispositivo | Pesata definitiva, idempotente su `sourceEventId` |
| `GET /api/v1/weighings`, `PUT /api/v1/weighings/{id}/attribution` | persona | Elenco e attribuzione (mia / di altri) |
| `GET/POST/DELETE /api/v1/devices` | persona | Registrazione con token mostrato una volta, revoca |
| `GET /api/v1/dashboard/summary` | persona | Ultimo peso, tendenze su medie mobili, copertura, freschezza sorgenti |
| `POST /api/v1/ingest/workouts` | dispositivo | Allenamento svolto con tracciato GPS e serie; idempotente su fonte + `sourceId`, aggiornato da una `revision` maggiore; corpo anche gzip |
| `GET /api/v1/workouts`, `/{id}`, `/{id}/series` | persona | Elenco, dettaglio e serie temporali (frequenza cardiaca, velocità, cadenza, potenza) |
| `GET /api/v1/workouts/{id}/route?maxPoints=` | persona | Tracciato come Feature GeoJSON (RFC 7946), semplificato al numero di punti richiesto, con ETag |
| `GET /health/live`, `/health/ready`, `/api/system/info` | pubblico | Stato e versione |

## Allenamenti e percorsi

Fonte attuale: Samsung Health Data SDK letto dall'app Android (variante completa), con invio esplicito al server dell'utente. Tutti i dati restano nel PostgreSQL dell'installazione; cruscotto web e app li rileggono dal server.

- **Tabelle:** `workouts` (riepilogo, riquadro geografico, impronta SHA-256 del contenuto), `workout_routes` e `workout_series` (dati completi). Gli elenchi non caricano tracciati né serie.
- **Formato del tracciato:** binario versionato con differenze varint zig-zag; tempo al millisecondo, coordinate a 1e-7 gradi (circa 1 cm), altitudine e precisione al centimetro. Un'ora di corsa a 1 Hz occupa circa 40 KB. Nessuna estensione PostgreSQL richiesta (niente PostGIS), quindi funziona anche su un database esistente.
- **Idempotenza e aggiornamenti:** stesso contenuto → 200 senza modifiche; `revision` maggiore (data di aggiornamento nella fonte) → sostituzione; contenuto diverso con revisione non successiva → 409. La riga è bloccata durante l'aggiornamento: revisioni concorrenti si applicano in sequenza.
- **Per la mappa:** il tracciato è servito come GeoJSON semplificato con Douglas-Peucker a classifica: esattamente `maxPoints` punti (predefinito 2000), forma preservata, utilizzabile da Google Maps, MapLibre o altro.
- **Visualizzazione:** cruscotto web (Google Maps JavaScript se configurato, altrimenti tracciato SVG senza cartografia) e app Android, che rilegge elenco e percorso con il proprio token (criterio `workout-reader`: sessione web oppure token di tipo telefono; un token bilancia riceve 403). Fornitore delle mappe in `Maps:*`, zone private in `Privacy:RouteZones`: vedi [deploy-linux.md](deploy-linux.md#mappe-e-zone-private).
- **Valori mancanti:** restano mancanti. L'app scarta i campioni fuori dall'intervallo fisico (es. 0 bpm scritto dall'orologio senza contatto) invece di rifiutare l'intero allenamento.

## Acquisizione diretta della bilancia (implementazione candidata)

Decisione del 30 novembre 2026: il telefono Android, non il server Linux, riceve gli annunci BLE. Modello iniziale Xiaomi Mi Body Composition Scale 2 (XMTZC05HM, da confermare sul dispositivo). Non si assume che tutti i modelli Xiaomi usino lo stesso protocollo o siano leggibili senza chiavi. L'acquisizione è indipendente dalla scelta Samsung/Health Connect e non richiede Zepp Life. Il server conserva la funzione di archivio e analisi. La policy di acquisizione esistente accetta PhoneBridge; il test di integrazione verifica l'invio e il replay, da eseguire in CI.

Passi del modulo Android:

1. Identificare il dispositivo e il protocollo senza salvare continuamente gli annunci di altri dispositivi vicini.
2. Decodificare unità, peso e indicatori di stabilità/fine pesata.
3. Salvare soltanto le misure definitive; le letture intermedie restano transitorie.
4. Evitare di trasformare pacchetti ripetuti in più pesate. Conservare la distinzione fra ripetizione radio e due pesate reali vicine.
5. Salvare impedenza soltanto se presente nella stessa misura: non riutilizzare valori di una pesata precedente.
6. Conservare la provenienza e lo stato di attribuzione alla persona. Se la bilancia è condivisa, il peso da solo non basta per identificare con certezza l'utente.

Usare scansione esplicita e limitata nel tempo, selezione persistente del dispositivo, coda SQLite con retry WorkManager e idempotenza sul server. L'acquisizione in background è un'estensione da validare contro i vincoli Android; non promettiamo pesate a telefono spento o fuori portata. Specifica e criteri in [#3](https://github.com/littlefly1969/moscorun/issues/3) e [bilancia-android.md](bilancia-android.md).

## Samsung Health

Percorso principale: Galaxy Watch → Samsung Health sul telefono → Health Connect → applicazione Android del progetto → server.

Il server non usa un login Samsung come sostituto dell'app Android. La sincronizzazione Watch/telefono può avere ritardi e la copertura dei dati va verificata con una corsa reale.

Prima fase in sola lettura:

- Sessione di esercizio, inizio/fine, tipo e identificativo originale.
- Distanza, velocità e campioni cardiaci disponibili nell'intervallo della corsa.
- Eventuali pause e segmenti, distinguendo tempo trascorso e durata attiva quando disponibili.
- Sonno e frequenza a riposo soltanto in una fase successiva e con copertura verificata.

Non associare automaticamente ogni campione nello stesso intervallo alla corsa: verificare provenienza, dispositivo e collegamenti disponibili. Dati mancanti devono rimanere mancanti, non diventare zero.

Health Connect prevede permessi dedicati per storico oltre il limite predefinito e letture in background. Verificare disponibilità e consenso; prevedere sincronizzazione manuale in primo piano. La storia già presente in Samsung Health non è automaticamente tutta disponibile in Health Connect. Samsung offre anche un'esportazione personale, da ispezionare prima di scrivere un importatore.

Alternativa: Samsung Health Data SDK, da valutare solo se servono dati assenti da Health Connect. La distribuzione richiede il percorso partner Samsung; la modalità sviluppatore è destinata ai test.

## Archivio e sincronizzazione

Modello iniziale proposto:

| Oggetto | Contenuto minimo |
| --- | --- |
| Pesata | Identificativo locale, timestamp con fuso/offset, dispositivo, peso in kg, impedenza eventuale, stato di attribuzione |
| Allenamento svolto | Fonte e ID originale, revisione, inizio/fine, tipo, durata e distanza disponibili |
| Campione | Tipo, timestamp/intervallo, valore, unità, fonte, associazione alla sessione se verificata |
| Allenamento pianificato | Data, tipo, obiettivo e segmenti previsti; distinto dalla registrazione svolta |
| Sincronizzazione | Fonte, checkpoint, esito, ultimo aggiornamento riuscito |

Gli ID della fonte e le revisioni consentono aggiornamenti idempotenti. Gestire paginazione, interruzioni, correzioni, cancellazioni e scadenza dei checkpoint con risincronizzazione. Evitare doppio conteggio se la stessa attività arriva anche da altre fonti.

API per il telefono autenticata; trasferimento cifrato o tramite rete privata opportunamente configurata. Database e backup fuori dal repository. Nessuna credenziale nel codice e nessun dato sanitario nei log ordinari. Il modulo Android è l'unico proprietario applicativo della scansione della bilancia.

## Analisi e pianificazione

Primo cruscotto: andamento delle pesate, volume settimanale, durata, distanza, passo e frequenza cardiaca quando disponibili, confronto programmato/svolto. Mostrare freschezza e copertura dei dati.

La pianificazione nel progetto è fattibile indipendentemente dall'invio all'orologio. Health Connect documenta i PlannedExerciseSessionRecord, ma ciò non dimostra che Samsung Health e il Galaxy Watch dell'utente li importino ed eseguano: serve una prova end-to-end dedicata.
