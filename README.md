<p align="center">
  <img src="docs/images/icon.svg" alt="Icona di Drive" width="128">
</p>

# Drive

Applicazione Cloud Drive per Android in grafica One UI per Nextcloud.

## Funzioni principali

- **Navigazione One UI:** Home, File, Speciali, Condivisi e Cestino, con scorrimento orizzontale tra le sezioni.
- **Gestione dei file:** caricamento, download, nuove cartelle, spostamento, copia, rinomina, eliminazione e ripristino dal cestino.
- **Ricerca** in tutto lo spazio Nextcloud.
- **Condivisione** con altre persone o tramite link.
- **Anteprime** di immagini, PDF, audio e video. Per i documenti Word, Excel e PowerPoint l'anteprima è semplificata e in sola lettura.
- **Scansione** di documenti in PDF, salvati direttamente su Nextcloud.
- **File offline** con aggiornamento automatico, limite di spazio configurabile e scelta della rete da usare.

## Requisiti

- Android 12 o successivo.
- Un account Nextcloud su un server raggiungibile in `https`.
- Google Play Services, solo per la scansione dei documenti.

## Installazione

1. Scarica l'APK più recente dalla [pagina delle release](https://github.com/danielecamnasio/drive/releases).
2. Aprilo sul telefono e consenti l'installazione da questa origine, se richiesto.
3. Apri Drive e inserisci indirizzo del server, nome utente e password. È consigliata una password app, da creare nelle impostazioni di sicurezza di Nextcloud.

Chi arriva da SamDrive 1.0.1 può installare la nuova versione sopra la precedente, poi deve collegare un account Nextcloud.

## Branch

| Branch | Uso |
| --- | --- |
| `main` | Versione stabile, da cui escono le release |
| `beta` | Sviluppo delle nuove funzioni |
| `beta-google` | Vecchia versione per Google Drive, parcheggiata |

## Limiti noti

- I file molto grandi possono non caricarsi, perché passano interamente dalla memoria del telefono.
- Nella schermata di accesso, l'icona dell'occhio mostra la password ma non la nasconde di nuovo.
- I test automatici coprono le regole di sincronizzazione, non le chiamate a un server Nextcloud reale.

Le note di ogni versione sono nella cartella [docs](docs), a partire dalla [1.1.10](docs/RELEASE-1.1.10.md).

---

Progetto per solo uso personale, non destinato alla distribuzione pubblica.
