package com.cosmic.vpplugin.ui;

import com.cosmic.vpplugin.i18n.Msg;
import com.cosmic.vpplugin.service.RunClock;

/** Il tempo di un'analisi a parole. */
final class TimeText {

    private TimeText() { }

    /** "Tempo trascorso 5 min 2 s. Mancano circa 12 minuti." e, se una risposta tarda, da quanto la si aspetta. */
    static String line(RunClock.Reading t) {
        StringBuilder sb = new StringBuilder(Msg.get("time.elapsed", RunClock.text(t.elapsedMs)));
        sb.append(". ").append(t.remainingMs == RunClock.ONE_REQUEST ? Msg.get("time.oneRequest")
                : t.remainingMs < 0 ? Msg.get("time.unknown") : left(t.remainingMs, t.stepOnly)).append('.');
        if (t.waitingMs > 0) sb.append(' ').append(Msg.get("time.waiting", RunClock.text(t.waitingMs)));
        return sb.toString();
    }

    /** Una durata stimata: "circa 40 minuti". */
    static String about(long ms) {
        long minutes = RunClock.minutes(ms);
        if (minutes == 0) return Msg.get("time.about.less");
        if (minutes == 1) return Msg.get("time.about.one");
        return minutes < 60 ? Msg.get("time.about.minutes", minutes) : Msg.get("time.about.hours", minutes / 60, minutes % 60);
    }

    static String left(long ms, boolean stepOnly) {
        long minutes = RunClock.minutes(ms);
        String step = stepOnly ? ".step" : "";
        if (minutes == 0) return Msg.get("time.lastMinute" + step);
        if (minutes == 1) return Msg.get("time.oneMinute" + step);
        return minutes < 60 ? Msg.get("time.minutes" + step, minutes) : Msg.get("time.hours" + step, minutes / 60, minutes % 60);
    }
}
