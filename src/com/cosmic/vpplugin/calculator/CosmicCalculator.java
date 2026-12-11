package com.cosmic.vpplugin.calculator;

import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalArea;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Motore di calcolo COSMIC (Fase 3).
 *
 * Implementa, sulla struttura dati gia' esistente {@link CosmicJsonModel},
 * le regole di conteggio descritte nel paper CosMet (Sez. 2.1 e Tab. 1):
 *
 *  - Ogni Data Movement (Entry "E", Exit "X", Read "R", Write "W") presente
 *    in un {@link SubProcess#dataMovementType} vale 1 CFP (COSMIC Function
 *    Point). I sotto-processi con {@code dataMovementType == null} (nessun
 *    movimento dati, es. un semplice click che non scambia dati) non
 *    contribuiscono al conteggio.
 *
 *  - Regola COSMIC di validita' minima di un Functional Process: deve
 *    contenere almeno 2 CFP, tipicamente una Entry più una Write o una Exit
 *    ("Each process must include at least two CFPs, typically formed by an
 *    E plus either a W or an X" - si veda Sez. 2.1 del paper). Questa classe
 *    NON scarta né "corregge" i FP che non rispettano la regola (sarebbe
 *    un'invenzione arbitraria di dati non presenti nell'input): si limita a
 *    segnalarli come warning nel report, cosi' che l'utente/misuratore possa
 *    intervenire manualmente sui requisiti, in linea con lo spirito di
 *    "trasparenza e interpretabilita'" di CosMet.
 *
 *  - Un singolo Use Case puo' generare piu' Functional Process (mai un
 *    rapporto 1:1 imposto): il totale per Use Case e' semplicemente la somma
 *    dei CFP dei suoi FP; il totale di AREA FUNZIONALE e' la somma dei suoi
 *    Use Case; il totale di progetto e' la somma dei totali di area.
 *
 *  - v5.0: il report e' RAGGRUPPATO PER AREA FUNZIONALE ({@link AreaReport}),
 *    come la struttura del modello ({@code Project -> FunctionalArea ->
 *    UseCase}). Ogni use case appartiene a una sola area, quindi uno use case
 *    mostrato anche su altri diagrammi (vista ausiliaria di un
 *    &lt;&lt;include&gt;&gt; cross-area) NON viene mai contato due volte.
 *
 * La classe e' interamente "stateless" per {@link #compute}: ogni chiamata
 * riceve il modello e restituisce un nuovo {@link CosmicReport}, senza
 * effetti collaterali su {@link CosmicJsonModel} (che resta la fonte di
 * verita' proveniente dal JSON/LLM). L'unica eccezione deliberata e'
 * {@link #applyViolationFlags}, introdotto in v2.0 per l'Epic 5: scrive
 * {@code UseCase.violation} SUL modello, perche' e' proprio quel campo che
 * il generatore di diagramma legge per decidere se colorare la shape.
 *
 * NOVITA' v2.0 (Ultimate):
 *  - {@link #computeScoped}: Epic 3 (multi-diagramma / context-awareness).
 *    Calcola un report limitato a un sottoinsieme di Use Case (tipicamente:
 *    quelli disegnati sul diagramma attualmente attivo in VP, individuati
 *    da {@code UseCase.diagramId}), lasciando {@link #compute} come calcolo
 *    "Totale Progetto" invariato.
 *  - {@link #applyViolationFlags}: Epic 5 (feedback visivo). Dopo un
 *    {@link #compute}, propaga sul modello un messaggio di violazione
 *    sintetico per ogni Use Case che contiene almeno un FP non conforme.
 */
public final class CosmicCalculator {

    /** I quattro tipi di Data Movement validi secondo il manuale COSMIC. */
    private static final String ENTRY = "E";
    private static final String EXIT = "X";
    private static final String READ = "R";
    private static final String WRITE = "W";

    public CosmicReport compute(CosmicJsonModel model) {
        return computeScoped(model, null);
    }

    /**
     * Come {@link #compute}, ma se {@code useCaseIdsInScope} non e' null
     * limita la somma ai soli Use Case il cui {@code id} e' contenuto
     * nell'insieme (Epic 3: CFP "nello scope del diagramma attivo").
     * Se {@code useCaseIdsInScope} e' null, il comportamento e' identico
     * a prima (Totale Progetto, tutti gli Use Case).
     */
    public CosmicReport computeScoped(CosmicJsonModel model, Set<String> useCaseIdsInScope) {
        CosmicReport report = new CosmicReport(model.projectName);

        for (FunctionalArea area : model.functionalAreas()) {
            AreaReport areaReport = new AreaReport(area.id, area.name, area.subsystem, area.label());

            for (UseCase uc : area.useCases()) {
                if (useCaseIdsInScope != null && !useCaseIdsInScope.contains(uc.id)) {
                    continue;
                }
                UseCaseReport ucReport = new UseCaseReport(uc.id, uc.name);

                // v7.0 - un use case ASTRATTO o un FRAMMENTO incluso non e' misurabile: nessun processo funzionale, nessun CFP, nessuna
                // violazione (i suoi passi sono contati nei figli concreti / negli use case che lo includono)
                if (!uc.isMeasurable()) {
                    ucReport.measurable = false;
                    ucReport.role = uc.abstractUc ? "abstract" : "fragment";
                    areaReport.useCases.add(ucReport);
                    continue;
                }
                for (FunctionalProcess fp : uc.functionalProcesses) {
                    FunctionalProcessReport fpReport = computeFunctionalProcess(fp);
                    // v7.2 - Caso B: se lo use case include altri use case AUTONOMI e il processo ha una riga di include, il Write/Exit (o l'Entry)
                    // mancante sta nel processo incluso, gia' misurato nel proprio use case: non e' una violazione del chiamante. Si dichiara
                    // nella nota del processo, ma il processo resta contato per quello che ha (nessun CFP inventato).
                    if (fpReport.warning != null && !uc.includesIds.isEmpty() && hasIncludeRow(fp) && !hasUnmeasuredRow(fp)) {
                        fpReport.note = "Processo completato dagli use case inclusi (" + String.join(", ", uc.includesIds) + "), misurati a parte e qui non ricontati: "
                                + fpReport.warning;
                        fpReport.warning = null;
                        fpReport.completedByInclude = true;
                    }
                    ucReport.functionalProcesses.add(fpReport);
                    ucReport.totalCfp += fpReport.totalCfp;
                }
                // v7.0 - "contenitore": include altri use case e ha solo passi di navigazione (nessun data movement proprio)
                ucReport.composite = ucReport.totalCfp == 0 && !uc.includesIds.isEmpty() && !hasUnmeasured(uc) && hasAnySubProcess(uc);

                areaReport.useCases.add(ucReport);
                areaReport.totalCfp += ucReport.totalCfp;
            }

            if (areaReport.useCases.isEmpty()) {
                continue;     // area senza use case (o nessuno nello scope): niente riga vuota
            }
            report.areas.add(areaReport);
            report.totalCfp += areaReport.totalCfp;
        }

        return report;
    }

    /**
     * Epic 5: propaga sul modello (mutandolo) un messaggio di violazione
     * sintetico per ogni Use Case che ha almeno un Functional Process non
     * conforme alla regola minima COSMIC. Il generatore/service leggeranno
     * {@code UseCase.violation} per applicare il feedback visivo sulla
     * shape (stereotipo/colore). Se un Use Case torna conforme dopo una
     * modifica, il campo viene ripulito (settato a null) per far
     * "sparire" la colorazione di allarme.
     */
    public void applyViolationFlags(CosmicJsonModel model, CosmicReport report) {
        Map<String, UseCaseReport> byId = new LinkedHashMap<>();
        for (UseCaseReport r : report.allUseCases()) {
            byId.put(r.id, r);
        }
        for (UseCase uc : model.allUseCases()) {
            UseCaseReport r = byId.get(uc.id);
            uc.violation = (r != null && r.measurable && !r.composite) ? buildViolationSummary(uc, r) : null;
        }
    }

    /** Riga "Include UC-..." (use case incluso autonomo, caso B) fra i sotto-processi del processo. */
    private static boolean hasIncludeRow(FunctionalProcess fp) {
        for (SubProcess sp : fp.subProcesses) {
            if (sp.description != null && INCLUDE_ROW.matcher(sp.description).find()) return true;
        }
        return false;
    }

    private static boolean hasUnmeasuredRow(FunctionalProcess fp) {
        for (SubProcess sp : fp.subProcesses) if (sp.unmeasured) return true;
        return false;
    }

    private static final java.util.regex.Pattern INCLUDE_ROW = java.util.regex.Pattern.compile("(?i)^\\s*include[sd]?\\s+(?:the\\s+)?(?:use\\s+case\\s+)?UC[-_]?[A-Za-z0-9]");

    private static boolean hasAnySubProcess(UseCase uc) {
        for (FunctionalProcess fp : uc.functionalProcesses) if (!fp.subProcesses.isEmpty()) return true;
        return false;
    }

    private static boolean hasUnmeasured(UseCase uc) {
        for (FunctionalProcess fp : uc.functionalProcesses) {
            for (SubProcess sp : fp.subProcesses) if (sp.unmeasured) return true;
        }
        return false;
    }

    private String buildViolationSummary(UseCase uc, UseCaseReport ucReport) {
        List<String> problems = new ArrayList<>();
        boolean incomplete = false;
        for (FunctionalProcessReport fp : ucReport.functionalProcesses) {
            if (fp.warning != null) {
                problems.add("[" + fp.fpId + "] " + fp.warning);
                incomplete = true;
            }
            if (!fp.unknownMovementTypes.isEmpty()) {
                problems.add("[" + fp.fpId + "] Data movement non riconosciuti: " + fp.unknownMovementTypes);
            }
        }
        if (problems.isEmpty()) {
            return null;
        }
        // v7.0 - uno use case che ne include altri AUTONOMI (Caso B) non ricontano le loro funzionalita': i suoi passi propri (menu, form dei
        // filtri) possono non bastare a formare una transazione. Si spiega, perche' la causa non e' un errore di misura ma di struttura.
        if (incomplete && !uc.includesIds.isEmpty()) {
            problems.add("Nota: lo use case include altri use case (" + String.join(", ", uc.includesIds) + ") che sono processi funzionali "
                    + "autonomi gia' misurati nei loro use case e qui NON si ricontano; i passi propri di questo use case non formano da soli "
                    + "una transazione completa. Se e' un semplice contenitore/menu verificare se ha davvero un processo funzionale proprio.");
        }
        return String.join(" | ", problems);
    }

    private FunctionalProcessReport computeFunctionalProcess(FunctionalProcess fp) {
        FunctionalProcessReport fpReport = new FunctionalProcessReport(fp.fpId, fp.fpName, fp.triggeringEvent);

        countMovements(fp, fpReport);

        fpReport.totalCfp = fpReport.entryCount + fpReport.exitCount + fpReport.readCount + fpReport.writeCount;

        // Regola COSMIC minima: almeno 1 Entry e almeno 1 (Write o Exit).
        boolean hasEntry = fpReport.entryCount > 0;
        boolean hasWriteOrExit = fpReport.writeCount > 0 || fpReport.exitCount > 0;
        if (fpReport.totalCfp < 2 || !hasEntry || !hasWriteOrExit) {
            List<String> why = new ArrayList<>();
            if (!hasEntry) why.add("manca l'Entry che avvia il processo");
            if (!hasWriteOrExit) why.add("manca un Write o un Exit (il processo non produce ne' memorizza nulla)");
            if (why.isEmpty()) why.add("meno di 2 CFP");
            fpReport.warning = "Il processo funzionale non rispetta la regola minima COSMIC "
                    + "(>= 2 CFP, con almeno una Entry e una Write/Exit): " + String.join("; ", why)
                    + ". CFP attuali = " + fpReport.totalCfp + ". Verificare i requisiti di origine.";
        }

        return fpReport;
    }

    /**
     * v3.0 - CFP di ogni singolo sotto-processo, con la STESSA regola usata da {@link #compute}
     * (utile per il CSV di dettaglio, che replica la tabella "Measurement" del professore):
     * 1 per ogni Data Movement valido, 0 per "nessun movimento dati" e 0 per i messaggi di
     * errore/conferma (Exit con DG/OOI "Message(s)") successivi al primo dello stesso FP.
     */
    public int[] cfpPerSubProcess(FunctionalProcess fp) {
        return countMovements(fp, null);
    }

    /**
     * Cuore del conteggio. Regola COSMIC (manuale + paper CosMet, Sez. 3.2.2 e prompt.py del professore:
     * "DG (Messages) - OOI (Message) - Exit. It must be counted only once."): tutti i messaggi di errore e
     * di conferma di un Functional Process sono classificati Exit ma valgono UN SOLO CFP per processo.
     *
     * @param report se non null viene popolato con i contatori E/X/R/W
     * @return CFP di ogni sotto-processo, nello stesso ordine di {@code fp.subProcesses}
     */
    private int[] countMovements(FunctionalProcess fp, FunctionalProcessReport report) {
        int[] perRow = new int[fp.subProcesses.size()];
        boolean messageExitAlreadyCounted = false;
        // v7.2 - deduplicazione rigorosa per (tipo, data group, oggetto di interesse) + Entry consecutive sullo stesso oggetto
        MovementDeduper deduper = new MovementDeduper();
        for (int i = 0; i < fp.subProcesses.size(); i++) {
            SubProcess sp = fp.subProcesses.get(i);
            String dm = normalize(sp.dataMovementType);
            if (dm == null) {
                continue; // nessun movimento dati per questo sotto-processo (es. semplice click)
            }
            if ((ENTRY.equals(dm) || EXIT.equals(dm) || READ.equals(dm) || WRITE.equals(dm)) && deduper.isDuplicate(dm, sp)) {
                if (report != null) report.duplicateMovements++;
                continue;
            }
            switch (dm) {
                case ENTRY:
                    perRow[i] = 1;
                    if (report != null) report.entryCount++;
                    break;
                case EXIT:
                    if (isMessageMovement(sp)) {
                        if (messageExitAlreadyCounted) {
                            if (report != null) report.ignoredMessageExits++;
                            break; // 0 CFP: messaggio gia' contato per questo FP
                        }
                        messageExitAlreadyCounted = true;
                    }
                    perRow[i] = 1;
                    if (report != null) report.exitCount++;
                    break;
                case READ:
                    perRow[i] = 1;
                    if (report != null) report.readCount++;
                    break;
                case WRITE:
                    perRow[i] = 1;
                    if (report != null) report.writeCount++;
                    break;
                default:
                    if (report != null) report.unknownMovementTypes.add(sp.dataMovementType);
                    break;
            }
        }
        return perRow;
    }

    private static boolean isMessageMovement(SubProcess sp) {
        return isMessageName(sp.objectOfInterest) || isMessageName(sp.dataGroup);
    }

    private static boolean isMessageName(String s) {
        if (s == null) {
            return false;
        }
        String t = s.trim().toLowerCase();
        return t.equals("message") || t.equals("messages");
    }

    private String normalize(String dataMovementType) {
        if (dataMovementType == null) {
            return null;
        }
        String trimmed = dataMovementType.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        // Accetta sia la sigla ("E","X","R","W") sia il nome per intero
        // ("Entry","Exit","Read","Write"), case-insensitive, per tollerare
        // eventuali variazioni nell'output del futuro LLM reale.
        String upper = trimmed.toUpperCase();
        switch (upper) {
            case "E": case "ENTRY": return ENTRY;
            case "X": case "EXIT": return EXIT;
            case "R": case "READ": return READ;
            case "W": case "WRITE": case "D": case "DELETE": return WRITE; // come parseGPTResponse(): DM che inizia per 'D' => Write
            default: return upper; // resta "sconosciuto": verra' segnalato
        }
    }

    // ==================================================================
    // Modello del report (in-memory, riusabile sia per stampa testuale
    // sia per eventuale futura serializzazione/visualizzazione grafica)
    // ==================================================================

    public static final class CosmicReport {
        public final String projectName;
        /** v5.0 - Totali raggruppati per area funzionale (solo aree con almeno uno use case nello scope). */
        public final List<AreaReport> areas = new ArrayList<>();
        /** Totale di progetto = somma dei totali di area. */
        public int totalCfp;

        public CosmicReport(String projectName) {
            this.projectName = projectName;
        }

        /** Tutti i report degli use case, area per area (vista derivata: non e' una lista memorizzata). */
        public List<UseCaseReport> allUseCases() {
            List<UseCaseReport> out = new ArrayList<>();
            for (AreaReport a : areas) {
                out.addAll(a.useCases);
            }
            return out;
        }

        public UseCaseReport findUseCase(String ucId) {
            if (ucId == null) {
                return null;
            }
            for (AreaReport a : areas) {
                for (UseCaseReport r : a.useCases) {
                    if (ucId.equals(r.id)) {
                        return r;
                    }
                }
            }
            return null;
        }

        public AreaReport findArea(String areaId) {
            if (areaId == null) {
                return null;
            }
            for (AreaReport a : areas) {
                if (areaId.equals(a.id)) {
                    return a;
                }
            }
            return null;
        }

        /** Report leggibile, pensato per essere stampato nella JTextArea di log. */
        public String toText() {
            StringBuilder sb = new StringBuilder();
            sb.append("=== COSMIC Functional Size Measurement ===\n");
            sb.append("Progetto: ").append(projectName).append("\n");
            sb.append("TOTALE: ").append(totalCfp).append(" CFP\n\n");

            for (AreaReport area : areas) {
                sb.append("## Area funzionale [").append(area.label).append("]");
                if (area.subsystem != null) {
                    sb.append(" (").append(area.subsystem).append(")");
                }
                sb.append(" -> ").append(area.totalCfp).append(" CFP, ").append(area.useCases.size()).append(" use case\n");
                for (UseCaseReport uc : area.useCases) {
                    if (!uc.measurable) {
                        sb.append("- Use Case [").append(uc.id).append("] ").append(uc.name)
                          .append(" -> non misurabile (").append("abstract".equals(uc.role) ? "astratto: misurano i figli concreti"
                                  : "frammento incluso: contato negli use case che lo includono").append(")\n");
                        continue;
                    }
                    sb.append("- Use Case [").append(uc.id).append("] ").append(uc.name);
                    if (uc.composite) sb.append(" -> contenitore: nessun data movement proprio (i processi inclusi sono misurati nei loro use case)\n");
                    else if (uc.totalCfp > 0) sb.append(" -> ").append(uc.totalCfp).append(" CFP\n");
                    else sb.append(" -> non misurato\n");
                    for (FunctionalProcessReport fp : uc.functionalProcesses) {
                        sb.append("    * FP [").append(fp.fpId).append("] ").append(fp.fpName);
                        if (fp.totalCfp > 0) {
                            sb.append(": E=").append(fp.entryCount)
                              .append(" X=").append(fp.exitCount)
                              .append(" R=").append(fp.readCount)
                              .append(" W=").append(fp.writeCount)
                              .append(" -> ").append(fp.totalCfp).append(" CFP\n");
                        } else {
                            sb.append(": non misurato\n");
                        }
                        if (fp.note != null) {
                            sb.append("      [NOTA] ").append(fp.note).append("\n");
                        }
                        if (fp.warning != null) {
                            sb.append("      [WARNING] ").append(fp.warning).append("\n");
                        }
                        if (!fp.unknownMovementTypes.isEmpty()) {
                            sb.append("      [WARNING] Data movement type non riconosciuti: ")
                              .append(fp.unknownMovementTypes).append("\n");
                        }
                    }
                    if (uc.functionalProcesses.isEmpty()) {
                        sb.append("    (nessun Functional Process ancora mappato per questo Use Case)\n");
                    }
                }
                sb.append("\n");
            }
            return sb.toString();
        }

        /** Vista "a mappa" per chi preferisce lavorare con dati strutturati invece di testo (stessa gerarchia del modello). */
        public Map<String, Object> toMap() {
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("projectName", projectName);
            root.put("totalCfp", totalCfp);
            List<Object> areaList = new ArrayList<>();
            for (AreaReport area : areas) {
                Map<String, Object> areaMap = new LinkedHashMap<>();
                areaMap.put("id", area.id);
                areaMap.put("name", area.name);
                areaMap.put("subsystem", area.subsystem);
                areaMap.put("totalCfp", area.totalCfp);
                List<Object> ucList = new ArrayList<>();
                for (UseCaseReport uc : area.useCases) {
                    Map<String, Object> ucMap = new LinkedHashMap<>();
                    ucMap.put("id", uc.id);
                    ucMap.put("name", uc.name);
                    if (uc.measurable && !uc.composite && uc.totalCfp > 0) ucMap.put("totalCfp", uc.totalCfp);   // v7.2: mai "totalCfp": 0 per cio' che non e' misurato
                    ucMap.put("measurable", uc.measurable);
                    if (uc.composite) ucMap.put("composite", true);
                    if (uc.role != null) ucMap.put("role", uc.role);
                    List<Object> fpList = new ArrayList<>();
                    for (FunctionalProcessReport fp : uc.functionalProcesses) {
                        Map<String, Object> fpMap = new LinkedHashMap<>();
                        fpMap.put("fpId", fp.fpId);
                        fpMap.put("fpName", fp.fpName);
                        fpMap.put("triggeringEvent", fp.triggeringEvent);
                        if (fp.totalCfp > 0) {
                            fpMap.put("entry", fp.entryCount);
                            fpMap.put("exit", fp.exitCount);
                            fpMap.put("read", fp.readCount);
                            fpMap.put("write", fp.writeCount);
                            fpMap.put("totalCfp", fp.totalCfp);
                        }
                        fpMap.put("warning", fp.warning);
                        if (fp.note != null) fpMap.put("note", fp.note);
                        fpList.add(fpMap);
                    }
                    ucMap.put("functionalProcesses", fpList);
                    ucList.add(ucMap);
                }
                areaMap.put("useCases", ucList);
                areaList.add(areaMap);
            }
            root.put("functionalAreas", areaList);
            return root;
        }
    }

    /** v5.0 - Totale CFP di UNA area funzionale e dei suoi use case. */
    public static final class AreaReport {
        public final String id;
        public final String name;
        public final String subsystem;
        /** Etichetta pronta per UI/CSV: "F-PRE-04: Commissioned rooms management". */
        public final String label;
        public final List<UseCaseReport> useCases = new ArrayList<>();
        public int totalCfp;

        public AreaReport(String id, String name, String subsystem, String label) {
            this.id = id;
            this.name = name;
            this.subsystem = subsystem;
            this.label = label;
        }
    }

    public static final class UseCaseReport {
        public final String id;
        public final String name;
        public final List<FunctionalProcessReport> functionalProcesses = new ArrayList<>();
        public int totalCfp;
        /**
         * v7.0 - false per gli use case ASTRATTI e i FRAMMENTI inclusi (caso A): non hanno processi funzionali ne' CFP e non ricevono
         * alcuna etichetta (nemmeno {@code <<CFP:0>>}) ne' violazioni.
         */
        public boolean measurable = true;
        /** v7.0 - "abstract" | "fragment" per gli use case non misurabili, altrimenti null. */
        public String role;
        /** v7.0 - Use case "contenitore": include altri use case autonomi e non ha data movement propri (non e' una violazione). */
        public boolean composite;

        public UseCaseReport(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    public static final class FunctionalProcessReport {
        public final String fpId;
        public final String fpName;
        public final String triggeringEvent;
        public int entryCount;
        public int exitCount;
        public int readCount;
        public int writeCount;
        public int totalCfp;
        /** Messaggi di errore/conferma (Exit) oltre il primo, non contati (regola "counted only once"). */
        public int ignoredMessageExits;
        /** v7.0 - Movimenti identici (stesso tipo, data group e oggetto di interesse) oltre il primo, non contati. */
        public int duplicateMovements;
        /** Non-null se il FP viola la regola minima COSMIC (>=2 CFP, E + W/X). */
        public String warning;
        /** v7.2 - true se la regola minima e' soddisfatta dagli use case inclusi (caso B) e non dal processo da solo: nessuna violazione. */
        public boolean completedByInclude;
        /** v7.2 - Spiegazione informativa (non e' un warning), es. "completato dagli use case inclusi". */
        public String note;
        public final List<String> unknownMovementTypes = new ArrayList<>();

        public FunctionalProcessReport(String fpId, String fpName, String triggeringEvent) {
            this.fpId = fpId;
            this.fpName = fpName;
            this.triggeringEvent = triggeringEvent;
        }
    }
}
