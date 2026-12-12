import com.cosmic.vpplugin.TestSupport;

public class RunAll {
    public static void main(String[] args) throws Exception {
        com.cosmic.vpplugin.document.ActorCatalogTest.run();
        com.cosmic.vpplugin.service.ServiceTests.run();
        com.cosmic.vpplugin.service.CosmicRulesTests.run();
        com.cosmic.vpplugin.service.V80Tests.run();
        com.cosmic.vpplugin.generator.GeneratorTests.run();
        com.cosmic.vpplugin.generator.PlannerTests.run();
        com.cosmic.vpplugin.generator.PlannerV80Tests.run();
        System.out.println();
        System.out.println("TOTALE: " + TestSupport.passed + " ok, " + TestSupport.failed + " falliti");
        System.exit(TestSupport.failed == 0 ? 0 : 1);
    }
}
