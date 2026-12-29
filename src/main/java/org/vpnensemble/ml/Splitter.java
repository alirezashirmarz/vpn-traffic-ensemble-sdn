package org.vpnensemble.ml;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import org.vpnensemble.core.Labels;
import org.vpnensemble.ml.GroupTable.Flow;

/** Class-stratified partitions whose indivisible unit is a flow or a whole capture file. */
public final class Splitter {
    public enum Unit { FLOW, CAPTURE }

    private Splitter() { }

    /** Units of each joint class, shuffled. Independent of the order of the input. */
    private static Map<Integer, List<List<Flow>>> units(List<Flow> flows, Unit unit, long seed) {
        Map<Integer, Map<String, List<Flow>>> byClass = new TreeMap<>();
        for (Flow f : flows) {
            String name = unit == Unit.FLOW ? f.id : f.capture;
            byClass.computeIfAbsent(f.joint(), k -> new TreeMap<>())
                   .computeIfAbsent(name, k -> new ArrayList<>()).add(f);
        }
        Random random = new Random(seed);
        Map<Integer, List<List<Flow>>> result = new TreeMap<>();
        for (Map.Entry<Integer, Map<String, List<Flow>>> e : byClass.entrySet()) {
            List<List<Flow>> u = new ArrayList<>(e.getValue().values());
            Collections.shuffle(u, random);
            result.put(e.getKey(), u);
        }
        return result;
    }

    /** Returns {train, test}. A class with a single unit stays in training, with a warning. */
    public static List<List<Flow>> holdOut(List<Flow> flows, double testShare, Unit unit, long seed) {
        List<Flow> train = new ArrayList<>(), test = new ArrayList<>();
        for (Map.Entry<Integer, List<List<Flow>>> e : units(flows, unit, seed).entrySet()) {
            int n = e.getValue().size();
            int nTest = n < 2 ? 0 : Math.min(n - 1, Math.max(1, (int) Math.round(n * testShare)));
            if (nTest == 0) System.err.println("WARNING: " + Labels.JOINT[e.getKey()]
                    + " has one " + unit + " only and cannot be tested");
            for (int i = 0; i < n; i++) (i < nTest ? test : train).addAll(e.getValue().get(i));
        }
        List<List<Flow>> r = new ArrayList<>();
        r.add(train);
        r.add(test);
        return r;
    }

    public static List<List<Flow>> folds(List<Flow> flows, int k, Unit unit, long seed) {
        List<List<Flow>> r = new ArrayList<>();
        for (int i = 0; i < k; i++) r.add(new ArrayList<>());
        int next = 0;
        for (List<List<Flow>> units : units(flows, unit, seed).values())
            for (List<Flow> u : units) r.get(next++ % k).addAll(u);
        return r;
    }
}
