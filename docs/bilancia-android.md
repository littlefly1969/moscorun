# Bilancia BLE su Android

**Stato:** decisione architetturale approvata dall'utente il 30 novembre 2026; prima implementazione candidata in PR #119, non ancora validata sul dispositivo. Tracciamento: [#3](https://github.com/littlefly1969/moscorun/issues/3).

## Percorso

Xiaomi Mi Body Composition Scale 2 → Bluetooth LE del telefono → MoscoRun Android → coda locale → API HTTPS → PostgreSQL → app e cruscotto scientifico.

Il server non scansiona dispositivi BLE e non richiede BlueZ, Python, un adattatore USB o vicinanza fisica alla bilancia. Non è richiesta l'app Zepp Life. La sorgente bilancia è aggiuntiva rispetto a Samsung Data SDK e Health Connect.

## Moduli e responsabilità

- Adattatore Android BLE: verifica disponibilità e permessi a runtime in funzione della versione Android; scansione esplicita, limitata nel tempo, arrestata quando l'utente esce. Riconoscimento del modello da annunci verificati, scelta esplicita se più dispositivi; configurazione persistente, rimozione e nuova associazione. Non assumere che sia necessario un bonding a livello di sistema.
- Decoder puro Kotlin: modello iniziale XMTZC05HM (da confermare con etichetta e fixture reali); validazione lunghezza, flags, unità, timestamp, stabilità e fine pesata; scarto pacchetti estranei o malformati. Peso in kg e impedenza in ohm solo se appartenenti alla medesima misura. Non ricostruire impedenze assenti. Verificare su hardware quali flag identificano una pesata completa.
- Repository locale SQLite: transazione per persistere evento e chiave di idempotenza prima di confermare l'acquisizione; isolamento account/server; duplicati radio della stessa pesata non generano nuovi eventi. Due pesate realmente distinte non sono deduplicate per il solo peso. Coda durevole anche dopo terminazione processo o riavvio.
- Worker: invio autenticato tramite le convenzioni di sincronizzazione già esistenti, con rete, retry/backoff, classificazione errori e conferma server. Non bloccare gli allenamenti se la bilancia è indisponibile.
- Server: riusare l'endpoint POST /api/v1/ingest/weighings e l'archivio pesate. Il contratto attuale accetta sourceEventId, measuredAt, weightKg e impedanceOhm (nullable). Verificare la policy per PhoneBridge; se occorre estenderla, testare minimo privilegio e separazione dalle credenziali ScaleAgent. Non esporre token in chiaro; riusare configurazione sicura del telefono. Conservare identità/provenienza della bilancia distinta dal token; verificare se servono campi aggiuntivi e migrazione compatibile.
- Interfaccia: Dispositivi/Corpo, stato Bluetooth, ricerca, dispositivo selezionato, pesata in corso, definitiva, in coda, sincronizzata, ultimo errore, ultimo successo e storico. Per ogni metrica distinguere indisponibilità, misura diretta, dato stimato dal produttore, derivazione MoscoRun. Il timestamp della misura è distinto da quello di ricezione.
- Scienza: coordinamento con PR #116; non creare un catalogo parallelo. Peso e impedenza sono misure di origine; composizione corporea richiede un algoritmo documentato, versione, profilo atleta e limiti. Nessuna stima se mancano prerequisiti; non confondere acqua in L con massa in kg. Attribuzione esplicita in caso di bilancia condivisa. Nessuna deduplicazione distruttiva tra fonti.

## Criteri di rilascio

1. Fixture BLE reali anonimizzate con confronto hardware, decoder e test su dati invalidi/non definitivi/unità/impedenza assente; test del flusso di selezione e perdita dei permessi.
2. Coda testata per riavvio, offline, retry, duplicati radio, idempotenza server e account diversi. Test delle policy di autorizzazione.
3. CI Android e backend verdi; APK ufficiale firmato e installazione in place senza perdita di configurazione.
4. Pesata fisica: misura ricevuta, conservata e visualizzata su telefono e server; misure intermedie non archiviate; verifica offline e successiva sincronizzazione.
5. Nessuna regressione Samsung/Health Connect e nessuna dipendenza Bluetooth del server.

## Stato della PR #119

Il percorso base include decoder 181B, scansione in primo piano e selezione esplicita, salvataggio manuale di un evento, SQLite, WorkManager, storico locale e POST all'API. Il test server copre PhoneBridge, replay e lettura delle pesate limitata al proprietario; la modifica dell'attribuzione resta riservata alla sessione web. Il decoder è testato su pacchetti sintetici e una cattura pubblica di XMTZC05HM (https://github.com/lolouk44/hassio-addons/issues/14), non sulla bilancia dell'utente. Il formato è confrontato con https://api-docs.esphome.io/xiaomi__miscale_8cpp_source. Il centro scientifico server già inventaria le pesate e il conteggio con impedenza. L'analisi locale facoltativa calcola BMI e, su esplicito consenso sperimentale, FFM, massa grassa e percentuale grassa con Wu et al. 2015, eq. 2 (DOI 10.1186/s12937-015-0041-0). Non sono risultati validati Xiaomi né vengono inviati ai motori scientifici. Profilo immesso al momento, non salvato; dominio adulto 18–75 anni, BMI 15,8–43,1, impedenza presente e controlli di bilancio della massa. SEE pubblicato 3,17 kg FFM, non intervallo di confidenza individuale. Nessuna stima di acqua, muscoli, ossa o grasso viscerale senza metodo validato. La coda usa un digest di URL e token: un cambio di token isola la vecchia coda, che non viene automaticamente migrata, per evitare invii all'account errato. L'istante è quello di ricezione sul telefono, non l'orologio BLE. La conferma esplicita evita salvataggi multipli di una sessione. Con orologio BLE plausibile (entro 10 minuti dal telefono e fuso non ambiguo), dispositivo, timestamp e peso costituiscono una chiave stabile; il database restituisce la pesata originale in caso di replay. Orologio assente o non plausibile: UUID stabile per conferma; una pesata simile entro 3 minuti (differenza peso fino a 0,051 kg, impedenza uguale o mancante) viene segnalata all'utente, confrontando la coda locale e lo storico remoto già caricato. Mai cancellazione automatica. Il bit 6 del secondo byte ha interpretazioni discordanti: non scartare una misura valida solo per questo flag, ma non usare il suo orologio come identità. Non deduplicare distruttivamente tra fonti. La schermata mostra separatamente lo storico remoto (90 giorni, fino a 100 righe visualizzate) e la coda locale. Il salvataggio senza impedenza è abilitato alla fine della scansione, non appena appare il peso stabile.

## Limiti

Scollega cancella anche coda, storico e associazioni locali della bilancia; i dati già sul server restano. La prima versione acquisisce con una sessione di scansione avviata dall'utente; il background va validato separatamente secondo i limiti Android. Non si garantiscono pesate avvenute con telefono spento, fuori portata o senza una scansione attiva. Le stime bioimpedenziometriche non sono misure cliniche. Il token Android può inviare e leggere le proprie pesate secondo le policy esistenti, con nuovi test di integrazione. Le metriche derivate restano da validare. La presente specifica non certifica la prova su hardware né il completamento dei criteri di rilascio.

## Recupero e validazione scientifica

Prima di confermare l'evento viene registrato un lavoro periodico di recupero per la stessa credenziale; in caso di interruzione tra commit SQLite e invio immediato, WorkManager può riprendere la consegna. L'invio concorrente dello stesso evento è idempotente lato server. Il recupero non acquisisce nuovi annunci BLE e non sostituisce la prova su hardware.

La revisione sistematica delle equazioni BIA (2024, https://doi.org/10.1186/s12967-024-05272-x) non identifica equazioni leg-to-leg tra quelle ad alto standard incluse. Esistono studi specifici piede-piede, per esempio su una coorte taiwanese (https://pubmed.ncbi.nlm.nih.gov/25986468/), ma non costituiscono una validazione del dispositivo Xiaomi sull'atleta MoscoRun. Non utilizzare coefficienti di un altro dispositivo o di una coorte non verificata come se fossero misure del produttore. Conservare i dati grezzi, l'esplorazione locale implementata resta separata, non entra nell'archivio e non certifica la validazione sulla Xiaomi.
