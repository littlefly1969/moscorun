# OMRON M7 Intelli IT HEM-7322T-E — acquisizione BLE diretta

Stato: codice di integrazione end-to-end in PR #120, non ancora approvato per produzione. CI completa e collaudo con dispositivo reale sono gate obbligatori.

## Utilizzo e protezione multiutente

1. Android 12 o successivo: configurare server e token MoscoRun, aprire Impostazioni / OMRON, concedere permessi Bluetooth, cercare il dispositivo. Verificare fisicamente modello esatto, profilo 1/2, orologio e fuso.
2. Dichiarare uso esclusivo del solo profilo assegnato oppure uso condiviso. Attivare sul misuratore la modalità -P- e confermare la scrittura della nuova chiave di associazione: può sostituire quella usata da altri telefoni. Nessuna scrittura della memoria delle misure, orologio o calibrazione.
3. Prima lettura completa: tutti i record del profilo selezionato restano in quarantena locale fino alla conferma individuale. Le misure non riconosciute vanno escluse. Nessuna inferenza di identità da frequenza, valori o allenamenti.
4. Attivare acquisizione automatica se desiderato. Ricezione annunci BLE filtrata, WorkManager expedited e recupero periodico best effort. Android può differire il lavoro; spegnimento o force-stop richiedono riapertura/lettura manuale. L'utente deve eseguire la misurazione sul bracciale.
5. Nuove misure di profilo esclusivo, successive alla conferma e con data valida, possono essere inviate automaticamente dopo baseline; in profilo condiviso ogni record richiede conferma. La coda SQLite privata conserva record, stato e decisioni anche senza rete. Chiave BLE cifrata con Android Keystore.
6. Il server verifica token, owner, assegnazione attiva e unicità del profilo fisico, conferma manuale quando necessaria e coerenza dei byte nativi con l'istante dichiarato. Revoca blocca ulteriori importazioni; esclusione è permanente e sottrae la misura da storico attivo e analisi. Nessun trasferimento automatico tra account. Un profilo fisico non identifica biometricamente la persona: se qualcuno usa il selettore errato, escludere la misura.

## Protocollo e architettura

- Manuale HEM-7322T-E: BLE 4.0, due profili, 100 record per profilo.
- Riferimento pubblico: https://github.com/userx14/omblepy/tree/68c4fa084eb1792b35479b2ee51e91630c5d51f5 . Implementazione Kotlin indipendente dei fatti del protocollo, senza incorporare la libreria Python. Layout da 14 byte, memoria circolare, controlli checksum, indirizzi confinati al profilo, timeout e serializzazione GATT. Risposte di lettura vuote con header completo e checksum valido indicano memoria cancellata secondo il riferimento; payload parziali sono rifiutati.
- Identità deduplicata per chiave derivata dall'indirizzo BLE, profilo, slot e hash nativo. Stabilità dell'indirizzo e compatibilità esatta del firmware da verificare fisicamente. L'ID di assegnazione separa le autorizzazioni.
- Timestamp locale originale e offset esplicito, orari ambigui DST richiedono scelta; dati impossibili o futuri in quarantena. Si conservano sistolica, diastolica, polso, movimento, flag battito irregolare. Nessuna diagnosi di aritmia o AFib.
- API atomiche autenticabili: POST/GET /api/v1/omron/profiles, POST /profiles/{id}/revoke, POST/GET /readings, POST /readings/{id}/exclude, GET /analysis (tutti sotto /api/v1/omron). PostgreSQL con tabelle dedicate omron_profiles e omron_readings. Inclusi nelle procedure privacy di export, retention e cancellazione.
- Android: configurazione, revisione, coda e storico server con grafico; dettaglio seduta. Web: pannello OMRON in Acquisizione e Allenamenti, paginazione, attribuzione, revoca ed esclusione.
- Associazione server ricalcolata sulle sedute note: prima entro 120 min; durante [start,end); dopo [0,15), [15,60), [60,180), [180,360] min. Più candidati = ambiguo. Misure autonome conservate. Finestre di prodotto, non soglie cliniche.
- Analisi descrittive per fase, n, media, dispersione, coppie pre/post non ambigue, esclusione dei flag movimento dalle statistiche. Pressione differenziale e MAP stimata distinte dalle misure native. Nessun training causale su questi dati: le revisioni storiche delle sedute non sono integralmente versionate. La risposta strutturata di /analysis è disponibile per integrazione AI autorizzata; non equivale a una connessione AI di produzione.
- Archivio dedicato per preservare atomicità della misura e revoca/exclusion senza contaminare modelli generici. Integrare l'inventario scientifico generale e i consumatori AI solo con isolamento, provenienza e invalidazione delle derivazioni verificati.

## Gate di accettazione (non negoziabili)

CI .NET, React, Android, CodeQL e immagine/E2E verdi; OpenAPI e tipi generati allineati; test integrazione PostgreSQL e migrazione/rollback; confronto con record anonimizzati reali. Su dispositivo fisico: pairing e riconnessione senza app OMRON connect, recupero di memoria vuota/parziale/piena, rotazione del buffer, misurazioni consecutive, background a schermo spento, riavvio, offline/replay, isolamento due profili e revoca. Verificare ritardo import seduta, associazione ambigua, esclusione e privacy. Nessuna pubblicazione o merge prima di questi controlli.
