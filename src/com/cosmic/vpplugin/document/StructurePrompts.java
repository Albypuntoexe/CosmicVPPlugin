package com.cosmic.vpplugin.document;

/**
 * Fase 1 (2026-12-16) - Prompt e schemi JSON della lettura della struttura (architettura B della pre-analisi, P-9.4.10).
 *
 * <p>Passo 1 (documento intero): l'elenco degli use case con l'ancora testuale e i titoli che li contengono. Passo 2 (una chiamata per use
 * case, con il catalogo): attori, relazioni, Entry Condition e righe dello scenario, ognuna con la frase del documento come prova. Le regole
 * di modellazione dentro i prompt sono quelle di SPECIFICA S2 (include ed extend, [OMG] 18.1.3.2-18.1.3.3), C2/U4 (attori primari e di
 * supporto) e S4 (righe copiate alla lettera); revisione delle fonti in P-9.4.11. Nessuna parola, campo o nome di un documento particolare:
 * i prompt valgono per tutti i documenti.</p>
 */
public final class StructurePrompts {

    private StructurePrompts() { }

    public static final String P1 = String.join("\n",
            "You read a software requirements document that describes use cases. Return the list of its use cases as JSON.",
            "1. List every use case that the document DESCRIBES (it has its own description, actors or flow of events). Do not list entries that "
                    + "only appear in a table of contents, an index of figures or tables, a diagram caption, or a version history.",
            "2. \"id\": the identifier exactly as the document writes it for that use case (\"\" if none). If two different use cases are written "
                    + "with the same identifier, list both.",
            "3. \"name\": the title of the use case, without the identifier.",
            "4. \"title_line\": copy exactly ONE line of the document: the line where this use case's own title (identifier and/or name) appears "
                    + "in its description.",
            "5. \"own_heading\": if the description of the use case starts under a heading of the document dedicated to this use case, copy that "
                    + "heading line exactly; otherwise \"\".",
            "6. \"groups\": the headings of the sections of the document that contain this use case together with other content, from the "
                    + "outermost to the innermost, without the use case's own heading, each one copied exactly. Empty list if the document has no "
                    + "such sections.",
            "List the use cases in the order in which they appear in the document. Use only information written in the document.");

    public static final String S1 = "{\"type\":\"object\",\"properties\":{\"use_cases\":{\"type\":\"array\",\"items\":{\"type\":\"object\","
            + "\"properties\":{\"id\":{\"type\":\"string\"},\"name\":{\"type\":\"string\"},\"title_line\":{\"type\":\"string\"},"
            + "\"own_heading\":{\"type\":\"string\"},\"groups\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}},"
            + "\"required\":[\"id\",\"name\",\"title_line\",\"own_heading\",\"groups\"]}}},\"required\":[\"use_cases\"]}";

    /** v10.1.2 (P-10.1.7): l'id di uno use case a cui il passo 1 non ne da' uno, letto sul solo testo dello use case. */
    public static final String P1ID = String.join("\n",
            "You read the text of ONE use case taken from a requirements document. Return, as JSON, \"id\": the identifier of THIS use case "
                    + "exactly as the text writes it (for example next to its title or in an identifier field of its table), or \"\" if the text "
                    + "writes none. Do not return the identifier of another use case that the text mentions (for example in a condition or in a "
                    + "step). Use only what this text states.");

    public static final String S1ID = "{\"type\":\"object\",\"properties\":{\"id\":{\"type\":\"string\"}},\"required\":[\"id\"]}";

    /** Messaggio dell'utente della richiesta dell'id. */
    public static String pass1idUser(String name, String segment) {
        return "TEXT OF THE USE CASE " + name + ":\n\n" + segment + "\n\nReturn its identifier as JSON.";
    }

    /** Passo 1b: codice e nome dei titoli di sezione distinti trovati nel passo 1 (richiesta piccola). */
    public static final String P1B = String.join("\n",
            "You receive section headings copied from a requirements document, one per line. For each heading return \"line\" (copied exactly), "
                    + "\"code\" (the identifier or number written at the start of the heading, \"\" if none) and \"name\" (the rest of the heading, "
                    + "without the code and the separator after it). Keep the order of the input.");

    public static final String S1B = "{\"type\":\"object\",\"properties\":{\"headings\":{\"type\":\"array\",\"items\":{\"type\":\"object\","
            + "\"properties\":{\"line\":{\"type\":\"string\"},\"code\":{\"type\":\"string\"},\"name\":{\"type\":\"string\"}},"
            + "\"required\":[\"line\",\"code\",\"name\"]}}},\"required\":[\"headings\"]}";

    public static final String P2A = String.join("\n",
            "You read the text of ONE use case taken from a requirements document, and the catalogue of all the use cases of that document "
                    + "(identifier | name). Return, as JSON, what this text states about this use case.",
            "Copy every text field exactly as it is written in the text (same words, same order, same punctuation); do not summarise, correct or "
                    + "translate. Refer to other use cases with the identifier AND the name written in the catalogue. If an identifier appears more "
                    + "than once in the catalogue, choose the use case by the name that the text writes with that identifier.",
            "1. \"description\": the description of the use case as written (\"\" if none).",
            "2. \"entry_condition\": the entry condition or precondition as written (\"\" if none).",
            "3. \"primary_actors\" and \"supporting_actors\": the names of the actors that this text associates with the use case (primary actors; "
                    + "supporting or secondary actors), as written, without the explanations in parentheses. Empty lists if none or \"N/A\".",
            "4. \"actor_generalizations\": only where this text states that an actor is a kind, a specialization or one of the possible forms of "
                    + "another actor (for example a list of kinds in parentheses after the actor name): \"child\", \"parent\", \"evidence\".",
            "5. \"includes\": the use cases of the catalogue whose behaviour is inserted into the flow of THIS use case at a given step, so that "
                    + "this use case is not completely described without them (the text says that this use case includes, executes or invokes "
                    + "them there): \"target_id\", \"target_name\", \"evidence\".",
            "6. \"extension_points\": the extension points that THIS use case declares, and the points of its flows where another use case may "
                    + "be started only optionally, in an alternative flow or under a condition. That other use case extends this one: it is not "
                    + "an include. \"point\": the entry as written; \"extending_id\" and \"extending_name\": the use case of the catalogue started "
                    + "there, also when the entry writes its name in a shorter or slightly different form (both \"\" only if the entry refers to "
                    + "no use case of the catalogue); \"evidence\".",
            "7. \"extends\": the use cases of the catalogue that THIS use case extends, when this text says that this use case starts during or "
                    + "after a step or the scenario of another use case (for example when its entry condition or precondition says that the "
                    + "scenario of another use case has been executed): \"base_id\", "
                    + "\"base_name\", \"point\" (\"\" if not stated), \"evidence\".",
            "8. \"abstract\": true only if the text says that the use case is abstract; \"abstract_evidence\": the words that say it (\"\" if false).",
            "9. \"generalization_of\": the use cases of the catalogue that this text declares as specializations of this use case: \"child_id\", "
                    + "\"child_name\", \"evidence\".",
            "\"evidence\" in every entry: copy the sentence or table cell of this text that states it.",
            "Use only what this text states. Do not invent relationships or actors; leave lists empty when the text states nothing.");

    /** Passo 2c: gli extend dichiarati dalla Entry Condition (forma B di U6), in una chiamata piccola e mirata. */
    public static final String P2C = String.join("\n",
            "You read the entry condition (precondition) of ONE use case taken from a requirements document, and the catalogue of all the use "
                    + "cases of that document (identifier | name).",
            "\"after\": the use cases of the catalogue that, according to this condition, must have been executed (or whose main scenario must "
                    + "have been executed) before this use case starts: \"base_id\" and \"base_name\" as in the catalogue, \"evidence\" (the words of "
                    + "the condition that say it). If an identifier appears more than once in the catalogue, choose the use case by the name that "
                    + "the condition writes with it. Empty list if the condition does not say so. Use only what the condition states.");

    public static final String S2C = "{\"type\":\"object\",\"properties\":{\"after\":{\"type\":\"array\",\"items\":{\"type\":\"object\","
            + "\"properties\":{\"base_id\":{\"type\":\"string\"},\"base_name\":{\"type\":\"string\"},\"evidence\":{\"type\":\"string\"}},"
            + "\"required\":[\"base_id\",\"base_name\",\"evidence\"]}}},\"required\":[\"after\"]}";

    /** Messaggio dell'utente del passo 2c. */
    public static String pass2cUser(String catalogue, String id, String name, String condition) {
        return "CATALOGUE OF THE USE CASES (identifier | name):\n" + catalogue + "\n\nENTRY CONDITION OF THE USE CASE " + id + " " + name + ":\n"
                + condition + "\n\nReturn the use cases that must have been executed before this one, as JSON.";
    }

    /** Passo 2b: le righe dello scenario (SPECIFICA S4), in una chiamata separata dalle relazioni. */
    public static final String P2B = String.join("\n",
            "You read the text of ONE use case taken from a requirements document. Return its flows of events as JSON, copying every step exactly "
                    + "as it is written in the text (same words, same order, same punctuation); do not summarise, correct or translate.",
            "\"flows\": the flows of events of the use case, in order: the main flow (main scenario, basic flow), then each alternative flow, then "
                    + "the exceptions. For each flow: \"kind\" (\"main\", \"alternative\" or \"exception\"), \"title\" (the heading of the flow as "
                    + "written) and \"rows\": every step, in order, with \"label\" (the step number or label as written, \"\" if none), \"actor\" "
                    + "(the actor column of the step as written, \"\" if the step has no actor column) and \"text\" (the sentence of the step, copied "
                    + "exactly). If a flow is written as running text without numbered steps, give one row per sentence, with label \"\" and actor \"\".",
            "Do not include the description, the conditions or the other fields of the use case: only its flows of events. Do not invent steps.");

    /**
     * Fase 2, passo 0.1 (P-9.4.13): riparazione delle righe omesse dal passo 2b. Stesse regole e stesso schema del passo 2b; in piu' riceve i
     * tratti del testo che la prima estrazione non ha riportato. La risposta si verifica come le altre (S1).
     */
    public static final String P2R = P2B + "\n"
            + "A previous extraction of the flows of this use case left out some lines of the text; they are listed after the text. Return ALL the "
            + "flows of events again, complete, and put each left-out line in the flow and position where the text writes it, copied exactly. "
            + "If a listed line is not a step of a flow of events, leave it out.";

    /** Messaggio dell'utente della riparazione delle righe. */
    public static String pass2rUser(String id, String name, String segment, java.util.List<String> leftOut) {
        StringBuilder sb = new StringBuilder("TEXT OF THE USE CASE ").append(id).append(' ').append(name).append(":\n\n").append(segment)
                .append("\n\nLINES LEFT OUT BY THE PREVIOUS EXTRACTION:\n");
        for (String l : leftOut) sb.append("- ").append(l.replaceAll("\\s+", " ").trim()).append('\n');
        return sb.append("\nReturn all its flows of events, complete, as JSON.").toString();
    }

    /** v10.1.3 (P-10.1.16): il flusso e la riga di UNA riga dello scenario rimasta fuori dopo la riparazione. */
    public static final String P2ROW = String.join("\n",
            "You read the text of ONE use case taken from a requirements document and ONE line of that text that belongs to its flows of events "
                    + "(main scenario, alternative flows or exceptions) but was left out. Return, as JSON, the flow the line belongs to: \"kind\" "
                    + "(main, alternative or exception) and \"title\" (the title of that flow as written in the text, \"\" if none); and the row: "
                    + "\"label\" (the step number, \"\" if none), \"actor\" (the actor column, \"\" if none) and \"text\" (the sentence of the "
                    + "step copied exactly, without label and actor). Use only what this text states.");

    public static final String S2ROW = "{\"type\":\"object\",\"properties\":{\"kind\":{\"type\":\"string\",\"enum\":[\"main\",\"alternative\","
            + "\"exception\"]},\"title\":{\"type\":\"string\"},\"label\":{\"type\":\"string\"},\"actor\":{\"type\":\"string\"},"
            + "\"text\":{\"type\":\"string\"}},\"required\":[\"kind\",\"title\",\"label\",\"actor\",\"text\"]}";

    /** Messaggio dell'utente della richiesta di una riga rimasta fuori. */
    public static String pass2rowUser(String id, String name, String segment, String line) {
        return "TEXT OF THE USE CASE " + id + " " + name + ":\n\n" + segment + "\n\nLINE LEFT OUT:\n" + line.replaceAll("\\s+", " ").trim()
                + "\n\nReturn its flow and its row as JSON.";
    }

    /** v10.1.3 (P-10.1.8): lo use case che parte da UNA voce degli extension point a cui il passo 2a non ne attribuisce nessuno. */
    public static final String P2EP = String.join("\n",
            "You read ONE entry of the extension points of a use case taken from a requirements document, and the catalogue of all the use "
                    + "cases of that document (identifier | name). The entry names the point of the use case where another use case starts. "
                    + "Return, as JSON, \"extending_id\" and \"extending_name\" of the use case of the catalogue that starts at that point, as "
                    + "written in the catalogue, or two empty strings if the entry refers to no use case of the catalogue.");

    public static final String S2EP = "{\"type\":\"object\",\"properties\":{\"extending_id\":{\"type\":\"string\"},"
            + "\"extending_name\":{\"type\":\"string\"}},\"required\":[\"extending_id\",\"extending_name\"]}";

    /** Messaggio dell'utente della richiesta dello use case di una voce degli extension point. */
    public static String pass2epUser(String catalogue, String id, String name, String entry) {
        return "CATALOGUE OF THE USE CASES (identifier | name):\n" + catalogue + "\n\nEXTENSION POINT OF THE USE CASE " + id + " " + name + ":\n"
                + entry + "\n\nReturn the use case that starts at this point as JSON.";
    }

    /** v10.0 (fase 2): gli attori di uno use case a cui il passo 2a non ne attribuisce nessuno (stessa regola del punto 3 di P2A). */
    public static final String P2ACT = String.join("\n",
            "You read the text of ONE use case taken from a requirements document. Return, as JSON, the names of the actors that this text "
                    + "associates with the use case: \"primary_actors\" (primary actors) and \"supporting_actors\" (supporting or secondary actors), "
                    + "as written, without the explanations in parentheses. Empty lists if the text names none or writes \"N/A\". Use only what "
                    + "this text states.");

    public static final String S2ACT = "{\"type\":\"object\",\"properties\":{\"primary_actors\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},"
            + "\"supporting_actors\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}},\"required\":[\"primary_actors\",\"supporting_actors\"]}";

    /** v10.0 (fase 2): quale use case include una riga "Include ..." per cui il passo 2a non ha dato la relazione (stessa regola del punto 5 di P2A). */
    public static final String P2INC = String.join("\n",
            "You read ONE step of a flow of events of a use case taken from a requirements document, and the catalogue of all the use cases of "
                    + "that document (identifier | name). The step says that the use case includes, executes or invokes another use case at that "
                    + "point. Return, as JSON, \"includes\": the use case of the catalogue that the step includes, with \"target_id\" and "
                    + "\"target_name\" as written in the catalogue and \"evidence\" (the step, copied exactly). If an identifier appears more than "
                    + "once in the catalogue, choose the use case by the name that the step writes with that identifier. Empty list if the step "
                    + "refers to no use case of the catalogue.");

    /** P-10.1.66: come {@link #P2INC}, per una riga che scrive l'id di un altro use case ma non comincia con "Include": puo' essere solo un rimando. */
    public static final String P2CALL = P2INC + " The step may also only mention the other use case, for example to say where the flow resumes or what "
            + "happened before: in that case it includes nothing, return an empty list.";

    public static final String S2INC = "{\"type\":\"object\",\"properties\":{\"includes\":{\"type\":\"array\",\"items\":{\"type\":\"object\","
            + "\"properties\":{\"target_id\":{\"type\":\"string\"},\"target_name\":{\"type\":\"string\"},\"evidence\":{\"type\":\"string\"}},"
            + "\"required\":[\"target_id\",\"target_name\",\"evidence\"]}}},\"required\":[\"includes\"]}";

    /** Messaggio dell'utente della richiesta dell'include di una riga. */
    public static String pass2incUser(String catalogue, String id, String name, String step) {
        return "CATALOGUE OF THE USE CASES (identifier | name):\n" + catalogue + "\n\nSTEP OF THE USE CASE " + id + " " + name + ":\n" + step
                + "\n\nReturn the use case that this step includes, as JSON.";
    }

    public static final String S2A;
    public static final String S2B;

    static {
        String str = "{\"type\":\"string\"}";
        String strArr = "{\"type\":\"array\",\"items\":" + str + "}";
        S2A = "{\"type\":\"object\",\"properties\":{"
                + "\"description\":" + str + ",\"entry_condition\":" + str
                + ",\"primary_actors\":" + strArr + ",\"supporting_actors\":" + strArr
                + ",\"actor_generalizations\":" + objArr("child", "parent", "evidence")
                + ",\"includes\":" + objArr("target_id", "target_name", "evidence")
                + ",\"extension_points\":" + objArr("point", "extending_id", "extending_name", "evidence")
                + ",\"extends\":" + objArr("base_id", "base_name", "point", "evidence")
                + ",\"abstract\":{\"type\":\"boolean\"},\"abstract_evidence\":" + str
                + ",\"generalization_of\":" + objArr("child_id", "child_name", "evidence")
                + "},\"required\":[\"description\",\"entry_condition\",\"primary_actors\",\"supporting_actors\",\"actor_generalizations\","
                + "\"includes\",\"extension_points\",\"extends\",\"abstract\",\"abstract_evidence\",\"generalization_of\"]}";
        S2B = "{\"type\":\"object\",\"properties\":{\"flows\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{"
                + "\"kind\":{\"type\":\"string\",\"enum\":[\"main\",\"alternative\",\"exception\"]},\"title\":" + str
                + ",\"rows\":" + objArr("label", "actor", "text") + "},\"required\":[\"kind\",\"title\",\"rows\"]}}},\"required\":[\"flows\"]}";
    }

    private static String objArr(String... fields) {
        StringBuilder p = new StringBuilder();
        StringBuilder r = new StringBuilder();
        for (String f : fields) {
            if (p.length() > 0) {
                p.append(',');
                r.append(',');
            }
            p.append('"').append(f).append("\":{\"type\":\"string\"}");
            r.append('"').append(f).append('"');
        }
        return "{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{" + p + "},\"required\":[" + r + "]}}";
    }

    /** Messaggio dell'utente del passo 1. */
    public static String pass1User(String documentText) {
        return "DOCUMENT:\n\n" + documentText + "\n\nReturn the list of use cases as JSON.";
    }

    /** Messaggio dell'utente del passo 1b. */
    public static String pass1bUser(java.util.List<String> headings) {
        return "HEADINGS:\n" + String.join("\n", headings) + "\n\nReturn code and name of each heading as JSON.";
    }

    /** Messaggio dell'utente del passo 2b (le righe non hanno bisogno del catalogo). */
    public static String pass2bUser(String id, String name, String segment) {
        return "TEXT OF THE USE CASE " + id + " " + name + ":\n\n" + segment + "\n\nReturn its flows of events as JSON.";
    }

    /** Messaggio dell'utente del passo 2a. */
    public static String pass2User(String catalogue, String id, String name, String segment) {
        return "CATALOGUE OF THE USE CASES (identifier | name):\n" + catalogue + "\n\nTEXT OF THE USE CASE " + id + " " + name + ":\n\n" + segment
                + "\n\nReturn what this text states about this use case as JSON.";
    }
}
