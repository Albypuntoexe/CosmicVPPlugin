package com.cosmic.vpplugin.service;

import com.cosmic.vpplugin.calculator.CosmicCalculator;
import com.cosmic.vpplugin.calculator.CosmicCalculator.AreaReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.FunctionalProcessReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.model.CosmicJsonModel;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v7.2 - Costruzione dei tre CSV del report (riepilogo, dettaglio per frase, totali per area). Estratta da {@code CosmicAiService} per essere
 * pura e verificabile fuori da Visual Paradigm.
 *
 * <h3>Cosa cambia rispetto alla v7.1</h3>
 * <ul>
 *   <li><b>Nessuna riga senza misura.</b> Gli use case ASTRATTI, i FRAMMENTI inclusi (caso A) e i CONTENITORI (nessun data movement proprio: i
 *       processi stanno negli use case inclusi) non producevano un processo funzionale, ma comparivano come righe con celle vuote o "0". Una riga
 *       del riepilogo c'e' solo per un processo funzionale che e' stato misurato davvero.</li>
 *   <li><b>Nessuno "0" al posto di "non misurato".</b> Un processo la cui misura e' fallita (nessun data movement) resta nel file perche'
 *       l'utente lo deve correggere, ma con le celle numeriche vuote e il motivo nella colonna Warning: uno "0" sembrerebbe una misura.
 *       Gli "0" nelle colonne Entry/Exit/Read/Write di un processo che HA CFP sono invece conteggi veri (es. Read = 0).</li>
 *   <li><b>Functional User pulito:</b> vedi {@link FunctionalUserResolver}: mai numerazione, mai vuoto se c'e' un attore noto, mai "user".</li>
 *   <li>Il CSV per area conta solo gli use case e i processi misurati.</li>
 * </ul>
 * Le colonne sono quelle di prima: {@code Use Case ID;Use Case Name;FP ID;FP Name;Entry;Exit;Read;Write;Total CFP;Warning;Triggering
 * Event;Functional User;Subsystem;Functional Area}.
 */
public final class CosmicCsvExporter {

    private CosmicCsvExporter() { }

    public static final String SUMMARY_HEADER =
            "Use Case ID;Use Case Name;FP ID;FP Name;Entry;Exit;Read;Write;Total CFP;Warning;Triggering Event;Functional User;Subsystem;Functional Area";
    public static final String DETAIL_HEADER = "Use Case ID;Use Case Name;FP ID;Step;Sub-process;FU;DG;OOI;DM;CFP;Inlined From;Note";
    public static final String AREA_HEADER = "Area ID;Area Name;Subsystem;Use Cases;Total CFP;Functional Processes";

    /** true se lo use case e' stato misurato come processo funzionale (non astratto, non frammento, non contenitore). */
    static boolean isMeasured(UseCaseReport uc) {
        return uc.measurable && !uc.composite;
    }

    public static String summary(CosmicJsonModel model, CosmicReport report) {
        Map<String, UseCase> byId = new LinkedHashMap<>();
        for (UseCase uc : model.allUseCases()) byId.put(uc.id, uc);
        StringBuilder sb = new StringBuilder();
        sb.append(SUMMARY_HEADER).append('\n');
        for (AreaReport area : report.areas) {
            for (UseCaseReport uc : area.useCases) {
                if (!isMeasured(uc)) continue;                       // astratto / frammento / contenitore: nessuna misura, nessuna riga
                UseCase dto = byId.get(uc.id);
                String subsystem = dto == null || dto.subsystem == null ? "" : dto.subsystem;
                FunctionalUserResolver fur = new FunctionalUserResolver(FunctionalUserResolver.actorNamesOf(model, dto));
                Map<String, FunctionalProcess> fpById = new LinkedHashMap<>();
                if (dto != null) {
                    for (FunctionalProcess f : dto.functionalProcesses) fpById.put(f.fpId, f);
                }
                if (uc.functionalProcesses.isEmpty()) {
                    row(sb, uc.id, uc.name, "", "", "", "", "", "", "", "Nessun Functional Process misurato: verificare lo use case",
                            "", "", subsystem, area.label);
                    continue;
                }
                for (FunctionalProcessReport fp : uc.functionalProcesses) {
                    FunctionalProcess fpDto = fpById.get(fp.fpId);
                    String fu = fpDto == null ? "" : fur.processUser(fpDto);
                    boolean measured = fp.totalCfp > 0;
                    String warning = fp.warning == null ? "" : fp.warning;
                    if (!measured && warning.isEmpty()) warning = "Processo senza data movement: non misurato";
                    row(sb, uc.id, uc.name, fp.fpId, fp.fpName,
                            measured ? String.valueOf(fp.entryCount) : "", measured ? String.valueOf(fp.exitCount) : "",
                            measured ? String.valueOf(fp.readCount) : "", measured ? String.valueOf(fp.writeCount) : "",
                            measured ? String.valueOf(fp.totalCfp) : "",
                            warning, fp.triggeringEvent == null ? "" : fp.triggeringEvent, fu, subsystem, area.label);
                }
            }
        }
        return sb.toString();
    }

    /** Totali per area: solo use case e processi MISURATI (gli astratti, i frammenti e i contenitori non sono processi funzionali). */
    public static String areas(CosmicReport report) {
        StringBuilder sb = new StringBuilder();
        sb.append(AREA_HEADER).append('\n');
        int ucs = 0;
        int fps = 0;
        for (AreaReport a : report.areas) {
            int areaUcs = 0;
            int areaFps = 0;
            for (UseCaseReport u : a.useCases) {
                if (!isMeasured(u)) continue;
                int measuredFps = 0;
                for (FunctionalProcessReport f : u.functionalProcesses) if (f.totalCfp > 0) measuredFps++;
                if (measuredFps == 0) continue;
                areaUcs++;
                areaFps += measuredFps;
            }
            if (areaUcs == 0) continue;                              // area senza processi misurati: nessuna riga
            row(sb, a.id, a.name == null ? "" : a.name, a.subsystem == null ? "" : a.subsystem,
                    String.valueOf(areaUcs), String.valueOf(a.totalCfp), String.valueOf(areaFps));
            ucs += areaUcs;
            fps += areaFps;
        }
        row(sb, "TOTALE", "", "", String.valueOf(ucs), String.valueOf(report.totalCfp), String.valueOf(fps));
        return sb.toString();
    }

    /**
     * Tabella "Measurement" del professore: una riga per frase (FU, sotto-processo, DG, OOI, DM, CFP). Gli use case astratti e i frammenti non
     * hanno processi, quindi non producono righe; le frasi senza data movement restano (e' la ground truth: "No data movement").
     */
    public static String detail(CosmicJsonModel model) {
        CosmicCalculator calculator = new CosmicCalculator();
        StringBuilder sb = new StringBuilder();
        sb.append(DETAIL_HEADER).append('\n');
        for (UseCase uc : model.allUseCases()) {
            if (!uc.isMeasurable()) continue;
            FunctionalUserResolver fur = new FunctionalUserResolver(FunctionalUserResolver.actorNamesOf(model, uc));
            for (FunctionalProcess fp : uc.functionalProcesses) {
                int[] cfp = calculator.cfpPerSubProcess(fp);
                for (int i = 0; i < fp.subProcesses.size(); i++) {
                    SubProcess sp = fp.subProcesses.get(i);
                    String fu = sp.dataMovementType == null ? "" : fur.resolve(sp.functionalUser, null, FunctionalUserResolver.crossesBoundary(sp.dataMovementType));
                    row(sb, uc.id, uc.name, fp.fpId, String.valueOf(sp.step), sp.description,
                            fu == null ? "" : fu,
                            sp.dataGroup == null ? "" : sp.dataGroup,
                            sp.objectOfInterest == null ? "" : sp.objectOfInterest,
                            movementWord(sp.dataMovementType), String.valueOf(cfp[i]),
                            sp.inlinedFrom == null ? "" : sp.inlinedFrom,        // use case da cui il passo e' stato incorporato (caso A / ereditarieta')
                            noteOf(sp, cfp[i]));
                }
            }
        }
        return sb.toString();
    }

    /** Spiega perche' un data movement riconosciuto vale 0 CFP, o da dove viene un sotto-processo costruito dal programma. */
    static String noteOf(SubProcess sp, int cfp) {
        if (sp.unmeasured) return "Frase non misurata (risposta LLM mancante): da verificare";
        if (sp.description != null && sp.description.startsWith(CosmicMicroLoop.IMPLICIT_READ_PREFIX)) {
            return "Read implicita: i dati stampati/calcolati vengono dall'archivio";
        }
        if (sp.dataMovementType != null && !sp.dataMovementType.trim().isEmpty() && cfp == 0) {
            return "Duplicato: stesso tipo, data group e oggetto gia' contati nel processo (un messaggio conta una sola volta)";
        }
        return "";
    }

    static String movementWord(String dm) {
        if (dm == null || dm.trim().isEmpty()) return "No data movement";
        switch (dm.trim().toUpperCase()) {
            case "E": return "Entry";
            case "X": return "Exit";
            case "R": return "Read";
            case "W": return "Write";
            default: return dm;
        }
    }

    private static void row(StringBuilder sb, String... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) sb.append(';');
            sb.append(csv(cells[i]));
        }
        sb.append('\n');
    }

    static String csv(String s) {
        if (s == null) return "";
        if (s.indexOf(';') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }
}
