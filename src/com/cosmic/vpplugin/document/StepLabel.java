package com.cosmic.vpplugin.document;

import java.util.regex.Pattern;

/** Le voci di extension point come le scrive un documento: "Step No. 6 - View room details". */
public final class StepLabel {

    private static final Pattern STEP_PREFIX = Pattern.compile(
            "(?i)^step\\s*(?:no\\.?|n\\.?|nr\\.?|number|#)?\\s*\\d+[a-z]?(?:\\.\\w+)*\\s*[-\u2013\u2014:.]\\s*");

    private StepLabel() { }

    /** La voce senza il passo: "Step No. 6 - View room details" -&gt; "View room details". */
    public static String withoutStep(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        String stripped = STEP_PREFIX.matcher(trimmed).replaceFirst("").trim();
        return stripped.isEmpty() ? trimmed : stripped;
    }
}
