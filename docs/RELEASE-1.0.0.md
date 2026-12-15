# SamDrive 1.0.0 — rilascio personale

- App: Drive, package `it.drive.app`, Android 12+ (API 31), target API 35.
- Versione release non debuggabile, firma permanente esistente, versionCode progressivo.
- Ultimo APK collaudato dall'utente: commit `6256eea115ff3840d980d1b4a1b236cf849fe125`, Actions run 49460488776. Tutti i controlli CI superati.
- Funzioni: autenticazione Google, navigazione One UI/SESL9, file, cestino, condivisione, anteprime, scansione, copie offline, importazione esplicita di modifiche, limite locale configurabile e riserva di spazio.
- I test unitari coprono le regole di sincronizzazione, non costituiscono un test integrale delle API Google Drive.
- La scansione OSV ha verificato 104 coordinate (94 dipendenze risolte e 10 riferimenti upstream), senza segnalazioni note nell'ultima build collaudata. I fork SESL9 richiedono ancora un audit sorgente/binario indipendente: il risultato non è una certificazione.
- L'aggiornamento dei documenti nativi richiede consenso, backup e controllo conflitti; la conversione Office può perdere caratteristiche. Il controllo versione non è una garanzia di atomicità in ogni risposta API.
- Solo uso personale. Nessuna distribuzione pubblica, sito o Play Store. L'impostazione OAuth e la durata effettiva delle autorizzazioni devono essere verificate nella console Google Cloud; non sono gestite dal repository.
- Il rilascio è creato solo nel repository privato, dopo compilazione, test, Lint, verifica delle dipendenze, certificato e manifest. Conservare una copia dell'APK firmato e del keystore in luogo sicuro; non aggiungere chiavi o password al repository.
- Il ramo main è la base stabile; le nuove funzionalità appartengono a versioni successive.
