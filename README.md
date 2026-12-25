# COSMIC AI Analyzer for Visual Paradigm

[Italiano](README.it.md)

A plugin that reads a use case document, measures its functional size with the COSMIC method (ISO/IEC 19761) by means of a language model, and draws the UML diagrams with the size next to each element.

What the model produces is a proposal: you review it, correct it and export it. Until you have reviewed it, the report calls it an "automatic estimate".

## What it does

1. **Reads** a `.docx`, `.pdf` or `.txt` document and finds the use cases, the actors and the relationships.
2. **Asks which use cases to measure**, and first tells you how many requests and tokens it will take.
3. **Measures** each sentence: Entry, Exit, Read and Write, with functional user, data group and object of interest.
4. **Draws** the use case diagrams with the CFP. If you want, also one activity diagram per process, the COSMIC context diagram and the domain classes. Drawing sends no requests to the model.
5. **Lets you review** each movement next to the sentence it comes from. Every correction updates the CFP and the diagrams, leaves a trace and can be undone.
6. **Exports** an Excel file with the measurement, the matrix, the information about the measurement and the changes.

## What you need

- **Visual Paradigm.** Tried with 17.3 and 18.1.
- **A language model** behind a service compatible with the OpenAI API: a local server, such as LM Studio, or a paid service with its key.
- To read PDF files the plugin uses Apache PDFBox, which is already in the zip.

The text of the document is sent to the service you choose. If it is confidential, use a local model.

## Installation

1. In Visual Paradigm open **Help > Install Plugin**, choose the zip option and select `CosmicVPPlugin-v<version>.zip`.
2. Restart Visual Paradigm.
3. Open the panel with **Ctrl+Alt+C**, or from the **Tools** menu.
4. In the **Settings** tab enter the server address and the model, then press **Test connection**.

## Which model

Press **Try the model** in the Settings: the model reads and measures a short example whose answer is known. At the end you know whether it is suitable, which mode to use and how long your document would take. The verdict comes from the answers and the time, not from the name or the size of the model.

Models tried on 25 December 2026, with LM Studio on an RTX 4090:

| Model | Verdict | Movements of the example | Time per use case |
|---|---|---|---|
| gpt-oss-20b | suitable | 12 of 12 | 22 seconds |
| Qwen4 35B A3B | suitable but slow | 12 of 12 | 1 minute 55 |
| Gemma 4 26B A4B | suitable but slow | 12 of 12 | 2 minutes 9 |
| EuroLLM 22B | not recommended | could not read the example | |

- **Locally** the reference card is an RTX 3090 or 4090, with 24 GB of memory. A model that does not fit works, but it is much slower.
- **The starting point is gpt-oss-20b.** Smaller models are not a goal of the plugin.
- **The context** of the model should be set to 65536 tokens, above all for long documents.
- **With a paid service** the trial is charged like any other request: about 30 requests, from 90,000 to 170,000 tokens depending on the model.

## How accurate it is

With gpt-oss-20b, on seven documents already measured by experts (119 processes, 593 data movements), the plugin finds 589 or 590 movements, depending on the run, and adds 7 to 10 that should not be there. In 110 or 111 processes out of 119 the number of CFP is the same as the experts'.

On a new document expect a few more errors: the rules were developed on these same documents. This is why the plugin shows you the sentence behind each movement and lists what is worth checking again.

## Limits

- The plugin was developed on documents written in English.
- A local model may give slightly different answers after it is unloaded and loaded again. Three measurements of Albergate, 62 processes, on the same day gave 366, 364 and 364 CFP. To compare two measurements, keep the model in memory between them.
- The activity, context and class diagrams are drawn from the measurement: if the measurement is wrong, so are they.
