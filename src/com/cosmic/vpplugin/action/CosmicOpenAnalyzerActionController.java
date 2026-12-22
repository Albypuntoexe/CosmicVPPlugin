package com.cosmic.vpplugin.action;

import com.cosmic.vpplugin.ui.CosmicAnalyzerDialogHandler;
import com.vp.plugin.action.VPAction;
import com.vp.plugin.action.VPActionController;

/** Il pulsante della scheda "Plugin": apre il pannello. */
public class CosmicOpenAnalyzerActionController implements VPActionController {

    @Override
    public void performAction(VPAction action) {
        CosmicAnalyzerDialogHandler.openOrNotify();
    }

    @Override
    public void update(VPAction action) { }
}
