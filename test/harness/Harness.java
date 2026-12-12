import com.cosmic.vpplugin.document.DocxDocumentParser;
import com.cosmic.vpplugin.document.UseCaseChunk;
import com.cosmic.vpplugin.document.UseCaseChunker;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.service.CosmicMicroLoop;
import com.cosmic.vpplugin.service.FunctionalUserResolver;
import com.cosmic.vpplugin.service.UseCaseMeasurer;

import java.io.File;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Harness di regressione (prima/dopo) per la tesi: misura TUTTI gli use case di un documento reale con un LLM SIMULATO e deterministico che
 * riproduce gli errori tipici osservati nel run v7.1 (segmentazione eccessiva, Entry sui pulsanti, FU generici, data group = nome del
 * widget). Le differenze fra due build sono quindi dovute solo alle regole Java (guardie, normalizzazioni), non alla variabilita' dell'LLM.
 * Usa solo API presenti in entrambe le versioni.
 */
public class Harness {

    static final Pattern LINE = Pattern.compile("^(>>> )?([0-9]+(?:\\.[a-z0-9]+)*)\\t([^\\t]*)\\t(.*)$");
    static final Pattern QUOTED = Pattern.compile("[\"“”']([^\"“”']{2,40})[\"“”']");
    static final Pattern NOUN_AFTER = Pattern.compile(
            "(?i)\\b(?:searches(?: for)?|reads(?: from [a-z ]+? the)?|looks up|retrieves|checks(?: if| that| whether)?|stores|saves|records|"
                    + "updates|deletes|removes|inserts|creates|changes|shows|lists|displays|prints|enters|fills in|types|inserts|modifies|"
                    + "selects|specifies)\\s+(?:the\\s+|a\\s+|an\\s+|all\\s+(?:the\\s+)?)?([a-z]+(?:\\s+[a-z]+)?)");

    /** LLM simulato. */
    static String sloppyLlm(String system, String user) {
        if (system.contains("TRIGGERING EVENTS")) {
            // proponi come nuovo FP ogni passo dell'utente del MAIN che segue un passo di sistema (cio' che i vecchi esempi insegnavano)
            List<String> labels = new ArrayList<>();
            String prevActor = null;
            boolean first = true;
            for (String l : user.split("\n")) {
                Matcher m = LINE.matcher(l);
                if (!m.matches() || m.group(2).contains(".")) continue;
                String actor = m.group(3).trim();
                boolean sys = actor.equalsIgnoreCase("system") || m.group(4).toLowerCase(Locale.ROOT).startsWith("the system");
                if (first) {
                    labels.add(m.group(2));
                    first = false;
                } else if (!sys && prevActor != null && prevActor.equals("SYS") && !m.group(4).startsWith("Include")) {
                    labels.add(m.group(2));
                }
                prevActor = sys ? "SYS" : "USR";
            }
            StringBuilder sb = new StringBuilder("{\"processes\": [");
            for (int i = 0; i < labels.size(); i++) {
                sb.append(i == 0 ? "" : ", ").append("{\"triggeringStep\": \"").append(labels.get(i)).append("\", \"triggeringEvent\": \"x\"}");
            }
            return sb.append("]}").toString();
        }
        // micro-measure
        String actor = null;
        String target = null;
        for (String l : user.split("\n")) {
            Matcher m = LINE.matcher(l);
            if (m.matches() && m.group(1) != null) {
                actor = m.group(3).trim();
                target = m.group(4);
            }
        }
        if (target == null) {
            int t = user.indexOf("TARGET SENTENCE");
            target = t < 0 ? "" : user.substring(user.indexOf(':', t) + 1).split("\n")[0].trim();
        }
        String low = target.toLowerCase(Locale.ROOT);
        boolean sys = (actor != null && actor.equalsIgnoreCase("system")) || low.startsWith("the system") || low.startsWith("for each");
        if (low.startsWith("include")) return mv(null, null, null, null);
        if (sys) {
            if (low.matches(".*\\b(message|error)\\b.*")) return mv(null, "X", "Messages", "Message");
            if (low.matches(".*\\b(asks?|confirm)\\b.*")) return mv(null, null, null, null);
            if (low.matches(".*\\b(blank|empty|form|screen)\\b.*") && !low.matches(".*\\b(lists?|details)\\b.*")) return mv(null, null, null, null);
            String[] dg = noun(target);
            if (low.matches(".*\\b(stores?|saves?|records?|updates?|deletes?|removes?|inserts?|creates?|changes?)\\b.*")) return mv(null, "W", dg[0], dg[1]);
            if (low.matches(".*\\b(search\\w*|reads?|looks? up|retriev\\w*|checks?)\\b.*")) return mv(null, "R", dg[0], dg[1]);
            if (low.matches(".*\\b(shows?|lists?|displays?|prints?|returns?)\\b.*")) return mv("the user", "X", dg[0], dg[1]);
            return mv(null, null, null, null);
        }
        Matcher q = QUOTED.matcher(target);
        if (low.matches(".*\\b(clicks?|press\\w*|selects?|chooses?)\\b.*") && q.find()) {
            return mv("the user", "E", q.group(1) + " button", null);                 // errore tipico: data group = widget, FU generico
        }
        if (low.matches(".*\\b(enters?|fills?|types?|insert\\w*|modif\\w*|specif\\w*|selects?)\\b.*")) {
            String[] dg = noun(target);
            return mv("user", "E", dg[0], dg[1]);
        }
        return mv(null, null, null, null);
    }

    static String[] noun(String s) {
        Matcher m = NOUN_AFTER.matcher(s);
        String phrase = m.find() ? m.group(1) : "data";
        String dg = Character.toUpperCase(phrase.charAt(0)) + phrase.substring(1);
        String ooi = dg.split(" ")[0];
        return new String[]{dg, ooi};
    }

    static String mv(String fu, String t, String dg, String ooi) {
        return "{\"functionalUser\": " + q(fu) + ", \"dataMovementType\": " + q(t) + ", \"dataGroup\": " + q(dg) + ", \"objectOfInterest\": " + q(ooi) + "}";
    }

    static String q(String s) {
        return s == null ? "null" : "\"" + s.replace("\"", "\\\"") + "\"";
    }

    static final Pattern WIDGET = Pattern.compile("(?i)\\b(button|link|sub-?option|menu item|icon)\\b|^\\s*(continue|cancel|back|close|ok|save|confirm)\\s*$");
    static final Pattern CONTROL_STEP = Pattern.compile("(?i)\\b(clicks?|press\\w*|selects?|chooses?)\\b[^.]*[\"'“”](continue|cancel|back|close|ok|yes|no)[\"'“”]");

    public static void main(String[] args) throws Exception {
        String text = new DocxDocumentParser().extractText(new File(args[0]));
        UseCaseChunker.ChunkingResult cr = UseCaseChunker.chunk(text);
        UseCaseMeasurer.Hooks hooks = new UseCaseMeasurer.Hooks() {
            @Override public void onStage(UseCaseChunk c, String s) { }
            @Override public void onSentence(UseCaseChunk c, int i, int t, String s, String st) { }
            @Override public void onLog(UseCaseChunk c, String m) { }
            @Override public void checkCancelled() { }
        };
        UseCaseMeasurer measurer = new UseCaseMeasurer(cr.chunks, cr.sectionScenarios, Harness::sloppyLlm, part -> new String[]{part, part}, hooks, 1_000_000);
        int ucs = 0, measuredUc = 0, fps = 0, cfp = 0, genericFu = 0, nullFu = 0, widgetDg = 0, controlEntries = 0, fpNoEntry = 0, msgOnly = 0;
        Map<String, Integer> fpPerUc = new LinkedHashMap<>();
        PrintWriter detail = new PrintWriter(new File(args[1]), "UTF-8");
        for (UseCaseChunk c : cr.chunks) {
            ucs++;
            UseCaseMeasurer.Outcome o = measurer.measure(c.id);
            if (o.role != UseCaseMeasurer.Role.CONCRETE) continue;
            measuredUc++;
            FunctionalUserResolver fur = new FunctionalUserResolver(c.primaryActors);
            fpPerUc.put(c.id + " " + c.name, o.functionalProcesses.size());
            for (FunctionalProcess fp : o.functionalProcesses) {
                fur.normalize(fp);
                fps++;
                boolean entry = false, rw = false, onlyMsgX = true, anyX = false, msgCounted = false;
                detail.println(c.id + " | FP: " + fp.triggeringEvent);
                for (SubProcess sp : fp.subProcesses) {
                    String t = sp.dataMovementType;
                    detail.println("    " + sp.step + " [" + (t == null ? "-" : t) + "] FU=" + sp.functionalUser + " DG=" + sp.dataGroup
                            + " OOI=" + sp.objectOfInterest + " :: " + sp.description);
                    if (t == null) continue;
                    boolean msg = "Messages".equalsIgnoreCase(sp.dataGroup);
                    if (msg && "X".equals(t)) {
                        if (!msgCounted) cfp++;
                        msgCounted = true;
                    } else {
                        cfp++;
                    }
                    if ("E".equals(t)) entry = true;
                    if ("R".equals(t) || "W".equals(t)) rw = true;
                    if ("X".equals(t)) { anyX = true; if (!msg) onlyMsgX = false; }
                    if ("E".equals(t) || "X".equals(t)) {
                        String fu = sp.functionalUser;
                        if (fu == null || fu.trim().isEmpty()) nullFu++;
                        else if (fu.trim().toLowerCase(Locale.ROOT).matches("(the )?(user|actor)s?")) genericFu++;
                    }
                    if ((sp.dataGroup != null && WIDGET.matcher(sp.dataGroup).find())
                            || (sp.objectOfInterest != null && WIDGET.matcher(sp.objectOfInterest).find())) widgetDg++;
                    if ("E".equals(t) && sp.description != null && CONTROL_STEP.matcher(sp.description).find()) controlEntries++;
                }
                if (!entry) fpNoEntry++;
                if (entry && !rw && anyX && onlyMsgX) msgOnly++;
            }
        }
        detail.close();
        System.out.println("use case nel documento        : " + ucs);
        System.out.println("use case misurati (concreti)  : " + measuredUc);
        System.out.println("processi funzionali (FP)      : " + fps);
        System.out.println("CFP totali                    : " + cfp);
        System.out.println("FP senza Entry                : " + fpNoEntry);
        System.out.println("FP spuri E+X(Messages)        : " + msgOnly);
        System.out.println("Entry su pulsanti di controllo: " + controlEntries);
        System.out.println("E/X con FU generico           : " + genericFu);
        System.out.println("E/X senza FU                  : " + nullFu);
        System.out.println("DG/OOI = nome di widget       : " + widgetDg);
        int multi = 0;
        for (Map.Entry<String, Integer> e : fpPerUc.entrySet()) if (e.getValue() > 1) multi++;
        System.out.println("use case con >1 FP            : " + multi);
        for (Map.Entry<String, Integer> e : fpPerUc.entrySet()) if (e.getValue() > 1) System.out.println("    " + e.getValue() + " FP  " + e.getKey());
        StringBuilder ed = new StringBuilder();
        for (String[] e : cr.actors.edges()) ed.append(" ").append(e[0]).append("->").append(e[1]);
        System.out.println("attori del catalogo           : " + cr.actors.names());
        System.out.println("generalizzazioni (figlio->padre):" + ed);
    }
}
