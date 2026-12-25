# COSMIC AI Analyzer per Visual Paradigm

[English](README.md)

Un plugin che legge un documento di use case, ne misura la dimensione funzionale con il metodo COSMIC (ISO/IEC 19761) usando un modello linguistico, e disegna i diagrammi UML con la misura accanto a ogni elemento.

La misura del modello è una proposta: si rivede, si corregge e si esporta. Finché non è rivista, il report la chiama "stima automatica".

## Che cosa fa

1. **Legge** un documento `.docx`, `.pdf` o `.txt` e trova gli use case, gli attori e le relazioni.
2. **Chiede quali use case misurare** e dice prima quante richieste e quanti token servono.
3. **Misura** ogni frase: Entry, Exit, Read e Write, con functional user, data group e oggetto di interesse.
4. **Disegna** i diagrammi degli use case con i CFP. A scelta anche un diagramma di attività per processo, il diagramma di contesto COSMIC e le classi del dominio. I diagrammi non fanno richieste al modello.
5. **Fa rivedere** ogni movimento accanto alla frase del documento da cui viene. Ogni correzione aggiorna i CFP e i diagrammi, lascia una traccia e si può annullare.
6. **Esporta** un file Excel con la misura, la matrice, le informazioni sulla misura e le modifiche.

## Che cosa serve

- **Visual Paradigm.** Provato con la 17.3 e la 18.1.
- **Un modello linguistico** dietro un servizio compatibile con le API di OpenAI: un server locale, per esempio LM Studio, oppure un servizio a consumo con la sua chiave.
- Per leggere i PDF il plugin usa Apache PDFBox, che è già nello zip.

Il testo del documento viene mandato al servizio che scegli. Se è riservato, usa un modello locale.

## Installazione

1. In Visual Paradigm apri **Help > Install Plugin**, scegli l'opzione per il file zip e indica `CosmicVPPlugin-v<versione>.zip`.
2. Riavvia Visual Paradigm.
3. Apri il pannello con **Ctrl+Alt+C**, o dal menu **Tools**.
4. Nella scheda **Impostazioni** scrivi l'indirizzo del server e il modello, poi premi **Prova connessione**.

## Quale modello

Premi **Prova il modello** nelle Impostazioni: il modello legge e misura un esempio breve di cui si conosce la risposta. Alla fine sai se è adatto, quale modalità conviene e quanto durerebbe il tuo documento. Il giudizio viene dalle risposte e dal tempo, non dal nome o dalla dimensione del modello.

Modelli provati il 25 dicembre 2026, con LM Studio su una RTX 4090:

| Modello | Esito | Movimenti dell'esempio | Tempo per use case |
|---|---|---|---|
| gpt-oss-20b | adatto | 12 su 12 | 22 secondi |
| Qwen4 35B A3B | adatto ma lento | 12 su 12 | 1 minuto e 55 |
| Gemma 4 26B A4B | adatto ma lento | 12 su 12 | 2 minuti e 9 |
| EuroLLM 22B | sconsigliato | non ha letto l'esempio | |

- **In locale** la scheda di riferimento è una RTX 3090 o 4090, con 24 GB di memoria. Un modello che non ci sta tutto funziona, ma è molto più lento.
- **Il punto di partenza è gpt-oss-20b.** I modelli più piccoli non sono un obiettivo del plugin.
- **Il contesto** del modello va impostato a 65536 token, soprattutto per i documenti lunghi.
- **Con un servizio a consumo** la prova si paga come le altre richieste: circa 30, da 90.000 a 170.000 token secondo il modello.

## Quanto è precisa

Con gpt-oss-20b, su sette documenti già misurati da esperti (119 processi, 593 movimenti di dati), il plugin trova 589 o 590 movimenti, secondo il giro, e ne aggiunge da 7 a 10 di troppo. In 110 o 111 processi su 119 il numero di CFP è lo stesso degli esperti.

Su un documento nuovo aspettati qualche errore in più: le regole sono state messe a punto su questi stessi documenti. Per questo il plugin ti mostra le frasi di ogni movimento e ti elenca che cosa conviene ricontrollare.

## Limiti

- Il plugin è stato messo a punto su documenti in inglese.
- Un modello locale può dare risposte un po' diverse dopo che è stato tolto dalla memoria e ricaricato. Tre misure di Albergate, 62 processi, nello stesso giorno hanno dato 366, 364 e 364 CFP. Per confrontare due misure, tieni il modello in memoria fra l'una e l'altra.
- I diagrammi di attività, di contesto e delle classi sono disegnati dalla misura: se la misura è sbagliata, lo sono anche loro.
