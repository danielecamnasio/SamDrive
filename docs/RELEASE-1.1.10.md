# Drive 1.1.10 — rilascio personale

Prima versione stabile basata su Nextcloud. Sostituisce SamDrive 1.0.1, che usava Google Drive.

- **Nextcloud al posto di Google Drive:** accesso con indirizzo del server (solo https), nome utente e password o password app; file via WebDAV, account e condivisioni via OCS.
- **Nome:** l'app ora si chiama Drive. Il package resta `it.drive.app`, con la stessa firma.
- **Navigazione:** scorrimento orizzontale tra Home, File, Speciali, Condivisi e Cestino.
- **Aspetto:** barra di ricerca flottante in stile Samsung, sfondo nero, icone outline One UI, icona dell'app viola.

## Passaggio dalla 1.0.1

Dopo l'aggiornamento serve collegare un account Nextcloud. L'accesso Google non è più presente.

## Limitazioni

- I caricamenti passano interamente dalla memoria: i file molto grandi possono non riuscire.
- Nella schermata di accesso l'icona dell'occhio mostra la password ma non la nasconde di nuovo.
- I test unitari coprono le regole di sincronizzazione, non le chiamate a un server Nextcloud reale.
- Solo uso personale, nessuna distribuzione pubblica.
