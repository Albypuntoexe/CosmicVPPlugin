package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.calculator.CosmicCalculator.AreaReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.CosmicReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.FunctionalProcessReport;
import com.cosmic.vpplugin.calculator.CosmicCalculator.UseCaseReport;
import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.model.CosmicJsonModel.FunctionalProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.SubProcess;
import com.cosmic.vpplugin.model.CosmicJsonModel.UseCase;

import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** La scheda Riepilogo: la misura in cinque numeri e tre grafici. Un clic porta alla riga della Struttura COSMIC. */
final class SummaryPanel {

    interface Go {
        void area(String areaId);
        void process(String ucId, String fpId);
        void type(String movement);
        void review();
    }

    /** Quanti processi mostra "Processi piu' grandi". */
    static final int BIGGEST = 15;

    private final Go go;
    private final CardLayout cards = new CardLayout();
    private final JPanel root = new JPanel(cards);
    private final Tile cfp = new Tile("sum.cfp"), processes = new Tile("sum.processes"), useCases = new Tile("sum.useCases"),
            review = new Tile("sum.review"), edited = new Tile("sum.edited");
    private final BarChart areas = new BarChart(), movements = new BarChart(), biggest = new BarChart();

    SummaryPanel(Go go) {
        this.go = go;
        JPanel tiles = new JPanel(new GridLayout(1, 5, 8, 0));
        for (Tile t : new Tile[]{cfp, processes, useCases, review, edited}) tiles.add(t);
        review.link(go::review);
        JPanel right = new JPanel(new BorderLayout(8, 8));
        right.add(titled("sum.movements", movements, false), BorderLayout.NORTH);
        right.add(titled("sum.biggest", biggest, true), BorderLayout.CENTER);
        JPanel charts = new JPanel(new GridLayout(1, 2, 10, 0));
        charts.add(titled("sum.areas", areas, true));
        charts.add(right);
        JPanel body = new JPanel(new BorderLayout(10, 10));
        body.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        body.add(tiles, BorderLayout.NORTH);
        body.add(charts, BorderLayout.CENTER);
        root.add(UiKit.emptyState(Msg.get("struct.empty"), Msg.get("sum.empty.text")), "empty");
        root.add(body, "body");
    }

    JComponent component() { return root; }

    void clear() { cards.show(root, "empty"); }

    void show(List<UseCase> all, CosmicReport report, int toReview) {
        Map<String, UseCase> byId = new LinkedHashMap<>();
        int corrected = 0;
        for (UseCase uc : all) {
            byId.put(uc.id, uc);
            for (FunctionalProcess fp : uc.functionalProcesses) for (SubProcess sp : fp.subProcesses) if (sp.manuallyEdited) corrected++;
        }
        if (byId.isEmpty()) {
            clear();
            return;
        }
        StructureRows counts = new StructureRows(byId, report, new StructureRows.Filter("", null, StructureRows.StateFilter.ALL), new HashSet<>(), false);
        List<BarChart.Bar> perArea = new ArrayList<>(), big = new ArrayList<>(), types = new ArrayList<>();
        List<Object[]> sized = new ArrayList<>();
        int measured = 0, inScope = 0, fps = 0;
        for (AreaReport a : report.areas) {
            if (a.totalCfp > 0) perArea.add(new BarChart.Bar(a.label, a.totalCfp, a.totalCfp + "",
                    Msg.get("sum.area.tip", a.label, a.totalCfp, percent(a.totalCfp, report.totalCfp), a.useCases.size()), null, () -> go.area(a.id)));
            for (UseCaseReport u : a.useCases) {
                if (u.measurable && !u.composite) {
                    inScope++;
                    if (u.totalCfp > 0) measured++;
                }
                for (FunctionalProcessReport f : u.functionalProcesses) {
                    if (f.totalCfp == 0) continue;
                    fps++;
                    sized.add(new Object[]{u, f});
                }
            }
        }
        perArea.sort((x, y) -> y.size - x.size);
        sized.sort((x, y) -> ((FunctionalProcessReport) y[1]).totalCfp - ((FunctionalProcessReport) x[1]).totalCfp);
        for (Object[] s : sized.subList(0, Math.min(BIGGEST, sized.size()))) {
            UseCaseReport u = (UseCaseReport) s[0];
            FunctionalProcessReport f = (FunctionalProcessReport) s[1];
            String name = f.fpName == null || f.fpName.isEmpty() ? u.name : f.fpName;
            big.add(new BarChart.Bar(name, f.totalCfp, f.totalCfp + "", "[" + u.id + "] " + name + ": " + f.totalCfp + " CFP", null, () -> go.process(u.id, f.fpId)));
        }
        String[] letters = {"E", "X", "R", "W"};
        int[] n = {counts.entries, counts.exits, counts.reads, counts.writes};
        int sum = n[0] + n[1] + n[2] + n[3];
        for (int i = 0; i < letters.length; i++) {
            String t = letters[i], word = Msg.get("struct.type." + t);
            types.add(new BarChart.Bar(word, n[i], n[i] + "  (" + percent(n[i], sum) + ")", Msg.get("sum.type.tip", word, n[i], percent(n[i], sum)), t, () -> go.type(t)));
        }
        cfp.set(String.valueOf(report.totalCfp));
        processes.set(String.valueOf(fps));
        useCases.set(measured == inScope ? String.valueOf(measured) : Msg.get("sum.of", measured, inScope));
        review.set(String.valueOf(toReview));
        edited.set(String.valueOf(corrected));
        areas.show(perArea);
        movements.show(types);
        biggest.show(big);
        cards.show(root, "body");
    }

    private static String percent(int part, int whole) { return whole == 0 ? "0%" : Math.round(part * 100.0 / whole) + "%"; }

    private static JComponent titled(String key, BarChart chart, boolean fills) {
        JLabel title = new JLabel(Msg.get(key));
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.add(title, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(chart, fills ? JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED : JScrollPane.VERTICAL_SCROLLBAR_NEVER,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createLineBorder(Theme.line()));
        if (fills) scroll.setPreferredSize(new Dimension(200, 120));
        p.add(scroll, BorderLayout.CENTER);
        return p;
    }

    /** Un numero con il suo nome. */
    private static final class Tile extends JPanel {
        private static final long serialVersionUID = 1L;
        private final JLabel number = new JLabel(" ");

        Tile(String key) {
            super(new BorderLayout(0, 0));
            setBackground(Theme.surface());
            setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.line()), BorderFactory.createEmptyBorder(8, 12, 8, 12)));
            number.setFont(number.getFont().deriveFont(Font.BOLD, number.getFont().getSize2D() * 1.9f));
            number.setForeground(Theme.text());
            JLabel name = UiKit.hint(Msg.get(key));
            setToolTipText(Msg.get(key + ".tip"));
            add(number, BorderLayout.CENTER);
            add(name, BorderLayout.SOUTH);
        }

        void set(String value) { number.setText(value); }

        void link(Runnable action) {
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) { action.run(); }
            });
        }
    }
}
