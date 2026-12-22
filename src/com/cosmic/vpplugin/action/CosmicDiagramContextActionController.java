package com.cosmic.vpplugin.action;

import com.cosmic.vpplugin.ui.CosmicAnalyzerDialogHandler;
import com.vp.plugin.action.VPAction;
import com.vp.plugin.action.VPContext;
import com.vp.plugin.action.VPContextActionController;

import java.awt.event.ActionEvent;

/** La voce del menu del tasto destro: apre il pannello. Sempre attiva, su qualunque diagramma (il pannello non dipende dal diagramma). */
public class CosmicDiagramContextActionController implements VPContextActionController {

    @Override
    public void performAction(VPAction action, VPContext context, ActionEvent event) {
        CosmicAnalyzerDialogHandler.openOrNotify();
    }

    @Override
    public void update(VPAction action, VPContext context) { }
}
