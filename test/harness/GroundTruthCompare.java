import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * v8.0 - Confronto della misura del plugin con la misura esperta (ground truth, P-7.5.9).
 *
 * Il ground truth e' una cartella di file FPn.xlsx (uno per processo funzionale): foglio 1 i movimenti (FU, Sub-process, DG, OOI, DM, CFP,
 * con una riga TOTAL), foglio 2 il triggering event, foglio 3 il Functional User. I file NON riportano l'id dello use case: i FP del plugin
 * si abbinano a quelli esperti per somiglianza testuale del triggering event (con il nome del processo come seconda evidenza). Un
 * abbinamento con somiglianza bassa o quasi pari a quella della seconda scelta e' INCERTO: viene segnalato e non conta come abbinato
 * (mai indovinato).
 *
 * Il ground truth serve a VALUTARE le regole generali, non a tarare un caso singolo. Solo stdlib: l'xlsx e' letto come zip.
 *
 * uso: GroundTruthCompare &lt;cartella ground_truth&gt; &lt;plugin_dettaglio.csv&gt; [--abbinamenti]
 *      (il riepilogo per FP del plugin e' letto dal CSV omonimo senza "_dettaglio", per il triggering event)
 */
public final class GroundTruthCompare {

    /** Soglia minima di somiglianza e margine minimo sulla seconda scelta: sotto, l'abbinamento e' incerto. */
    static final double MIN_SCORE = 0.25;
    static final double MIN_MARGIN = 0.03;

    static final class Mv {
        final String type, dg, ooi;
        Mv(String type, String dg, String ooi) { this.type = type; this.dg = dg; this.ooi = ooi; }
    }

    static final class Fp {
        String id, name, trigger, firstStep = "";
        final StringBuilder text = new StringBuilder();
        int cfp;
        final List<Mv> mvs = new ArrayList<>();
        int count(String t) { int n = 0; for (Mv m : mvs) if (m.type.equals(t)) n++; return n; }
    }

    public static void main(String[] args) throws Exception {
        File gtDir = new File(args[0]);
        File detail = new File(args[1]);
        boolean showPairs = args.length > 2 && "--abbinamenti".equals(args[2]);
        List<Fp> gt = readGroundTruth(gtDir);
        List<Fp> pl = readPlugin(detail);

        int gtCfp = 0, plCfp = 0;
        for (Fp f : gt) gtCfp += f.cfp;
        for (Fp f : pl) plCfp += f.cfp;
        System.out.println("TOTALI: esperto " + gtCfp + " CFP / " + gt.size() + " FP; plugin " + plCfp + " CFP / " + pl.size()
                + " FP; scarto " + signed(plCfp - gtCfp) + " CFP (" + pct(plCfp - gtCfp, gtCfp) + ")");

        // ---- abbinamento: punteggi, poi assegnazione greedy per punteggio decrescente (1:1)
        double[][] s = new double[pl.size()][gt.size()];
        for (int i = 0; i < pl.size(); i++) for (int j = 0; j < gt.size(); j++) s[i][j] = score(pl.get(i), gt.get(j));
        List<int[]> cand = new ArrayList<>();
        for (int i = 0; i < pl.size(); i++) for (int j = 0; j < gt.size(); j++) cand.add(new int[]{i, j});
        cand.sort((a, b) -> Double.compare(s[b[0]][b[1]], s[a[0]][a[1]]));
        int[] plTo = new int[pl.size()]; Arrays.fill(plTo, -1);
        int[] gtTo = new int[gt.size()]; Arrays.fill(gtTo, -1);
        boolean[] uncertain = new boolean[pl.size()];
        for (int[] c : cand) {
            int i = c[0], j = c[1];
            if (plTo[i] >= 0 || gtTo[j] >= 0) continue;
            if (s[i][j] < MIN_SCORE) continue;
            plTo[i] = j; gtTo[j] = i;
        }
        // incerto: punteggio basso, oppure un altro FP esperto ancora libero o gia' preso compete quasi alla pari
        for (int i = 0; i < pl.size(); i++) {
            if (plTo[i] < 0) continue;
            double best = s[i][plTo[i]], second = 0;
            for (int j = 0; j < gt.size(); j++) if (j != plTo[i]) second = Math.max(second, s[i][j]);
            double secondByGt = 0;
            for (int k = 0; k < pl.size(); k++) if (k != i) secondByGt = Math.max(secondByGt, s[k][plTo[i]]);
            if (best - second < MIN_MARGIN || best - secondByGt < MIN_MARGIN) uncertain[i] = true;
        }

        List<String> uncertainLines = new ArrayList<>();
        int matched = 0;
        for (int i = 0; i < pl.size(); i++) {
            if (plTo[i] < 0) continue;
            if (uncertain[i]) {
                Fp p = pl.get(i), g = gt.get(plTo[i]);
                uncertainLines.add("  INCERTO " + p.id + " \"" + cut(p.name, 40) + "\" ~ " + g.id + " \"" + cut(g.trigger, 50) + "\" (" + fmt(s[i][plTo[i]]) + ")");
            } else matched++;
        }
        List<String> missing = new ArrayList<>(), extra = new ArrayList<>();
        for (int j = 0; j < gt.size(); j++) {
            if (gtTo[j] < 0) missing.add(gt.get(j).id + " (" + gt.get(j).cfp + " CFP) \"" + cut(gt.get(j).trigger, 60) + "\"");
        }
        for (int i = 0; i < pl.size(); i++) {
            if (plTo[i] < 0) extra.add(pl.get(i).id + " " + cut(pl.get(i).name, 40) + " (" + pl.get(i).cfp + " CFP)");
        }
        System.out.println("ABBINAMENTO (triggering event): abbinati " + matched + ", incerti " + uncertainLines.size() + ", esperti mancanti "
                + missing.size() + ", plugin in piu' " + extra.size());
        for (String u : uncertainLines) System.out.println(u);
        for (String m : missing) System.out.println("  MANCANTE " + m);
        for (String e : extra) System.out.println("  IN PIU'  " + e);

        // ---- differenza di CFP per FP (solo abbinamenti certi)
        int exact = 0, within1 = 0, sumAbs = 0, sumSigned = 0, n = 0;
        List<int[]> diffs = new ArrayList<>();
        for (int i = 0; i < pl.size(); i++) {
            if (plTo[i] < 0 || uncertain[i]) continue;
            int d = pl.get(i).cfp - gt.get(plTo[i]).cfp;
            n++; sumAbs += Math.abs(d); sumSigned += d;
            if (d == 0) exact++;
            if (Math.abs(d) <= 1) within1++;
            diffs.add(new int[]{i, d});
        }
        System.out.println("CFP PER FP (abbinati): identici " + exact + "/" + n + ", entro +-1 " + within1 + "/" + n + ", errore assoluto medio "
                + (n == 0 ? "-" : fmt((double) sumAbs / n)) + ", scarto netto " + signed(sumSigned));

        // ---- precision / recall dei movimenti per tipo (conteggio per FP abbinato) e per tipo+oggetto di interesse
        String[] types = {"E", "X", "R", "W"};
        int[] tp = new int[4], tpOoi = new int[4], np = new int[4], ng = new int[4];
        for (int i = 0; i < pl.size(); i++) {
            if (plTo[i] < 0 || uncertain[i]) continue;
            Fp p = pl.get(i), g = gt.get(plTo[i]);
            for (int t = 0; t < 4; t++) {
                int a = p.count(types[t]), b = g.count(types[t]);
                np[t] += a; ng[t] += b; tp[t] += Math.min(a, b);
                tpOoi[t] += ooiMatches(p, g, types[t]);
            }
        }
        System.out.println("MOVIMENTI (FP abbinati)   tipo: precision / recall      tipo+OOI: precision / recall");
        int sp = 0, sg = 0, st = 0, so = 0;
        for (int t = 0; t < 4; t++) {
            System.out.println("  " + types[t] + "  plugin " + pad(np[t]) + " esperto " + pad(ng[t]) + "   " + ratio(tp[t], np[t]) + " / " + ratio(tp[t], ng[t])
                    + "        " + ratio(tpOoi[t], np[t]) + " / " + ratio(tpOoi[t], ng[t]));
            sp += np[t]; sg += ng[t]; st += tp[t]; so += tpOoi[t];
        }
        System.out.println("  *  plugin " + pad(sp) + " esperto " + pad(sg) + "   " + ratio(st, sp) + " / " + ratio(st, sg)
                + "        " + ratio(so, sp) + " / " + ratio(so, sg));

        // ---- i 10 scostamenti maggiori
        diffs.sort((a, b) -> Integer.compare(Math.abs(b[1]), Math.abs(a[1])));
        System.out.println("10 SCOSTAMENTI MAGGIORI (plugin - esperto, E/X/R/W plugin | esperto)");
        for (int k = 0; k < Math.min(10, diffs.size()); k++) {
            Fp p = pl.get(diffs.get(k)[0]), g = gt.get(plTo[diffs.get(k)[0]]);
            if (diffs.get(k)[1] == 0) break;
            System.out.println("  " + signed(diffs.get(k)[1]) + "  " + p.id + " " + cut(p.name, 34) + " " + p.cfp + " vs " + g.id + " " + g.cfp
                    + "   " + exrw(p) + " | " + exrw(g));
        }
        if (showPairs) {
            System.out.println("ABBINAMENTI");
            for (int i = 0; i < pl.size(); i++) {
                Fp p = pl.get(i);
                String g = plTo[i] < 0 ? "-" : gt.get(plTo[i]).id + " " + gt.get(plTo[i]).cfp;
                System.out.println("  " + p.id + " " + cut(p.name, 36) + " " + p.cfp + " -> " + g + (uncertain[i] ? " (incerto)" : "")
                        + "  " + (plTo[i] < 0 ? "" : fmt(s[i][plTo[i]])));
            }
        }
    }

    // ------------------------------------------------------------------ somiglianza

    static final Set<String> STOP = new HashSet<>(Arrays.asList(
            "the", "a", "an", "of", "to", "in", "on", "for", "his", "her", "or", "and", "by", "with", "relating", "related", "user", "actor",
            "clicks", "click", "selects", "select", "presses", "press", "button", "link", "option", "sub", "is", "it", "its", "their", "from",
            "at", "interest", "which", "that", "this", "be", "has", "have", "operator", "manager", "hotel", "waiter", "system"));

    /**
     * Somiglianza: evidenza principale il triggering event (piu' il nome del processo contro il primo passo esperto); seconda evidenza, con
     * peso minore, il testo dei passi (l'esperto riporta i passi dello use case). La seconda serve solo a separare triggering event
     * identici (es. due FP avviati dallo stesso sub-option "Services").
     */
    static double score(Fp p, Fp g) {
        Set<String> a = tokens(p.trigger + " " + p.name);
        Set<String> b = tokens(g.trigger + " " + g.firstStep);
        double trig = Math.max(dice(tokens(p.trigger), tokens(g.trigger.isEmpty() ? g.firstStep : g.trigger)), 0.9 * dice(a, b));
        double steps = dice(tokens(p.text.toString()), tokens(g.text.toString()));
        return 0.7 * trig + 0.3 * steps;
    }

    static double dice(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        int inter = 0;
        for (String x : a) if (b.contains(x)) inter++;
        return 2.0 * inter / (a.size() + b.size());
    }

    static Set<String> tokens(String s) {
        Set<String> out = new HashSet<>();
        for (String t : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim().split(" ")) {
            if (t.length() < 2 || STOP.contains(t)) continue;
            out.add(stem(t));
        }
        return out;
    }

    static String stem(String t) {
        if (t.endsWith("ies") && t.length() > 4) return t.substring(0, t.length() - 3) + "y";
        if (t.endsWith("s") && !t.endsWith("ss") && t.length() > 3) return t.substring(0, t.length() - 1);
        return t;
    }

    /** Movimenti di un tipo che coincidono anche per oggetto di interesse (nome normalizzato), contati come multiinsieme. */
    static int ooiMatches(Fp p, Fp g, String type) {
        Map<String, Integer> bag = new HashMap<>();
        for (Mv m : g.mvs) if (m.type.equals(type)) bag.merge(normOoi(m.ooi), 1, Integer::sum);
        int hit = 0;
        for (Mv m : p.mvs) {
            if (!m.type.equals(type)) continue;
            String k = normOoi(m.ooi);
            Integer c = bag.get(k);
            if (c != null && c > 0) { hit++; bag.put(k, c - 1); }
        }
        return hit;
    }

    static String normOoi(String s) {
        String t = s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]+", " ")
                .replaceAll("\\b(file|files|archive|details|detail|data|list|record|records)\\b", " ").trim().replaceAll("\\s+", " ");
        StringBuilder b = new StringBuilder();
        for (String w : t.split(" ")) if (!w.isEmpty()) b.append(b.length() == 0 ? "" : " ").append(stem(w));
        return b.toString();
    }

    // ------------------------------------------------------------------ lettura del plugin

    static List<Fp> readPlugin(File detail) throws Exception {
        Map<String, Fp> byKey = new LinkedHashMap<>();
        List<String> lines = Files.readAllLines(detail.toPath(), StandardCharsets.UTF_8);
        for (int i = 1; i < lines.size(); i++) {
            List<String> c = splitCsv(lines.get(i));
            if (c.size() < 10) continue;
            String key = c.get(0) + "/" + c.get(2);
            Fp f = byKey.computeIfAbsent(key, k -> { Fp x = new Fp(); x.id = k; x.name = c.get(1); return x; });
            int cfp = c.get(9).trim().isEmpty() ? 0 : Integer.parseInt(c.get(9).trim());
            f.text.append(' ').append(c.get(4));
            String t = dmCode(c.get(8));
            if (cfp > 0 && t != null) { f.cfp += cfp; f.mvs.add(new Mv(t, c.get(6), c.get(7))); }
        }
        File summary = new File(detail.getParentFile(), detail.getName().replace("_dettaglio", ""));
        if (summary.isFile() && !summary.equals(detail)) {
            List<String> sl = Files.readAllLines(summary.toPath(), StandardCharsets.UTF_8);
            List<String> head = splitCsv(sl.get(0));
            int trig = head.indexOf("Triggering Event"), fpName = head.indexOf("FP Name");
            for (int i = 1; i < sl.size(); i++) {
                List<String> c = splitCsv(sl.get(i));
                Fp f = byKey.get(c.get(0) + "/" + c.get(2));
                if (f == null) continue;
                if (trig >= 0 && trig < c.size()) f.trigger = c.get(trig);
                if (fpName >= 0 && fpName < c.size() && !c.get(fpName).trim().isEmpty()) f.name = c.get(fpName);
            }
        }
        List<Fp> out = new ArrayList<>();
        for (Fp f : byKey.values()) {
            if (f.trigger == null) f.trigger = "";
            if (f.cfp > 0) out.add(f);                 // un FP a 0 CFP non e' un processo funzionale
        }
        return out;
    }

    static String dmCode(String dm) {
        String d = dm == null ? "" : dm.trim().toLowerCase(Locale.ROOT);
        if (d.startsWith("entry") || d.equals("e")) return "E";
        if (d.startsWith("exit") || d.equals("x")) return "X";
        if (d.startsWith("read") || d.equals("r")) return "R";
        if (d.startsWith("write") || d.equals("w")) return "W";
        return null;
    }

    static List<String> splitCsv(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean q = false;
        if (!line.isEmpty() && line.charAt(0) == '﻿') line = line.substring(1);
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (q) {
                if (ch == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; }
                else if (ch == '"') q = false;
                else cur.append(ch);
            } else if (ch == '"') q = true;
            else if (ch == ';') { out.add(cur.toString()); cur.setLength(0); }
            else cur.append(ch);
        }
        out.add(cur.toString());
        return out;
    }

    // ------------------------------------------------------------------ lettura del ground truth (xlsx come zip)

    static final Pattern FP_FILE = Pattern.compile("(?i)^FP(\\d+)\\.xlsx$");

    static List<Fp> readGroundTruth(File dir) throws Exception {
        List<File> files = new ArrayList<>();
        File[] all = dir.listFiles();
        if (all != null) for (File f : all) if (FP_FILE.matcher(f.getName()).matches()) files.add(f);
        files.sort((a, b) -> Integer.compare(num(a), num(b)));
        List<Fp> out = new ArrayList<>();
        for (File f : files) {
            try (ZipFile z = new ZipFile(f)) {
                List<String> shared = sharedStrings(z);
                List<String> sheets = sheetPaths(z);
                Fp fp = new Fp();
                fp.id = "FP" + num(f);
                List<Map<String, String>> s1 = rows(z, sheets.get(0), shared);
                Integer total = null;
                for (Map<String, String> r : s1) {
                    String b = r.getOrDefault("B", ""), e = r.getOrDefault("E", ""), cf = r.getOrDefault("F", "");
                    if (e.trim().equalsIgnoreCase("TOTAL") || b.trim().equalsIgnoreCase("TOTAL") || r.getOrDefault("A", "").trim().equalsIgnoreCase("TOTAL")) {
                        total = parseInt(cf);
                        continue;
                    }
                    if (fp.firstStep.isEmpty() && b.matches("(?s)^\\s*1\\s.*")) fp.firstStep = b.replaceFirst("^\\s*1\\s+", "");
                    fp.text.append(' ').append(b);
                    String t = dmCode(e);
                    Integer c = parseInt(cf);
                    if (t != null && c != null && c > 0) fp.mvs.add(new Mv(t, r.getOrDefault("C", ""), r.getOrDefault("D", "")));
                }
                fp.cfp = total != null ? total : fp.mvs.size();
                if (total != null && total != fp.mvs.size()) System.err.println("avviso: " + fp.id + " TOTAL " + total + " != movimenti " + fp.mvs.size());
                fp.trigger = sheets.size() > 1 ? firstText(rows(z, sheets.get(1), shared)) : "";
                fp.name = fp.trigger;
                out.add(fp);
            }
        }
        return out;
    }

    static String firstText(List<Map<String, String>> rows) {
        for (Map<String, String> r : rows) {
            String b = r.getOrDefault("B", "").trim();
            if (!b.isEmpty()) return b;
            String a = r.getOrDefault("A", "").trim();
            if (!a.isEmpty() && !a.toLowerCase(Locale.ROOT).startsWith("triggering")) return a;
        }
        return "";
    }

    static int num(File f) {
        Matcher m = FP_FILE.matcher(f.getName());
        return m.matches() ? Integer.parseInt(m.group(1)) : Integer.MAX_VALUE;
    }

    static Integer parseInt(String s) {
        try { return (int) Math.round(Double.parseDouble(s.trim())); } catch (Exception e) { return null; }
    }

    static String read(ZipFile z, String name) throws Exception {
        ZipEntry e = z.getEntry(name);
        if (e == null) return null;
        try (InputStream in = z.getInputStream(e)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) bo.write(buf, 0, r);
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static final Pattern SI = Pattern.compile("(?s)<si>(.*?)</si>");
    static final Pattern T = Pattern.compile("(?s)<t(?:\\s[^>]*)?>(.*?)</t>");

    static List<String> sharedStrings(ZipFile z) throws Exception {
        List<String> out = new ArrayList<>();
        String x = read(z, "xl/sharedStrings.xml");
        if (x == null) return out;
        Matcher m = SI.matcher(x);
        while (m.find()) {
            StringBuilder b = new StringBuilder();
            Matcher t = T.matcher(m.group(1));
            while (t.find()) b.append(t.group(1));
            out.add(unescape(b.toString()));
        }
        return out;
    }

    /** Percorsi dei fogli nell'ordine del workbook. */
    static List<String> sheetPaths(ZipFile z) throws Exception {
        String wb = read(z, "xl/workbook.xml"), rels = read(z, "xl/_rels/workbook.xml.rels");
        Map<String, String> target = new HashMap<>();
        Matcher r = Pattern.compile("<Relationship [^>]*?Id=\"([^\"]+)\"[^>]*?Target=\"([^\"]+)\"").matcher(rels);
        while (r.find()) target.put(r.group(1), r.group(2));
        Matcher r2 = Pattern.compile("<Relationship [^>]*?Target=\"([^\"]+)\"[^>]*?Id=\"([^\"]+)\"").matcher(rels);
        while (r2.find()) target.put(r2.group(2), r2.group(1));
        List<String> out = new ArrayList<>();
        Matcher s = Pattern.compile("<sheet [^>]*?r:id=\"([^\"]+)\"").matcher(wb);
        while (s.find()) {
            String t = target.get(s.group(1));
            if (t == null) continue;
            out.add(t.startsWith("/") ? t.substring(1) : "xl/" + t);
        }
        return out;
    }

    static final Pattern ROW = Pattern.compile("(?s)<row[^>]*>(.*?)</row>");
    static final Pattern CELL = Pattern.compile("(?s)<c r=\"([A-Z]+)\\d+\"([^>]*?)(?:/>|>(.*?)</c>)");
    static final Pattern V = Pattern.compile("(?s)<v>(.*?)</v>");

    static List<Map<String, String>> rows(ZipFile z, String path, List<String> shared) throws Exception {
        List<Map<String, String>> out = new ArrayList<>();
        String x = read(z, path);
        if (x == null) return out;
        Matcher rm = ROW.matcher(x);
        while (rm.find()) {
            Map<String, String> row = new HashMap<>();
            Matcher cm = CELL.matcher(rm.group(1));
            while (cm.find()) {
                String col = cm.group(1), attrs = cm.group(2), body = cm.group(3) == null ? "" : cm.group(3);
                String val;
                if (attrs.contains("t=\"s\"")) {
                    Matcher v = V.matcher(body);
                    val = v.find() ? shared.get(Integer.parseInt(v.group(1).trim())) : "";
                } else if (attrs.contains("t=\"inlineStr\"")) {
                    StringBuilder b = new StringBuilder();
                    Matcher t = T.matcher(body);
                    while (t.find()) b.append(t.group(1));
                    val = unescape(b.toString());
                } else {
                    Matcher v = V.matcher(body);
                    val = v.find() ? unescape(v.group(1)) : "";
                }
                row.put(col, val);
            }
            out.add(row);
        }
        return out;
    }

    static String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
    }

    // ------------------------------------------------------------------ formato

    static String exrw(Fp f) { return f.count("E") + "/" + f.count("X") + "/" + f.count("R") + "/" + f.count("W"); }
    static String signed(int d) { return (d > 0 ? "+" : "") + d; }
    static String pct(int d, int base) { return base == 0 ? "-" : String.format(Locale.ROOT, "%+.1f%%", 100.0 * d / base); }
    static String fmt(double d) { return String.format(Locale.ROOT, "%.2f", d); }
    static String ratio(int a, int b) { return b == 0 ? "  -  " : String.format(Locale.ROOT, "%.2f", (double) a / b); }
    static String pad(int n) { return String.format(Locale.ROOT, "%3d", n); }
    static String cut(String s, int n) { s = s == null ? "" : s.replaceAll("\\s+", " ").trim(); return s.length() <= n ? s : s.substring(0, n - 1) + "…"; }

}
