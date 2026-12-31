# Drive 2.0.1 — rilascio personale

Correzioni alla [2.0.0](RELEASE-2.0.0.md).

- **File molto grandi:** i caricamenti vengono inviati direttamente al server, senza passare interamente dalla memoria del telefono. Vale per i file scelti, le scansioni e le modifiche offline. L'avanzamento ora segue l'invio reale.
- **Password nel login:** l'icona dell'occhio ora mostra e nasconde la password.

## Limitazioni

- La dimensione massima di un file dipende anche dai limiti impostati sul server Nextcloud.
- Se l'app di origine non dichiara la dimensione del file, Drive ne crea prima una copia temporanea: serve spazio libero sul telefono.
- I test automatici coprono sincronizzazione e invio dei file, non le chiamate a un server Nextcloud reale.
- Solo uso personale, nessuna distribuzione pubblica.
