package org.vpnensemble.ml;

import java.io.File;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.vpnensemble.ml.GroupTable.Flow;
import org.vpnensemble.ml.TrafficModel.Scenario;

/**
 * Offline evaluation.
 *
 * <pre>Experiment --groups out/groups.csv --out results [--seeds 1,2,3,4,5] [--folds 10]
 *   [--test-share 0.2] [--split flow|capture|group] [--models RF,DT,RF+SVM+DT] [--scenarios A,B]
 *   [--components 0] [--vote average|majority] [--max-groups 50] [--save-model NAME:SCENARIO,...]
 *   [--packets 10] [--without timing|length|flags|direction] [--test-groups other.csv]</pre>
 *
 * {@code --test-groups} trains on all flows of the first file and tests on all flows of the second,
 * using only the classes that both contain.
 *
 * For every seed: hold out test units, cross-validate on the rest, then refit on the rest and
 * score the held-out part once. {@code selected} marks the best cross-validated model; the test
 * scores play no part in it.
 */
public final class Experiment {
    private Experiment() { }

    public static void main(String[] args) throws Exception {
        Map<String, String> o = new HashMap<>();
        o.put("seeds", "1,2,3,4,5");
        o.put("folds", "10");
        o.put("test-share", "0.2");
        o.put("split", "flow");
        o.put("models", String.join(",", ModelFactory.ALL));
        o.put("scenarios", "A,B");
        o.put("components", "0");
        o.put("vote", "average");
        o.put("max-groups", "50");
        o.put("save-model", "");
        o.put("packets", "10");
        o.put("without", "");
        o.put("test-groups", "");
        for (int i = 0; i < args.length; i += 2) {
            String k = args[i].replaceFirst("^--", "");
            if (i + 1 == args.length || !(o.containsKey(k) || k.equals("groups") || k.equals("out")))
                throw new IllegalArgumentException("bad option " + args[i]);
            o.put(k, args[i + 1]);
        }
        if (!o.containsKey("groups") || !o.containsKey("out"))
            throw new IllegalArgumentException("--groups and --out are required");
        if (!o.get("vote").matches("average|majority"))
            throw new IllegalArgumentException("--vote must be average or majority");

        boolean leaky = o.get("split").equals("group");
        Splitter.Unit unit = leaky ? Splitter.Unit.FLOW
                : Splitter.Unit.valueOf(o.get("split").toUpperCase(Locale.ROOT));
        int folds = Integer.parseInt(o.get("folds"));
        ModelFactory factory = new ModelFactory(Integer.parseInt(o.get("components")),
                o.get("vote").equals("majority"));
        List<Flow> flows = GroupTable.load(new File(o.get("groups")),
                Integer.parseInt(o.get("max-groups")));
        List<Flow> other = null;
        if (!o.get("test-groups").isEmpty()) {
            other = GroupTable.load(new File(o.get("test-groups")), Integer.parseInt(o.get("max-groups")));
            List<Flow> all = other;
            other = GroupTable.sharedClasses(other, flows);
            flows = GroupTable.sharedClasses(flows, all);
        }
        if (!o.get("without").isEmpty()) {
            GroupTable.blank(flows, o.get("without"));
            if (other != null) GroupTable.blank(other, o.get("without"));
        }
        if (leaky) flows = GroupTable.separateGroups(flows);
        File out = new File(o.get("out"));
        out.mkdirs();
        try (PrintWriter config = new PrintWriter(new File(out, "config.txt"), "UTF-8")) {
            for (String k : new java.util.TreeSet<>(o.keySet())) config.println(k + "=" + o.get(k));
            config.println("weka=" + weka.core.Version.VERSION);
            config.println("java=" + System.getProperty("java.version"));
            config.println("flows=" + flows.size());
        }
        try (PrintWriter r = new PrintWriter(new File(out, "results.csv"), "UTF-8");
             PrintWriter pc = new PrintWriter(new File(out, "per_class.csv"), "UTF-8")) {
            r.println("seed,scenario,model,selected,cv_flow_accuracy,cv_macro_f1,"
                    + "train_flow_accuracy,test_flow_accuracy,test_macro_f1,"
                    + "test_first_group_accuracy,test_status_accuracy,test_flows,test_classes,"
                    + "train_seconds,inference_us");
            pc.println("seed,scenario,model,class,test_flows,precision,recall,f1");
            for (String seedText : o.get("seeds").split(",")) {
                int seed = Integer.parseInt(seedText);
                List<List<Flow>> split = other != null ? java.util.Arrays.asList(flows, other)
                        : Splitter.holdOut(flows, Double.parseDouble(o.get("test-share")), unit, seed);
                try (PrintWriter w = new PrintWriter(new File(out, "split-seed" + seed + ".csv"), "UTF-8")) {
                    w.println("flow_id,set");
                    for (Flow f : split.get(0)) w.println(f.id + ",train");
                    for (Flow f : split.get(1)) w.println(f.id + ",test");
                }
                java.util.Set<String> held = new java.util.TreeSet<>();
                for (Flow f : split.get(1)) held.add(f.capture);
                if (unit == Splitter.Unit.CAPTURE)
                    java.nio.file.Files.write(new File(out, "test_captures-seed" + seed + ".txt")
                            .toPath(), held, java.nio.charset.StandardCharsets.UTF_8);
                for (String sc : o.get("scenarios").split(","))
                    run(Scenario.valueOf(sc), seed, o, folds, unit, factory, split, r, pc, out);
            }
        }
    }

    private static void run(Scenario sc, int seed, Map<String, String> o, int folds,
                            Splitter.Unit unit, ModelFactory factory, List<List<Flow>> split,
                            PrintWriter r, PrintWriter pc, File out) throws Exception {
        List<Flow> train = split.get(0), test = split.get(1);
        String[] names = o.get("models").split(",");
        double[][] cv = new double[names.length][2];
        int best = 0;
        List<List<Flow>> parts = folds > 1 ? Splitter.folds(train, folds, unit, seed) : null;
        for (int i = 0; i < names.length && folds > 1; i++) {
            int used = 0;
            for (List<Flow> validation : parts) {
                if (validation.isEmpty()) continue;
                List<Flow> rest = new ArrayList<>();
                for (List<Flow> p : parts) if (p != validation) rest.addAll(p);
                Metrics m = Metrics.evaluate(
                        TrafficModel.train(sc, names[i], factory, rest, seed), validation);
                cv[i][0] += m.flowAccuracy;
                cv[i][1] += m.macroF1;
                used++;
            }
            cv[i][0] /= used;
            cv[i][1] /= used;
            if (cv[i][0] > cv[best][0]) best = i;
        }
        for (int i = 0; i < names.length; i++) {
            long t = System.nanoTime();
            TrafficModel model = TrafficModel.train(sc, names[i], factory, train, seed);
            model.packets = Integer.parseInt(o.get("packets"));
            double seconds = (System.nanoTime() - t) / 1e9;
            Metrics tr = Metrics.evaluate(model, train), te = Metrics.evaluate(model, test);
            r.printf(Locale.ROOT, "%d,%s,%s,%s,%s,%s,%.6f,%.6f,%.6f,%.6f,%.6f,%d,%d,%.3f,%.2f%n",
                    seed, sc, names[i], folds > 1 ? String.valueOf(i == best) : "",
                    folds > 1 ? String.format(Locale.ROOT, "%.6f", cv[i][0]) : "",
                    folds > 1 ? String.format(Locale.ROOT, "%.6f", cv[i][1]) : "",
                    tr.flowAccuracy, te.flowAccuracy, te.macroF1, te.firstGroupAccuracy,
                    te.statusAccuracy, te.flows, te.classes, seconds, te.inferenceMicros);
            r.flush();
            pc.print(te.perClassCsv(seed + "," + sc + "," + names[i]));
            pc.flush();
            System.out.printf(Locale.ROOT, "seed %d scenario %s %-10s test acc %.4f macro-F1 %.4f%n",
                    seed, sc, names[i], te.flowAccuracy, te.macroF1);
            if (java.util.Arrays.asList(o.get("save-model").split(",")).contains(names[i] + ":" + sc))
                model.save(new File(out, "model-" + names[i] + "-" + sc + "-seed" + seed + ".bin"));
        }
    }
}
