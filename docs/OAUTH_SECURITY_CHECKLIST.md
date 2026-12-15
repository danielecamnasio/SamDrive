# SamDrive — sicurezza e verifica OAuth (preparazione)

## Ambito richiesto
SamDrive è un file manager Android per Google Drive. Richiede https://www.googleapis.com/auth/drive (restricted) per elencare e gestire anche file e cartelle preesistenti, ricerca globale, condivisione, cestino e sincronizzazione selettiva offline. drive.file da solo non consente l'intero flusso. Non richiedere altri scope senza necessità.

## Flusso dei dati
- Google Play Services: autorizzazione OAuth; token in memoria, non in preferenze.
- API Google Drive via HTTPS: metadati, download, upload, condivisione e revoca. Nessun server SamDrive nel codice esaminato.
- Memoria privata Android: email account, elenco/miniature, copie offline, modifiche in attesa; backup Android disabilitato, regole di estrazione esplicite.
- Apertura esterna: URI FileProvider limitato alla cartella di esportazione temporanea, accesso in lettura; copie effettuate da app esterne non sono controllate da SamDrive.
- Scanner: Google Play Services ML Kit. Le scansioni confermate vengono caricate su Drive.
- Modifiche native: import Office su conferma esplicita, backup in My Drive, confronto della versione e copia separata in caso di conflitto rilevato. La conversione non garantisce fedeltà integrale né atomicità.
- Disconnessione: revoca OAuth e rimozione delle copie private; modifiche pendenti devono essere risolte prima.

## Checklist verifica Google
- [ ] Confermare progetto di produzione e proprietario; preferire progetto separato da test.
- [ ] Verificare nome app, email supporto, contatto sviluppatore, client Android (it.drive.app e impronta SHA-1 della firma effettiva).
- [ ] Pubblicare home page e informativa privacy accessibili senza login su dominio controllato; verificare dominio in Search Console se richiesto.
- [ ] Informativa: dati trattati, finalità, condivisione, conservazione e cancellazione, contatto, rispetto Google API Services User Data Policy e Limited Use. Verificare che descriva l'implementazione reale.
- [ ] Audience External e Data Access: dichiarare lo scope Drive e motivare perché drive.file non basta per il file manager.
- [ ] Registrare video dimostrativo completo: consenso, elenco file, gestione, condivisione, offline, revoca e cancellazione.
- [ ] Inviare in OAuth Verification Center e rispondere alle richieste di Google. Non dichiarare l'app verificata prima dell'approvazione.
- [ ] Verificare se Google richiede una valutazione CASA: architettura locale senza server SamDrive; nessuna esenzione presunta.

## Checklist sicurezza prima del rilascio
- [ ] Verificare APK release non debuggabile, firma e manifest risultante.
- [ ] Controllare Android Lint, test, dipendenze SESL e vulnerabilità, inclusi artefatti transitivi; verificare licenze.
- [ ] Provare con account di test: token scaduto, cambio account, revoca, URI esterni, offline senza rete, permessi ereditati, condivisione pubblica, errori e conflitti.
- [ ] Verificare su dispositivo eliminazione cache e dati, assenza di token nei log, backup/trasferimento, accessibilità, uso memoria e batteria.
- [ ] Provare conversione Docs/Sheets/Slides su documenti di prova, con revisioni concorrenti e perdita di rete. Controllare backup e fedeltà.
- [ ] Riesaminare rischio residuo di sovrascrittura concorrente: controllo versione e If-Match quando disponibile non dimostrano garanzia atomica.
- [ ] Audit indipendente e/o valutazione richiesta da Google, se applicabile.

Fonti ufficiali:
- https://developers.google.com/workspace/drive/api/guides/manage-uploads
- https://developers.google.com/workspace/drive/api/guides/api-specific-auth
- https://developers.google.com/identity/protocols/oauth2/production-readiness/restricted-scope-verification
- https://developers.google.com/identity/protocols/oauth2/policies

Stato: preparazione tecnica, non approvazione Google né certificazione di sicurezza.