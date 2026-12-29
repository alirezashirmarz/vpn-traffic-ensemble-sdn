package org.vpnensemble.ml;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.vpnensemble.core.GroupFeatures;
import org.vpnensemble.core.Labels;
import org.vpnensemble.ml.GroupTable.Flow;
import weka.classifiers.Classifier;
import weka.core.Attribute;
import weka.core.DenseInstance;
import weka.core.Instances;

/**
 * A trained model that maps a feature vector to one of the 14 joint labels.
 *
 * <p>Scenario A: tunnel status first, then the application model of the <em>predicted</em> branch.
 * Scenario B: one direct 14-class model. Not thread-safe.
 */
public final class TrafficModel implements Serializable {
    private static final long serialVersionUID = 2L;

    public enum Scenario { A, B }

    public final Scenario scenario;
    public final String algorithm;
    /** Packets per decision that the training features were computed from. */
    public int packets = GroupFeatures.GROUP_SIZE;
    private final String[] featureNames = GroupFeatures.NAMES;
    /** A: {status, non-VPN applications, VPN applications}; B: {joint}. */
    private final Classifier[] models;
    private final Instances[] headers;

    private TrafficModel(Scenario s, String algorithm, int n) {
        scenario = s;
        this.algorithm = algorithm;
        models = new Classifier[n];
        headers = new Instances[n];
    }

    public static TrafficModel train(Scenario s, String algorithm, ModelFactory factory,
                                     List<Flow> flows, int seed) throws Exception {
        if (s == Scenario.B) {
            TrafficModel m = new TrafficModel(s, algorithm, 1);
            Instances d = header(Labels.JOINT);
            for (Flow f : flows) add(d, f, f.joint());
            m.fit(0, factory.create(algorithm, true, seed), d);
            return m;
        }
        TrafficModel m = new TrafficModel(s, algorithm, 3);
        Instances status = header(Labels.VPN);
        Instances[] apps = {header(Labels.APPS), header(Labels.APPS)};
        for (Flow f : flows) {
            add(status, f, f.vpn);
            add(apps[f.vpn], f, f.app);
        }
        m.fit(0, factory.create(algorithm, false, seed), status); // class weights in A2 and B only
        m.fit(1, factory.create(algorithm, true, seed), apps[0]);
        m.fit(2, factory.create(algorithm, true, seed), apps[1]);
        return m;
    }

    private void fit(int i, Classifier c, Instances d) throws Exception {
        if (d.isEmpty()) throw new IllegalArgumentException("no training data for stage " + i);
        c.buildClassifier(d);
        models[i] = c;
        headers[i] = new Instances(d, 0);
    }

    /** Index into {@link Labels#JOINT}. */
    public int classify(double[] features) throws Exception {
        int first = stage(0, features);
        return scenario == Scenario.B ? first : Labels.joint(first, stage(1 + first, features));
    }

    private int stage(int i, double[] features) throws Exception {
        DenseInstance x = new DenseInstance(1, Arrays.copyOf(features, features.length + 1));
        x.setDataset(headers[i]);
        x.setClassMissing();
        double[] p = models[i].distributionForInstance(x);
        int best = 0;
        for (int k = 1; k < p.length; k++) if (p[k] > p[best]) best = k;
        return best;
    }

    private static Instances header(String[] classes) {
        ArrayList<Attribute> a = new ArrayList<>();
        for (String n : GroupFeatures.NAMES) a.add(new Attribute(n));
        a.add(new Attribute("class", Arrays.asList(classes)));
        Instances d = new Instances("traffic", a, 0);
        d.setClassIndex(a.size() - 1);
        return d;
    }

    private static void add(Instances d, Flow f, int label) {
        for (double[] g : f.groups) {
            double[] x = Arrays.copyOf(g, g.length + 1);
            x[g.length] = label;
            d.add(new DenseInstance(1, x));
        }
    }

    public void save(File f) throws Exception {
        try (ObjectOutputStream o = new ObjectOutputStream(
                new BufferedOutputStream(new FileOutputStream(f)))) {
            o.writeObject(this);
        }
    }

    /** Only load model files you produced: Java deserialization runs code from the file. */
    public static TrafficModel load(File f) throws Exception {
        try (ObjectInputStream i = new ObjectInputStream(
                new BufferedInputStream(new FileInputStream(f)))) {
            TrafficModel m = (TrafficModel) i.readObject();
            if (!Arrays.equals(m.featureNames, GroupFeatures.NAMES))
                throw new IllegalStateException(f + " was trained with a different feature set");
            return m;
        }
    }
}
