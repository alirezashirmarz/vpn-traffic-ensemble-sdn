package org.vpnensemble.ml;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.vpnensemble.core.GroupFeatures;
import org.vpnensemble.core.Labels;

/** groups.csv in memory, one entry per flow so that a flow can never be split. */
public final class GroupTable {
    public static final class Flow {
        public final String id, capture;
        public final int vpn, app;
        /** Feature vectors in time order; index 0 is the group a controller would see. */
        public List<double[]> groups = new ArrayList<>();

        Flow(String id, String capture, int vpn, int app) {
            this.id = id;
            this.capture = capture;
            this.vpn = vpn;
            this.app = app;
        }

        public int joint() { return Labels.joint(vpn, app); }
    }

    private GroupTable() { }

    /**
     * @param maxGroups keep at most this many groups per flow (0 = all), evenly spaced and always
     *                  including the first, so that a few bulk transfers do not dominate training
     */
    public static List<Flow> load(File csv, int maxGroups) throws IOException {
        Map<String, Flow> flows = new LinkedHashMap<>();
        try (BufferedReader r = new BufferedReader(new FileReader(csv))) {
            String expected = "capture,flow_id,group,vpn,app," + String.join(",", GroupFeatures.NAMES);
            if (!expected.equals(r.readLine()))
                throw new IOException(csv + ": header does not match this version's features");
            for (String line; (line = r.readLine()) != null; ) {
                String[] c = line.split(",");
                Flow f = flows.get(c[1]);
                if (f == null) {
                    f = new Flow(c[1], c[0], Labels.index(Labels.VPN, c[3]),
                            Labels.index(Labels.APPS, c[4]));
                    flows.put(c[1], f);
                }
                if (Integer.parseInt(c[2]) != f.groups.size())
                    throw new IOException("groups out of order in " + c[1]);
                double[] x = new double[GroupFeatures.NAMES.length];
                for (int i = 0; i < x.length; i++) x[i] = Double.parseDouble(c[5 + i]);
                f.groups.add(x);
            }
        }
        for (Flow f : flows.values()) {
            int n = f.groups.size();
            if (maxGroups <= 0 || n <= maxGroups) continue;
            List<double[]> kept = new ArrayList<>(maxGroups);
            for (int i = 0; i < maxGroups; i++) kept.add(f.groups.get((int) ((long) i * n / maxGroups)));
            f.groups = kept;
        }
        return new ArrayList<>(flows.values());
    }

    /**
     * Makes every group a flow of its own, so that a split can put groups of one real flow on both
     * sides. This is a flawed protocol, provided only to measure how much it inflates scores.
     */
    public static List<Flow> separateGroups(List<Flow> flows) {
        List<Flow> r = new ArrayList<>();
        for (Flow f : flows)
            for (int i = 0; i < f.groups.size(); i++) {
                Flow g = new Flow(f.id + "/" + i, f.capture, f.vpn, f.app);
                g.groups.add(f.groups.get(i));
                r.add(g);
            }
        return r;
    }
}
