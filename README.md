# JOpenC6Server

Un'implementazione nativa in Java del backend per il protocollo di messaggistica **C6**.
L'obiettivo principale del progetto è replicare e supportare accuratamente le specifiche del protocollo utilizzate dalla versione del client ufficiale contenuta nell'installer `c6-4.2.c6tinb426.exe`.

---

## Funzionalità Supportate

Il server implementa **tutti i comandi previsti dal documento ufficiale di OpenC6**, a cura di Alessio Periloso (*BigAlex*), con l'eccezione indicata più sotto.

OpenC6 era orientato soprattutto alla realizzazione del **client**: la gestione delle stanze era demandata al server ufficiale di Atlantide e non è documentata. Il protocollo delle stanze è stato quindi **ricostruito** analizzando con **Wireshark** il traffico del progetto [c6online.it](https://c6online.it) di Daniele *DaxWeb* Ciarapica.

All'inizio degli anni 2000 Alessio Periloso (*BigAlex*) rilasciò una versione **open source del server**, scritta in **Visual Basic 5**. I proprietari del progetto, però, modificavano spesso il protocollo, e quel server è diventato incompatibile con le versioni più recenti del client, compresa la `c6-4.2.c6tinb426.exe`.

### Funzionalità non implementate

- **IP visibile**: nel client l'utente può scegliere di rendere visibile il proprio indirizzo IP, che viene poi mostrato nel suo profilo. Questa funzionalità non è implementata dal server.
- **Status offline nel profilo**: nella documentazione di Alessio Periloso non è presente alcun riferimento allo stato offline nel profilo utente. Anche Daniele Ciarapica nel suo progetto [c6online.it](https://c6online.it) non ha gestito lo stato offline, facendo ritornare sempre lo stato disponibile.

---

## Architettura Tecnica

- **Core Engine:** Java con architettura multi-thread orientata agli oggetti
- **Storage:** Database **SQLite** tramite driver JDBC

---

## Roadmap & TODO

### Funzionalità

- [X] Memorizzazione cambio stato utente
- [ ] Orario dell'ultimo accesso
- [X] Stato del netfriend nel profilo
- [X] Stato del netfriend cercato
- [ ] Gestione messaggio personalizzato al client
- [ ] Se la stanza già esiste inviare messaggio al client
- [ ] Stanze pubbliche create all'avvio

### Sicurezza

- [X] Spoofing del mittente nei messaggi privati — il mittente ora è preso dalla sessione
- [ ] Comandi accettati senza login — prima del login accettare solo `LOGIN`
- [ ] Messaggi in una stanza senza esserne membro — controllo `roomDAO.isMember`
- [X] Registrazione web che chiude la connessione SQLite condivisa (DoS)
- [ ] Chiave AES nel sorgente e modalità ECB
- [ ] Esaurimento risorse e pacchetti malformati — pool limitato, timeout, tetto per IP
- [ ] Dati sensibili nei log — rimuovere `System.out`, usare log4j
- [ ] Da verificare: registrazione web — CSRF, rate limit, cookie sicuri

### Stabilità

- [X] Pulizia a fine sessione su tutti i percorsi — cleanup nel `finally`
- [ ] `PRAGMA foreign_keys = OFF` mai ripristinato in `NetFriendsDAO.addNetFriends`
- [X] Stanze non ripulite alla disconnessione — `INSERT OR IGNORE` e cleanup
- [X] Socket morto non fa più cadere chi sta inviando — `try/catch` per destinatario
- [ ] Un `read` non è un pacchetto — accumulare byte e separare con il campo lunghezza
- [X] Database nuovo senza le tabelle delle stanze — aggiunte a `initTable`

### Errori logici e di protocollo

- [ ] Profilo stanza: orientamento sbagliato — `getOrientamento` aggiunge `getGenere`
- [ ] Profilo stanza: sport duplicato — `getSport` aggiunto due volte
- [X] Profilo utente: stato di chi guarda — usava il richiedente invece di `nickProfile`
- [ ] Elenco stanze con la virgola — `split(",")` rompe stanze con virgola nel nome
- [ ] Codifica dei messaggi incoerente — parziale: sistemati i privati e `EnterRoomPacket` (ISO-8859-1); restano `MessageRoomPacket`, `NotifyEnterRoomPacket`, `NotifyExitRoomPacket`, `InfoLoginPacket`
- [ ] Off-by-one in `extractCmdReqUserOnLogin` — `< 21` deve essere `< 22`
- [ ] Lunghezze lette con segno — `byte nickLength` può essere negativo, usare `& 0xFF`
- [ ] Mock rimasto nel codice — `handleReqPuls` risponde con nick finto "nick"; descrizione fissa in `RoomDAO.create` già risolta
- [X] Lunghezze in byte (non caratteri) nei messaggi privati
- [ ] Charset unico per i messaggi — costante unica al posto dei `StandardCharsets` sparsi
- [X] Amici avvisati anche se l'utente cade — `ExitUserPacket` nel `finally`
- [ ] Nickname non validati — dalla registrazione web si creano nick con accenti/spazi/simboli

### Miglioramenti minori

- [ ] Inizializzazione lazy non thread-safe in `PingManagerUtils.getInstance`
- [ ] Scheduler del ping fragile — `RuntimeException` ferma i ping per sempre
- [ ] Scritture sul socket non sincronizzate — il thread del client scrive senza lock
- [ ] Messaggi privati a utenti offline scartati in silenzio
- [ ] Cambio stato senza notifica agli amici online
- [ ] Controllo doppio login non atomico

---

Progetto sviluppato a scopo di studio e preservazione digitale dei vecchi protocolli di messaggistica.

Si ringrazia Alessio (*BigAlex*) Periloso per aver effettuato il reversing del protocollo.
Si ringrazia inoltre Daniele (*DaxWeb*) Ciarapica per aver messo online il servizio [c6online.it](https://c6online.it), grazie al quale è stato possibile analizzare le parti del protocollo mancanti.