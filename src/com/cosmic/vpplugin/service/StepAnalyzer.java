package com.cosmic.vpplugin.service;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v7.2 - Analisi LESSICALE e DETERMINISTICA di una singola frase di scenario (nessuna chiamata LLM, nessuna dipendenza da VP).
 *
 * <h3>Perche' esiste</h3>
 * Fino alla v7.1 la decisione "questo click e' un Entry?" era affidata a due soli meccanismi: la regola 8 del prompt (che un modello da
 * 20B applica in modo instabile) e, soprattutto, {@code CosmicMicroLoop.repairMissingEntry}, che a posteriori trasformava in
 * {@code Entry = 1} il primo passo di un attore di un processo privo di Entry. Il risultato erano falsi processi funzionali da 2 CFP
 * ("The user clicks 'Add guest'" -&gt; Entry, "il sistema mostra la form" -&gt; Exit). Qui le regole di {@code prompt.py} (CosMet) sono
 * codificate in Java, cosi' che:
 * <ul>
 *   <li>il prompt riceve un SUGGERIMENTO calcolato dal programma (all'LLM resta da scegliere i nomi del data group e dell'oggetto);</li>
 *   <li>la risposta dell'LLM e' VERIFICATA: una risposta in contraddizione con la regola viene corretta o richiesta di nuovo, mai
 *       "aggiustata" inventando data movement;</li>
 *   <li>la segmentazione in processi funzionali sa quando un risultato e' stato davvero consegnato all'utente.</li>
 * </ul>
 *
 * <h3>Le regole (da prompt.py)</h3>
 * <ol>
 *   <li>Una form VUOTA (campi da compilare, filtri, liste statiche, "blank formatted screen") non ha data movement: e' la ricezione
 *       successiva dei dati a essere l'Entry (esempio "Add a Professor's details").</li>
 *   <li>Un click su una voce di menu, un link o un pulsante che si limita ad APRIRE una schermata/form non ha data movement.</li>
 *   <li>Un click che identifica QUALE elemento ("relating to the Professor of his interest", "for the given reservation ID") e' un
 *       Entry: porta l'identificativo (esempio "Delete a Professor's details").</li>
 *   <li>Un click che chiede al sistema di recuperare e mostrare dati senza nessuna form intermedia ("presses the 'view ships' link to
 *       list all the ships") e' un Entry di richiesta.</li>
 *   <li>Un pulsante di invio (Save, Search, Confirm...) premuto DOPO che l'utente ha inserito i dati non porta dati nuovi: nessun
 *       data movement ("The Registrar presses 'Save'").</li>
 *   <li>Una richiesta di conferma al sistema, la validazione dei formati e i passi di controllo del flusso non hanno data movement.</li>
 * </ol>
 * Le espressioni regolari sono in inglese (la lingua dei documenti dei requisiti e di {@code prompt.py}); quando nessuna regola calza il
 * risultato e' {@link UserStep#OTHER}: nulla viene corretto.
 */
public final class StepAnalyzer {

    private StepAnalyzer() { }

    /** Natura di un passo ESEGUITO DA UN ATTORE (non dal sistema). */
    public enum UserStep {
        /** L'utente fornisce valori (compila, inserisce, modifica, sceglie dati): Entry. */
        DATA_ENTRY,
        /** Click che apre solo una schermata/form/menu: nessun data movement. */
        CLICK_OPENS,
        /** Click che identifica l'elemento su cui lavorare ("relating to ...", "for the given ..."): Entry con l'identificativo. */
        CLICK_IDENTIFIES,
        /** Click che chiede al sistema di recuperare/elaborare, senza form intermedia ne' dati successivi: Entry di richiesta. */
        CLICK_REQUESTS,
        /** Conferma, chiusura, annullamento, scorrimento, pulsante di invio dopo i dati gia' inseriti: nessun data movement. */
        CONTROL,
        /** Non riconosciuto: nessuna correzione. */
        OTHER;

        /** true se la regola prevede un Entry per questo tipo di passo. */
        public boolean expectsEntry() {
            return this == DATA_ENTRY || this == CLICK_IDENTIFIES || this == CLICK_REQUESTS;
        }

        /** true se la regola esclude l'Entry per questo tipo di passo. */
        public boolean forbidsEntry() {
            return this == CLICK_OPENS || this == CONTROL;
        }
    }

    // ======================================================================
    // Normalizzazione e riconoscimento dell'esecutore
    // ======================================================================

    /** Testo minuscolo, virgolette tipografiche ridotte a ASCII, spazi singoli. */
    static String norm(String text) {
        if (text == null) return "";
        String t = text.replace('‘', '\'').replace('’', '\'').replace('“', '"').replace('”', '"')
                .replace(' ', ' ');
        return t.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    }

    /** "System timer", "system clock": utenti funzionali NON umani (esempio 7 del prompt, UC-PRE-03.0), non il sistema che si sta misurando. */
    private static final Pattern NON_HUMAN_USER = Pattern.compile("^(?:the\\s+)?system\\s+(?:timer|clock|scheduler|cron|daemon|process)\\b");

    /** true se il passo e' eseguito dal sistema (colonna attore "System" oppure frase che inizia con "The system"), non da un utente non umano. */
    public static boolean isSystemStep(String actorCell, String text) {
        if (actorCell != null && !actorCell.trim().isEmpty()) {
            String a = norm(actorCell);
            // un'altra colonna attore valorizzata (anche piu' attori, o "System timer") => passo di un attore
            return a.equals("system") || a.equals("the system");
        }
        String t = norm(text);
        if (NON_HUMAN_USER.matcher(t).find()) return false;
        return t.startsWith("the system") || t.startsWith("system ") || t.startsWith("c-reg ");
    }

    /** "The system requests / sends ... <destinatario>": il sistema manda qualcosa a qualcuno (P-10.1.13). */
    private static final Pattern SYSTEM_SENDS = Pattern.compile(
            "^(?:the\\s+)?system\\s+(?:requests|asks|sends|notifies|commands|instructs|signals|transmits|forwards)\\b(.*)$");

    /**
     * v10.1.2 (P-10.1.13) - Passo del sistema verso un attore: la frase ha per soggetto il sistema e un verbo con cui manda qualcosa a qualcuno, e
     * la colonna attore della riga nomina un attore diverso dal sistema che la frase nomina dopo il verbo ("Switch device | The system requests
     * the Switch device to process the 'Remove line' command."). E' la forma dell'esempio "Activate sensor" di [Prompt] (prompt.py, righe 511-512:
     * "Sensor | The system requests the Sensor to process the "activate" command." -> FU (Sensor) ... Exit). Restituisce l'attore della colonna
     * (il destinatario), altrimenti null. Serve solo al suggerimento: l'LLM decide.
     */
    public static String systemSendsTo(String actorCell, String text) {
        if (actorCell == null || actorCell.trim().isEmpty()) return null;
        String a = norm(actorCell);
        if (a.equals("system") || a.equals("the system")) return null;
        String t = norm(text);
        if (NON_HUMAN_USER.matcher(t).find()) return null;
        Matcher m = SYSTEM_SENDS.matcher(t);
        if (!m.matches()) return null;
        String bare = a.replaceFirst("^the\\s+", "");
        return Pattern.compile("\\b" + Pattern.quote(bare) + "\\b").matcher(m.group(1)).find() ? actorCell.trim() : null;
    }

    /** "requests the ML Engine to process ...", "requests the Messanger component to notify ...": gruppo 1 = il componente. */
    private static final Pattern REQUESTS_COMPONENT = Pattern.compile("(?i)\\b(?:requests|commands|instructs)\\s+(?:the\\s+)?((?:[\\w'-]+\\s+){0,3}?[\\w'-]+?)"
            + "(?:\\s+(?:component|device|system|module))?\\s+to\\s+[a-z]+");
    private static final String SYSTEM_SUBJECT = "(?i)^(?:(?:in\\s+step|if|when|then)\\b[^.]*,\\s*)?(?:the\\s+)?system\\s+";
    private static final Pattern SYSTEM_ACTS = Pattern.compile(SYSTEM_SUBJECT);
    private static final Pattern OPENS_WITH_REQUEST = Pattern.compile(SYSTEM_SUBJECT + "(?:requests|commands|instructs)\\b");

    /**
     * Il componente esterno a cui il sistema chiede qualcosa, o null (P-10.1.68). E' il functional user che riceve l'Exit: [CosMet] par. 3.1, p. 7
     * ("Exit (from the system towards the external components)"), [MM] Part 1, RULE 7 e 17 a).
     */
    public static String requestedComponent(String text) {
        if (text == null || NON_HUMAN_USER.matcher(norm(text)).find() || !SYSTEM_ACTS.matcher(text.trim()).find()) return null;
        Matcher m = REQUESTS_COMPONENT.matcher(text);
        if (!m.find()) return null;
        String name = FunctionalUserResolver.clean(m.group(1));
        return name == null || FunctionalUserResolver.isGeneric(name) || FunctionalUserResolver.isSystem(name) ? null : name;
    }

    /**
     * Il componente che risponde al sistema ("The ML Engine replies with the analysis."), fra quelli a cui il processo ha chiesto qualcosa, o null.
     * E' l'altro verso della stessa regola: "Entry (from the external components to the system)".
     */
    static String replyingComponent(String text, java.util.Collection<String> requested) {
        if (text == null) return null;
        for (String c : requested) {
            if (Pattern.compile("(?i)^(?:the\\s+)?" + Pattern.quote(c) + "(?:\\s+(?:component|device|system|module))?\\s+(?:replies|responds|answers|returns|sends|provides|transmits)\\b")
                    .matcher(text.trim()).find()) return c;
        }
        return null;
    }

    /** true se la richiesta a un componente esterno e' l'azione della frase, non la seconda di una frase composta. */
    static boolean opensWithRequest(String text) {
        return text != null && OPENS_WITH_REQUEST.matcher(text.trim()).find();
    }

    // ======================================================================
    // Passi dell'utente
    // ======================================================================

    private static final Pattern DATA_VERB = Pattern.compile(
            "\\b(?:fills?\\s+in|fill\\s+in|enters?|types?|inserts?|modif(?:y|ies)|specif(?:y|ies)|supplies|provides|uploads?|edits?|"
                    + "updates?|sets?|changes?\\s+the\\s+(?:fields?|values?)|writes?)\\b");
    private static final Pattern SELECT_VERB = Pattern.compile("\\b(?:selects?|chooses?|picks?)\\b");
    private static final Pattern CLICK_VERB = Pattern.compile("\\b(?:clicks?|presses|press|taps?|selects?|chooses?|opens?)\\b");
    /** Elemento di interfaccia: parola chiave oppure etichetta tra virgolette. L'apice singolo conta solo se non e' un apostrofo. */
    private static final Pattern UI_TARGET = Pattern.compile(
            "\\b(?:button|link|sub-?option|option|menu|tab|icon|key|item)\\b|\"[^\"]{2,60}\"|(?<![\\w])'[^']{2,60}'(?![\\w])");
    private static final Pattern COMPLEMENT = Pattern.compile(
            "\\b(?:relating\\s+to|related\\s+to|regarding|concerning|referring\\s+to|for\\s+the\\s+(?:given|current|chosen|selected|specified)"
                    + "|on\\s+the\\s+(?:chosen|selected|given)|of\\s+(?:his|her|their)\\b.{0,12}\\binterest|of\\s+interest"
                    + "|for\\s+(?:a|an|the)\\s+\\w+(?:\\s+\\w+)?\\s+(?:id|code)\\b)");
    private static final Pattern SUBMIT_LABEL = Pattern.compile(
            "\\b(?:clicks?|presses|press|taps?|selects?)\\s+(?:on\\s+)?(?:the\\s+)?[\"']?\\s*(?:save|search(?:\\s+\\w+)?|confirm|submit|send|"
                    + "execute(?:\\s+\\w+)?|apply|continue|proceed|ok)\\b");
    private static final Pattern OPEN_LABEL = Pattern.compile("[\"']\\s*(?:new|add|insert|create|edit|modify)\\b|\\b(?:new|add|insert|create)\\s+\\w+\\s+(?:button|option|link)");
    /** Voci di navigazione pura: sotto-opzione, menu, link, scheda. Un click su di esse apre una schermata. */
    private static final Pattern NAVIGATION_TARGET = Pattern.compile("\\b(?:sub-?options?|menu|links?|tabs?)\\b");
    private static final Pattern CONTROL_VERB = Pattern.compile(
            "\\b(?:confirms?|does\\s+not\\s+confirm|doesn't\\s+confirm|cancels?|closes?|undo(?:es)?|browses?|scrolls?|abandons?|aborts?|"
                    + "dismisses?|declines?)\\b|\\bexecutes?\\s+the\\s+search\\b|\\b(?:chooses?|selects?)\\s+['\"]?(?:yes|no)\\b"
                    + "|^the\\s+flow\\s+of\\s+events");
    /**
     * v7.3 - Pulsanti di puro CONTROLLO del flusso ("clicks the 'Continue' button", "presses Back", "clicks OK"): non trasportano dati del
     * dominio in nessun flusso (principale o alternativo). Nel CSV della v7.1 "The hotel manager clicks the 'Continue' button" (UC-GES-01.3,
     * flusso alternativo) era un Entry con OOI vuoto perche' nei flussi alternativi solo i verbi di CONTROL_VERB erano riconosciuti.
     */
    private static final Pattern CONTROL_BUTTON = Pattern.compile(
            "\\b(?:clicks?|presses|press|taps?|selects?|chooses?|hits?|pushes)\\s+(?:on\\s+)?(?:the\\s+)?[\"']?\\s*"
                    + "(?:continue|back|go\\s+back|close|cancel|ok|okay|yes|no|done|exit|return|abort|dismiss)\\s*[\"']?"
                    + "(?:\\s+(?:button|link|key|icon|option))?(?:\\s*[.,;]|\\s+(?:to|and|again)\\b|\\s*$)");
    private static final Pattern CLAUSE_SPLIT = Pattern.compile("\\band\\b|\\bthen\\b|[,;:]");

    /**
     * true se almeno una clausola della frase e' un inserimento di DATI da parte dell'utente: un verbo di compilazione
     * ("fills in", "enters", "modifies"...) oppure "selects/chooses" seguito da valori (non da un elemento di interfaccia).
     */
    public static boolean isDataEntry(String text) {
        String t = norm(text);
        if (t.isEmpty()) return false;
        for (String clause : CLAUSE_SPLIT.split(t)) {
            if (DATA_VERB.matcher(clause).find()) {
                // "clicks the 'Edit room details' button" non e' un inserimento: il verbo e' parte dell'etichetta
                String withoutQuoted = clause.replaceAll("\"[^\"]*\"|(?<![\\w])'[^']*'(?![\\w])", " ");
                if (DATA_VERB.matcher(withoutQuoted).find()) return true;
                continue;
            }
            if (SELECT_VERB.matcher(clause).find() && !UI_TARGET.matcher(clause).find()) return true;
        }
        return false;
    }

    /** true se la frase e' un click/pressione su un elemento di interfaccia (e non un inserimento di dati). */
    public static boolean isClickOnly(String text) {
        String t = norm(text);
        if (t.isEmpty() || isDataEntry(t)) return false;
        return CLICK_VERB.matcher(t).find() && UI_TARGET.matcher(t).find();
    }

    /** true se il click specifica l'elemento su cui lavorare ("relating to the room of his (or her) interest", "for the given reservation ID"). */
    public static boolean hasItemComplement(String text) {
        return COMPLEMENT.matcher(norm(text)).find();
    }

    private static boolean isSubmitClick(String t) {
        return SUBMIT_LABEL.matcher(t).find();
    }

    /** true se la frase ha solo valore di controllo del flusso (conferma, chiusura, annullamento, scorrimento dei risultati...). */
    public static boolean isControl(String text) {
        String t = norm(text);
        return !t.isEmpty() && !isDataEntry(t) && (CONTROL_VERB.matcher(t).find() || CONTROL_BUTTON.matcher(t).find());
    }

    /** v7.3 - true se il passo preme un pulsante di puro controllo (Cancel, Continue, Back, Close, OK, Yes/No...). */
    public static boolean isControlButton(String text) {
        String t = norm(text);
        return !t.isEmpty() && CONTROL_BUTTON.matcher(t).find() && !hasItemComplement(t);
    }

    /**
     * v7.3 - true se il passo SCEGLIE un elemento (da un elenco): "selects a new room code", "presses 'Reservation' relating to the
     * reservation of his interest". Non e' una selezione un passo in cui l'utente DIGITA nuovi valori (fills in, enters, modifies...).
     */
    public static boolean isSelection(String text) {
        String t = norm(text);
        if (t.isEmpty()) return false;
        String unquoted = t.replaceAll("\"[^\"]*\"|(?<![\\w])'[^']*'(?![\\w])", " ");
        if (DATA_VERB.matcher(unquoted).find()) return false;
        return SELECT_VERB.matcher(unquoted).find() || (isClickOnly(t) && hasItemComplement(t));
    }

    /**
     * true se il passo e' SOLO di controllo del flusso. A differenza di {@link #isControl}, un click che identifica l'elemento su cui lavorare
     * ("presses 'Reservation' relating to the reservation of his interest and confirms") NON e' di solo controllo: porta l'identificativo.
     */
    public static boolean isControlStep(String text) {
        String t = norm(text);
        if (!isControl(t)) return false;
        return !(isClickOnly(t) && hasItemComplement(t));
    }

    /**
     * true se nel passo l'utente si limita a confermare, annullare, chiudere, scorrere o consultare, e il sistema non compare: nessun
     * movimento di nessun tipo (P-10.1.22; [CosMet] Fig. 12: "The Hotel Manager browses the results. No data movement."). Una frase che
     * nomina anche il sistema puo' descrivere un'azione sua, e resta all'LLM.
     */
    public static boolean isOnlyControl(String text) {
        return isControlStep(text) && !norm(text).contains("system");
    }

    /**
     * true se la frase comincia con chi agisce, ed e' uno degli attori dati o un utente generico ("The Hotel Manager browses ...", "The user ...").
     * Serve quando la colonna dell'attore dice "System" e la frase la smentisce (P-10.1.22; Albergate, Search for customers e Search for services).
     */
    public static boolean hasActorSubject(String text, java.util.Collection<String> actors) {
        String t = norm(text).replaceFirst("^the ", "");
        if (t.matches("(?:user|actor)\\b.*")) return true;
        for (String cell : actors) {
            for (String a : cell.split("[,;/]|\\bor\\b")) {
                String n = norm(a).replaceFirst("^the ", "");
                if (!n.isEmpty() && !n.equals("system") && t.startsWith(n + " ")) return true;
            }
        }
        return false;
    }

    /**
     * Classifica un passo ESEGUITO DA UN ATTORE.
     *
     * <p>{@link UserStep#CLICK_OPENS} e {@link UserStep#CONTROL} ESCLUDONO l'Entry (la guardia Java corregge una risposta LLM con Entry),
     * quindi sono restituiti SOLO con un'evidenza positiva; in assenza di evidenza il risultato e' {@link UserStep#OTHER} e la
     * decisione resta all'LLM.</p>
     *
     * @param text                         la frase
     * @param earlierEntryInProcess        true se, nello stesso processo, un passo precedente dell'utente ha gia' inserito dati
     * @param nextSystemDeliversStoredData true se i passi di sistema che seguono il click (fino al passo successivo di un attore)
     *                                     recuperano o mostrano dati archiviati (search/read/list/display: non una form vuota)
     * @param opensForm                    true se il passo di sistema che segue il click mostra una form VUOTA oppure se, prima che il
     *                                     sistema consegni un risultato, l'utente inserisce dati (la regola 8 del prompt)
     */
    public static UserStep classify(String text, boolean earlierEntryInProcess, boolean nextSystemDeliversStoredData, boolean opensForm) {
        String t = norm(text);
        if (t.isEmpty()) return UserStep.OTHER;
        if (isDataEntry(t)) return UserStep.DATA_ENTRY;
        boolean click = isClickOnly(t);
        if (click && hasItemComplement(t)) return UserStep.CLICK_IDENTIFIES;      // "Cancel ... for the given reservation ID": non e' un annullamento
        if (isControl(t)) return UserStep.CONTROL;
        if (!click) return UserStep.OTHER;
        if (isSubmitClick(t)) return earlierEntryInProcess ? UserStep.CONTROL : UserStep.CLICK_REQUESTS;
        if (nextSystemDeliversStoredData) return OPEN_LABEL.matcher(t).find() ? UserStep.OTHER : UserStep.CLICK_REQUESTS;
        if (opensForm || OPEN_LABEL.matcher(t).find() || NAVIGATION_TARGET.matcher(t).find()) return UserStep.CLICK_OPENS;
        return UserStep.OTHER;
    }

    /** Compatibilita': come {@link #classify(String, boolean, boolean, boolean)} senza l'evidenza "apre una form". */
    public static UserStep classify(String text, boolean earlierEntryInProcess, boolean nextSystemDeliversStoredData) {
        return classify(text, earlierEntryInProcess, nextSystemDeliversStoredData, false);
    }

    // ======================================================================
    // Passi del sistema
    // ======================================================================

    private static final Pattern DELIVER_VERB = Pattern.compile("\\b(?:lists?|displays?|shows?|prints?|presents?|sends?|returns?)\\b");
    private static final Pattern STORE_VERB = Pattern.compile(
            "\\b(?:stores?|saves?|records?|creates?|inserts?|updates?|deletes?|removes?|changes?|writes?|replaces?)\\b");
    private static final Pattern READ_VERB = Pattern.compile(
            "\\b(?:searches?|reads?|retrieves?|looks?\\s+up|looks?\\s+for|finds?|fetches?|loads?|queries)\\b");
    private static final Pattern BLANK_CUE = Pattern.compile(
            "\\b(?:blank|empty|editable|formatted|fields?|search\\s+form|to\\s+search|to\\s+insert|to\\s+enter|for\\s+entry|to\\s+specify|to\\s+fill|filters?|drop-?\\s?down)\\b");
    /** Segnali che la form mostra dati letti dall'archivio (quindi e' un Exit e non una form vuota). */
    private static final Pattern STORED_DATA_CUE = Pattern.compile(
            "\\b(?:existing|current(?:ly)?|stored|retrieved|saved|previous(?:ly)?|already|results?|list\\s+of|details\\s+of|pre-?filled|pre-?populated)\\b");
    private static final Pattern FORMAT_CUE = Pattern.compile(
            "\\b(?:format|length|range|mandatory|required|valid(?:ity)?|correct(?:ness)?|well-?formed|syntax|filled|complete(?:ness)?|"
                    + "empty|numeric|digits?|characters?|consistent|consistency)\\b");
    private static final Pattern FORM_NOUN = Pattern.compile("\\b(?:form|screen|page|window|dialog|mask|drop-?\\s?down\\s+lists?)\\b");
    private static final Pattern ASKS_CONFIRM = Pattern.compile(
            "\\b(?:asks?|asking|requests?|requesting|prompts?)\\b.{0,60}\\bconfirm|\\bconfirmation\\s+request\\b|\\bconfirm(?:ation)?\\s+dialog\\b");
    private static final Pattern VALIDATION = Pattern.compile(
            "\\b(?:validates?|verif(?:y|ies)|checks?)\\b");
    private static final Pattern STORAGE_LOOKUP = Pattern.compile(
            "\\b(?:already\\s+exists?|persistent\\s+storage|in\\s+the\\s+\\w+\\s+file|in\\s+the\\s+database|is\\s+(?:already\\s+)?(?:occupied|available|booked)|"
                    + "exists?\\s+in)\\b");
    /** Verifiche che riguardano l'archivio (unicita', disponibilita', sovrapposizione...): sono Read, non validazioni di formato. */
    private static final Pattern STORAGE_CUE = Pattern.compile(
            "\\b(?:exists?|exist|unique(?:ness)?|duplicat\\w*|available|availability|free|vacant|occupied|booked|overlap\\w*|conflicts?|"
                    + "database|storage|file|table|registered|present\\s+in)\\b");
    private static final Pattern PRINT_CALC = Pattern.compile(
            "\\b(?:prints?|calculates?|computes?|totals?)\\b|\\b(?:displays?|shows?|lists?|generates?)\\s+the\\s+(?:total\\s+)?"
                    + "(?:bill|invoice|receipt|statement)\\b");

    /**
     * true se il passo di sistema mostra una form/schermata SENZA dati archiviati: form vuota, campi da compilare, filtri, liste statiche.
     * Una frase che e' mista ("lists the reservation details and shows a blank screen") NON e' una form vuota: va divisa dallo Split e,
     * se non lo e', decide l'LLM (che vede il dato mostrato).
     */
    public static boolean isBlankForm(String text) {
        String t = norm(text);
        if (t.isEmpty() || !FORM_NOUN.matcher(t).find() || !BLANK_CUE.matcher(t).find()) return false;
        if (STORED_DATA_CUE.matcher(t).find()) return false;       // "form con i dati correnti del cliente": non e' vuota
        // "drop-down lists" e "to search/insert/enter ..." sono sostantivi/scopi della form, non azioni del sistema
        t = t.replaceAll("drop-?\\s?down\\s+lists?", "dropdown")
                .replaceAll("\\bto\\s+(?:search|insert|enter|specify|fill\\s+in|fill)\\b", " ");
        int deliver = 0;
        Matcher m = DELIVER_VERB.matcher(t);
        while (m.find()) deliver++;
        if (deliver != 1) return false;                         // 0 = non e' una visualizzazione; 2+ = frase mista
        return !READ_VERB.matcher(t).find() && !STORE_VERB.matcher(t).find();
    }

    /** true se il sistema chiede conferma all'utente ("asks the user to confirm"): nessun data movement. */
    public static boolean asksConfirmation(String text) {
        return ASKS_CONFIRM.matcher(norm(text)).find();
    }

    /**
     * true se il sistema SOLO verifica/convalida dati gia' inseriti (formato, lunghezza, intervalli): nessun data movement. Una verifica
     * che consulta l'archivio ("checks that the fiscal code does not already exist") e' invece una Read.
     */
    public static boolean isFormatValidationOnly(String text) {
        String t = norm(text);
        return VALIDATION.matcher(t).find() && FORMAT_CUE.matcher(t).find() && !STORAGE_LOOKUP.matcher(t).find()
                && !STORAGE_CUE.matcher(t).find() && !READ_VERB.matcher(t).find()
                && !STORE_VERB.matcher(t).find() && !DELIVER_VERB.matcher(t).find();
    }

    /** true se il sistema stampa/calcola/totalizza (la fonte dei dati e' l'archivio: serve una Read a monte). */
    public static boolean isPrintOrCalc(String text) {
        return PRINT_CALC.matcher(norm(text)).find();
    }

    private static final Pattern MESSAGE_CUE = Pattern.compile("\\b(?:message|error|warning|notification|alert)\\b");

    /**
     * v7.3 - true se il passo di sistema MOSTRA o ELENCA dati archiviati all'utente (un elenco di risultati, i dettagli di un elemento): non
     * una form vuota, non una richiesta di conferma, non un messaggio. E' la risposta da cui l'utente puo' poi SCEGLIERE un elemento.
     */
    public static boolean deliversList(String actorCell, String text) {
        if (!isSystemStep(actorCell, text)) return false;
        String t = norm(text);
        if (isBlankForm(t) || asksConfirmation(t) || MESSAGE_CUE.matcher(t).find()) return false;
        return DELIVER_VERB.matcher(t).find();
    }

    /** true se il passo di sistema recupera o mostra dati archiviati (search/read/list/display) e non e' una form vuota o una richiesta di conferma. */
    public static boolean retrievesOrShowsStoredData(String actorCell, String text) {
        if (!isSystemStep(actorCell, text)) return false;
        String t = norm(text);
        if (isBlankForm(t) || asksConfirmation(t) || isFormatValidationOnly(t)) return false;
        return READ_VERB.matcher(t).find() || DELIVER_VERB.matcher(t).find();
    }

    /**
     * true se il passo di sistema CONSEGNA un risultato: mostra/elenca/stampa dati o un messaggio, oppure memorizza dati. Una form vuota, una
     * richiesta di conferma e una semplice verifica di formato NON sono risultati: dopo di esse il sistema attende ancora l'utente.
     */
    public static boolean deliversResult(String actorCell, String text) {
        if (!isSystemStep(actorCell, text)) return false;
        String t = norm(text);
        if (isBlankForm(t) || asksConfirmation(t) || isFormatValidationOnly(t)) return false;
        return DELIVER_VERB.matcher(t).find() || STORE_VERB.matcher(t).find();
    }

    // ======================================================================
    // Lo scenario descrive una transazione?
    // ======================================================================

    /**
     * true se il TESTO dello scenario descrive una transazione completa: un passo con cui l'utente fornisce dati o chiede qualcosa (Entry atteso) e un
     * passo di sistema che consegna un risultato (mostra/elenca/stampa/memorizza). Serve a non scambiare per "frammento non autonomo" uno use case
     * che e' una transazione vera ma che l'LLM ha misurato male: per un frammento come "Select customer" (click + schermata vuota) il testo non ha
     * ne' un passo di dati ne' un risultato.
     */
    public static boolean looksLikeTransaction(List<? extends Row> rows) {
        boolean trigger = false;
        boolean result = false;
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            if (!r.main() || r.include()) continue;
            if (isSystemStep(r.actor(), r.text())) {
                if (deliversResult(r.actor(), r.text())) result = true;
            } else {
                UserStep k = classifyInContext(rows, i);
                if (k != null && k.expectsEntry()) trigger = true;
            }
        }
        return trigger && result;
    }

    // ======================================================================
    // Etichette delle righe
    // ======================================================================

    private static final Pattern GENERATED_LABEL = Pattern.compile("^\\d+\\.[ijk]\\d+$");

    /** true se l'etichetta e' di una riga generata dalla sostituzione di un frammento incluso ("7.i1", "5.j2", "6.k1"). */
    public static boolean isInlinedLabel(String label) {
        return label != null && GENERATED_LABEL.matcher(label.trim()).matches();
    }

    // ======================================================================
    // Contesto di un click dentro uno scenario
    // ======================================================================

    /** Passo di uno scenario nel formato minimo che serve alla classificazione. */
    public interface Row {
        String actor();
        String text();
        /** true se il passo e' del MAIN SCENARIO. */
        boolean main();
        /** true se il passo e' una riga "Include UC-...". */
        boolean include();
        /** Etichetta originale della riga ("3", "7.i1") oppure null. Le righe "N.iK" sono passi di un frammento incluso (caso A). */
        default String label() { return null; }
    }

    /**
     * true se il passo di sistema all'indice {@code i} mostra una form/schermata (FORM_NOUN) senza verbi di lettura/scrittura e senza segnali
     * di dati archiviati, e il primo passo successivo del flusso principale e' un inserimento dati dell'utente.
     */
    static boolean isFormShownBeforeUserEntry(List<? extends Row> rows, int i) {
        String t = norm(rows.get(i).text());
        if (!DELIVER_VERB.matcher(t).find() || !FORM_NOUN.matcher(t).find()) return false;
        if (READ_VERB.matcher(t).find() || STORE_VERB.matcher(t).find() || STORED_DATA_CUE.matcher(t).find()) return false;
        for (int k = i + 1; k < rows.size(); k++) {
            Row n = rows.get(k);
            if (!n.main() || isInlinedLabel(n.label())) continue;
            if (n.include() || isSystemStep(n.actor(), n.text())) return false;
            return isDataEntry(n.text());
        }
        return false;
    }

    /**
     * Classifica il passo {@code index} di {@code rows} (passi in ordine di scenario) considerando i passi che lo circondano: se un
     * passo precedente dell'utente ha gia' inserito dati ({@code earlier}), se i passi di sistema che seguono il click recuperano dati
     * archiviati e se il click si limita ad aprire una form in cui l'utente inserira' dati. Restituisce {@code null} se il passo e' del
     * sistema o un include.
     *
     * <p>Per i passi dei flussi alternativi e delle eccezioni il contesto non e' confrontabile con quello del flusso principale: si
     * riconoscono solo i due casi privi di ambiguita' (inserimento di dati, passo di controllo).</p>
     */
    public static UserStep classifyInContext(List<? extends Row> rows, int index) {
        Row r = rows.get(index);
        if (r.include() || isSystemStep(r.actor(), r.text())) return null;
        if (!r.main()) {
            if (isDataEntry(r.text())) return UserStep.DATA_ENTRY;
            return isControl(r.text()) ? UserStep.CONTROL : UserStep.OTHER;
        }
        boolean earlier = false;
        for (int i = 0; i < index; i++) {
            Row p = rows.get(i);
            if (!p.main() || p.include() || isSystemStep(p.actor(), p.text())) continue;
            if (isDataEntry(p.text())) earlier = true;
        }
        // Passi di sistema che seguono il click, fino al passo successivo di un attore o a un include (che e' un altro processo):
        //  - la PRIMA form vuota => il click apre soltanto la form (regola 8 del prompt: i dati si inseriscono dopo);
        //  - il PRIMO passo che recupera/mostra dati archiviati => il click chiede quei dati;
        //  - se prima di ogni risultato il passo successivo dell'utente inserisce dati => il click apre soltanto la form.
        boolean nextDelivers = false;
        boolean opensForm = false;
        for (int i = index + 1; i < rows.size(); i++) {
            Row n = rows.get(i);
            if (!n.main() || isInlinedLabel(n.label())) continue;      // flussi alternativi e passi di un frammento incluso non contano
            if (n.include()) break;
            if (isSystemStep(n.actor(), n.text())) {
                if (isBlankForm(n.text())) { opensForm = true; break; }
                // una form (senza segnali di dati archiviati ne' verbi di lettura) seguita subito dall'inserimento dell'utente
                // e' la form da compilare, anche se la frase non dice "empty": il click che la apre non invia nulla
                if (isFormShownBeforeUserEntry(rows, i)) { opensForm = true; break; }
                if (retrievesOrShowsStoredData(n.actor(), n.text())) { nextDelivers = true; break; }
                continue;
            }
            opensForm = isDataEntry(n.text());
            break;
        }
        return classify(r.text(), earlier, nextDelivers, opensForm);
    }
}
