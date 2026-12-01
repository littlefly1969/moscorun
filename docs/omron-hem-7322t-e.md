# OMRON M7 Intelli IT (HEM-7322T-E) — integrazione diretta Android

Stato: incremento iniziale, non utilizzabile per acquisizione reale. Decoder e pianificazione letture, proiezione temporale e test sintetici. Nessun trasporto BLE, persistenza o UI collegati in questo incremento.

## Evidenze e vincoli

- Manuale HEM-7322T-E: BLE 4.0, due profili, 100 record per profilo, trasferimento dello storico.
- Riferimento pubblico del formato famiglia HEM-7322T: https://github.com/userx14/omblepy/blob/68c4fa084eb1792b35479b2ee51e91630c5d51f5/deviceSpecific/hem-7322t.py . Implementazione Kotlin indipendente dei fatti del protocollo, senza incorporare la libreria Python. Compatibilità della variante europea e firmware da verificare.
- Il layout proprietario usa record di 14 byte e memoria circolare separata per i due utenti; sintesi e flag movimento/battito irregolare disponibili. Non supporre disponibilità di AFib, MAP misurata o flag bracciale nel record. Non dedurre diagnosi dal flag.
- Non scrivere EEPROM, azzerare contatori, cancellare misure, cambiare orologio o calibrazione. La procedura di associazione proprietaria richiede verifica separata: nessuna scrittura di configurazione automatica in questa PR. Non tentare indirizzi di memoria non verificati.
- La data del record è locale senza fuso. Conservare il dato nativo e associare il fuso configurato esplicitamente; orari ambigui (DST), impossibili o secondi fuori 0–59 sono da quarantena, non corretti silenziosamente.

## Prossimi incrementi e criteri di accettazione

1. Dopo #119, riusare i componenti BLE Android, non creare un agente server. Associazione esplicita, identificazione GATT del modello, lettura autorizzata del solo profilo assegnato. Valutare CompanionDeviceManager e servizio connectedDevice dove consentito; cattura automatica best effort e recupero manuale se Android non sveglia l'app. Nessuna promessa di misurazione a distanza: l'utente usa il bracciale.
2. Trasporto GATT serializzato con timeout, controllo integrità e risposta correlata alla richiesta, letture limitate alle aree del profilo; verifica pairing e riconnessione su HEM-7322T-E fisico, senza OMRON connect attivo. Importare tutti i record validi selezionati a ogni sessione senza modificare la memoria. Preservare eventuali record non decodificabili nella diagnostica protetta.
3. Coda offline privata durabile, separata per account/server/dispositivo/profilo; conferma server prima di rimuovere elementi pendenti. Identità stabile del dispositivo e del record (slot, timestamp nativo, fingerprint del record) con deduplicazione replay e test wrap-around; nessuna fusione automatica di record tra fonti.
4. Dopo #116, riusare catalogo systolicBloodPressure/diastolicBloodPressure, mmHg; nuova fonte omron-ble, pulse distinto da frequenza a riposo, flags e provenienza nativa. Contratto atomico con identificativo comune della misurazione. Non alterare le osservazioni originali per aggiungere workout. Conservare i record senza allenamento e proiettare contesto lato server su storia aggiornata.
5. Collegare la proiezione temporale a query server filtrate per owner e cutoff di conoscenza per analisi storiche. Prima: entro 120 minuti; durante [start,end); dopo: [0,15), [15,60), [60,180), [180,360] minuti. Più candidati = ambiguo, nessuna scelta arbitraria. Finestre iniziali di prodotto, non soglie cliniche. Escludere misure peri-esercizio dalle baseline a riposo salvo contesto confermato.
6. UI Android Dispositivi, stato pairing, ultima misura, pending/sync, errori e profilo; server storico generale, dettaglio allenamento e tempi effettivi di recupero. Correzione del contesto senza alterare la misura nativa.
7. Gate: CI Android/backend/web, fixture reali anonimizzate, pairing e recupero storico, misure consecutive, telefono offline, app in background, reboot, due profili, ritardi import workout e nessun dato perso o duplicato. Nessun merge o rilascio fino alla review.

PR #116 e #119 sono ancora aperte: evitare modifiche concorrenti ai cataloghi, alle API, alla coda e alle schermate condivise fino alla loro integrazione.
