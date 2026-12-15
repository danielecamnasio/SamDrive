# Drive 0.1.0 — prototipo grafico

Android 12+ (API 31), Kotlin, JDK 17. Aprire la cartella in Android Studio, sincronizzare Gradle (8.11.1 consigliato per AGP 8.9.2), installare Android SDK 35 e avviare su emulatore o dispositivo. Il wrapper Gradle non è incluso: usare una installazione Gradle compatibile o generarlo localmente con `gradle wrapper --gradle-version 8.11.1`.

Implementato: quattro tab navigabili, tema automatico, icona vettoriale originale, schermate senza account. I pulsanti di connessione, ricerca e creazione mostrano esplicitamente un messaggio di funzionalità non disponibile. Nessun dato dimostrativo spacciato per reale.

Non implementato: OAuth Google, API Drive, operazioni file, SESL9. L'interfaccia usa viste Android native personalizzate per evitare dipendenze SESL non verificate. Prima della distribuzione verificare target SDK richiesto, accessibilità, compatibilità, licenze e marchi. Per OAuth configurare un progetto Google Cloud con Drive API, client Android associato al package e SHA-1 della firma, consenso e scope appropriati. Non inserire segreti nel codice.

Non compilato né testato: ambiente di generazione privo di Android SDK e Gradle. Nessun APK incluso.
