package org.vpnensemble.ml;

import java.util.List;
import org.vpnensemble.core.Labels;
import org.vpnensemble.ml.GroupTable.Flow;

/** Scores final joint labels. Nothing here multiplies stage-wise scores. */
public final class Metrics {
    /** Rows are true classes, columns predictions; each flow contributes a total weight of 1. */
    public final double[][] confusion = new double[14][14];
    /** Group correctness averaged within each flow, then over flows (paper, Eqs. 5-6). */
    public double flowAccuracy;
    /** One decision per flow from its first ten packets: what the controller does. */
    public double firstGroupAccuracy;
    /** Unweighted mean F1 over the classes present in the evaluated flows. */
    public double macroF1;
    /** Accuracy of the VPN/non-VPN part of the final label, averaged like flowAccuracy. */
    public double statusAccuracy;
    public int flows, classes;
    /** Mean wall-clock time of one classify call, in microseconds. */
    public double inferenceMicros;

    public static Metrics evaluate(TrafficModel model, List<Flow> flows) throws Exception {
        if (flows.isEmpty()) throw new IllegalArgumentException("no flows to evaluate");
        Metrics m = new Metrics();
        m.flows = flows.size();
        for (int i = 0; i < 200; i++) model.classify(flows.get(i % flows.size()).groups.get(0));
        long nanos = 0, calls = 0;
        for (Flow f : flows) {
            double w = 1.0 / f.groups.size();
            for (int g = 0; g < f.groups.size(); g++) {
                long t = System.nanoTime();
                int y = model.classify(f.groups.get(g));
                nanos += System.nanoTime() - t;
                calls++;
                m.confusion[f.joint()][y] += w;
                if (y == f.joint()) m.flowAccuracy += w;
                if (y / 7 == f.vpn) m.statusAccuracy += w;
                if (g == 0 && y == f.joint()) m.firstGroupAccuracy++;
            }
        }
        m.flowAccuracy /= flows.size();
        m.statusAccuracy /= flows.size();
        m.firstGroupAccuracy /= flows.size();
        m.inferenceMicros = nanos / 1e3 / calls;
        for (int c = 0; c < 14; c++) {
            if (m.support(c) == 0) continue;
            m.classes++;
            m.macroF1 += m.f1(c);
        }
        m.macroF1 /= m.classes;
        return m;
    }

    public double support(int c) {
        double s = 0;
        for (double v : confusion[c]) s += v;
        return s;
    }

    public double precision(int c) {
        double s = 0;
        for (double[] row : confusion) s += row[c];
        return s == 0 ? 0 : confusion[c][c] / s;
    }

    public double recall(int c) {
        double s = support(c);
        return s == 0 ? 0 : confusion[c][c] / s;
    }

    public double f1(int c) {
        double p = precision(c), r = recall(c);
        return p + r == 0 ? 0 : 2 * p * r / (p + r);
    }

    public String perClassCsv(String prefix) {
        StringBuilder s = new StringBuilder();
        for (int c = 0; c < 14; c++)
            if (support(c) > 0)
                s.append(String.format(java.util.Locale.ROOT, "%s,%s,%.0f,%.6f,%.6f,%.6f%n", prefix,
                        Labels.JOINT[c], support(c), precision(c), recall(c), f1(c)));
        return s.toString();
    }
}
