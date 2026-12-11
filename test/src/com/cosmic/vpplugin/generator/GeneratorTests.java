package com.cosmic.vpplugin.generator;

import com.vp.plugin.model.IExtend;
import com.vp.plugin.model.IExtensionPoint;
import com.vp.plugin.model.IModelElement;
import com.vp.plugin.model.IUseCase;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.cosmic.vpplugin.TestSupport.check;
import static com.cosmic.vpplugin.TestSupport.eq;

/** v7.3 - Geometria delle etichette dei connettori, layout a gradini, pulizia degli extension point (con proxy delle interfacce VP). */
public final class GeneratorTests {

    // ------------------------------------------------------------------ elementi VP finti (java.lang.reflect.Proxy)

    static final class Fake {
        final Map<String, Object> props = new HashMap<>();
        final List<Object> children = new ArrayList<>();
        boolean deleted;
        Object extensionPoint;
    }

    @SuppressWarnings("unchecked")
    static <T> T fake(Class<T> type, Fake state) {
        return (T) Proxy.newProxyInstance(GeneratorTests.class.getClassLoader(), new Class<?>[]{type}, (proxy, m, args) -> {
            switch (m.getName()) {
                case "getId": return state.props.get("id");
                case "getName": return state.props.get("name");
                case "getParent": return state.props.get("parent");
                case "getFrom": return state.props.get("from");
                case "getTo": return state.props.get("to");
                case "delete":
                    state.deleted = true;
                    Object parent = state.props.get("parent");
                    if (parent != null) STATES.get(parent).children.remove(proxy);
                    return null;
                case "toChildArray": {
                    List<Object> out = new ArrayList<>();
                    for (Object c : state.children) if (!STATES.get(c).deleted) out.add(c);
                    return out.toArray(new IModelElement[0]);
                }
                case "getExtensionPoint": return state.extensionPoint;
                case "setExtensionPoint": state.extensionPoint = args[0]; return null;
                case "hashCode": return System.identityHashCode(proxy);
                case "equals": return proxy == args[0];
                case "toString": return String.valueOf(state.props.get("name"));
                default:
                    Class<?> r = m.getReturnType();
                    if (r == boolean.class) return false;
                    if (r == int.class) return 0;
                    return null;
            }
        });
    }

    static final Map<Object, Fake> STATES = new HashMap<>();

    static IUseCase useCase(String id, String name) {
        Fake f = new Fake();
        f.props.put("id", id);
        f.props.put("name", name);
        IUseCase uc = fake(IUseCase.class, f);
        STATES.put(uc, f);
        return uc;
    }

    static IExtensionPoint point(IUseCase owner, String id, String name) {
        Fake f = new Fake();
        f.props.put("id", id);
        f.props.put("name", name);
        f.props.put("parent", owner);
        IExtensionPoint p = fake(IExtensionPoint.class, f);
        STATES.put(p, f);
        STATES.get(owner).children.add(p);
        return p;
    }

    static IExtend extend(IUseCase base, IUseCase extension, IExtensionPoint current) {
        Fake f = new Fake();
        f.props.put("id", "X-" + extension.getId());
        f.props.put("from", base);
        f.props.put("to", extension);
        f.extensionPoint = current;
        IExtend e = fake(IExtend.class, f);
        STATES.put(e, f);
        return e;
    }

    /**
     * Il generatore senza il costruttore (che chiede il DiagramManager di VP, assente fuori dall'applicazione): istanza allocata con
     * {@code sun.misc.Unsafe} e i soli campi usati dalla pulizia inizializzati a mano. Solo per il test.
     */
    static UseCaseDiagramGenerator bareGenerator(List<String> log) throws Exception {
        Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        Method alloc = unsafe.getClass().getMethod("allocateInstance", Class.class);
        UseCaseDiagramGenerator g = (UseCaseDiagramGenerator) alloc.invoke(unsafe, UseCaseDiagramGenerator.class);
        set(g, "logSink", (java.util.function.Consumer<String>) log::add);
        set(g, "useCaseElements", new HashMap<>());
        set(g, "extensionPoints", new HashMap<>());
        set(g, "extensionPointNamesOf", new HashMap<>());
        set(g, "extendRecords", new ArrayList<>());
        return g;
    }

    static void set(Object o, String field, Object value) throws Exception {
        Field f = UseCaseDiagramGenerator.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(o, value);
    }

    @SuppressWarnings("unchecked")
    static void addRecord(UseCaseDiagramGenerator g, IUseCase base, IUseCase ext, IExtend model) throws Exception {
        Class<?> rc = Class.forName(UseCaseDiagramGenerator.class.getName() + "$ExtendRecord");
        Constructor<?> c = rc.getDeclaredConstructor(IUseCase.class, IUseCase.class, IModelElement.class);
        c.setAccessible(true);
        Field f = UseCaseDiagramGenerator.class.getDeclaredField("extendRecords");
        f.setAccessible(true);
        ((List<Object>) f.get(g)).add(c.newInstance(base, ext, model));
    }

    static void purge(UseCaseDiagramGenerator g, List<IUseCase> scope) throws Exception {
        Method m = UseCaseDiagramGenerator.class.getDeclaredMethod("purgePlaceholderExtensionPoints", List.class);
        m.setAccessible(true);
        m.invoke(g, scope);
    }

    static List<String> pointNames(IUseCase uc) {
        List<String> out = new ArrayList<>();
        for (IModelElement e : uc.toChildArray("ExtensionPoint")) out.add(e.getName());
        return out;
    }

    public static void run() throws Exception {
        System.out.println("GeneratorTests: extension point");
        List<String> log = new ArrayList<>();
        UseCaseDiagramGenerator g = bareGenerator(log);
        IUseCase base = useCase("B", "Show room details");
        IUseCase ext = useCase("E", "Edit room details");
        IExtensionPoint placeholder = point(base, "P1", "ExtensionPoint");
        IExtensionPoint legacy = point(base, "P2", "Step No. 6 - Old");
        IExtensionPoint real = point(base, "P3", "Edit room details");
        IExtend x = extend(base, ext, placeholder);
        addRecord(g, base, ext, x);
        purge(g, Arrays.asList(base, ext));
        check(placeholder == null || STATES.get(placeholder).deleted, "segnaposto 'ExtensionPoint' eliminato dal modello");
        check(STATES.get(legacy).deleted, "'Step No. ...' orfano eliminato");
        check(!STATES.get(real).deleted, "l'extension point reale resta");
        check(STATES.get(x).extensionPoint == real, "l'<<extend>> e' riagganciato all'extension point col nome dell'estensione");
        eq(Collections.singletonList("Edit room details"), pointNames(base), "nell'ovale resta solo il nome reale");
        purge(g, Arrays.asList(base, ext));
        eq(Collections.singletonList("Edit room details"), pointNames(base), "idempotenza: un secondo passaggio non cambia nulla");

        IUseCase base2 = useCase("B2", "Book a room");
        IExtensionPoint empty = point(base2, "P4", "  ");
        purge(g, Collections.singletonList(base2));
        check(STATES.get(empty).deleted, "extension point senza nome non referenziato eliminato");

        System.out.println("GeneratorTests: layout ed etichette");
        eq(0, UseCaseDiagramGenerator.staggerOf(0, 3), "colonna 0 senza gradino");
        eq(110, UseCaseDiagramGenerator.staggerOf(2, 3), "colonna 2 scende di due gradini");
        eq(0, UseCaseDiagramGenerator.staggerOf(0, 1), "una sola colonna: nessun gradino");
        double[] p = UseCaseDiagramGenerator.ellipseBorder(0, 0, 220, 90, 1, 0);
        check(Math.abs(p[0] - 220) < 1e-6 && Math.abs(p[1] - 45) < 1e-6, "bordo dell'ellisse in direzione +x = (220, 45)");

        double[] a = {0, 0, 220, 90};
        double[] b = {350, 0, 220, 90};
        List<double[]> ovals = new ArrayList<>(Arrays.asList(a, b));
        int[] inside = {-50, -100, 700, 300};
        int[] box = UseCaseDiagramGenerator.placeCaption(a, b, 72, 16, ovals, new ArrayList<>(), new ArrayList<>(), inside);
        int cx = box[0] + box[2] / 2;
        check(cx > 220 && cx < 350, "caption fra i BORDI dei due ovali (centro x=" + cx + ")");
        check(UseCaseDiagramGenerator.isFree(box, ovals, new ArrayList<>(), new ArrayList<>(), inside), "caption non tocca alcun ovale");

        // ovali di altezza molto diversa (extension point): il punto medio dei CENTRI cadrebbe dentro l'ovale grande
        double[] big = {0, 0, 220, 300};
        double[] small = {0, 360, 220, 60};
        List<double[]> two = Arrays.asList(big, small);
        int[] box2 = UseCaseDiagramGenerator.placeCaption(big, small, 72, 16, two, new ArrayList<>(), new ArrayList<>(), new int[]{-200, -50, 700, 600});
        check(UseCaseDiagramGenerator.isFree(box2, two, new ArrayList<>(), new ArrayList<>(), null), "ovali di altezza diversa: nessuna sovrapposizione");
        check(box2[1] >= 290 && box2[1] + box2[3] <= 370, "caption nello spazio fra i due bordi (y=" + box2[1] + ")");

        List<int[]> taken = new ArrayList<>();
        taken.add(box);
        int[] box3 = UseCaseDiagramGenerator.placeCaption(a, b, 72, 16, ovals, new ArrayList<>(), taken, inside);
        check(UseCaseDiagramGenerator.isFree(box3, ovals, new ArrayList<>(), taken, inside), "seconda caption sullo stesso segmento: nessuna collisione");
        check(UseCaseDiagramGenerator.rectHitsEllipse(new int[]{100, 40, 10, 10}, a, 0), "rettangolo al centro tocca l'ellisse");
        check(!UseCaseDiagramGenerator.rectHitsEllipse(new int[]{0, 0, 10, 10}, a, 0), "angolo del bounding box fuori dall'ellisse");
    }
}
