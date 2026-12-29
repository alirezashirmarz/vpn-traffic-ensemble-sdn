package org.vpnensemble.core;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns labelled captures into ten-packet groups.
 *
 * <pre>ExtractFeatures manifest.csv outDir [idleTimeoutSeconds=600]</pre>
 *
 * The manifest has a header and the columns {@code path,vpn,app}; relative paths are resolved
 * against the manifest. Writes groups.csv (features) and flows.csv (5-tuples and labels, used to
 * score online decisions). An incomplete last group is dropped and counted.
 */
public final class ExtractFeatures {
    private ExtractFeatures() { }

    private static final class Flow {
        String id;
        FlowKey key;
        PacketRecord initiator;
        double last;
        int packets, groups;
        List<PacketRecord> pending = new ArrayList<>(GroupFeatures.GROUP_SIZE);
    }

    public static void main(String[] a) throws Exception {
        if (a.length < 2) throw new IllegalArgumentException("usage: manifest.csv outDir [idle]");
        File manifest = new File(a[0]).getAbsoluteFile(), out = new File(a[1]);
        double idle = a.length > 2 ? Double.parseDouble(a[2]) : 600;
        out.mkdirs();
        try (BufferedReader r = new BufferedReader(new FileReader(manifest));
             PrintWriter g = new PrintWriter(new File(out, "groups.csv"), "UTF-8");
             PrintWriter f = new PrintWriter(new File(out, "flows.csv"), "UTF-8")) {
            g.println("capture,flow_id,group,vpn,app," + String.join(",", GroupFeatures.NAMES));
            f.println("capture,flow_id,flow_key,vpn,app,packets,groups");
            String line = r.readLine();
            if (line == null || !line.trim().equals("path,vpn,app"))
                throw new IllegalArgumentException("manifest header must be: path,vpn,app");
            while ((line = r.readLine()) != null) {
                if (line.trim().isEmpty()) continue;
                String[] c = line.trim().split(",");
                if (c.length != 3) throw new IllegalArgumentException("bad manifest row: " + line);
                Labels.index(Labels.VPN, c[1]);
                Labels.index(Labels.APPS, c[2]);
                File pcap = new File(c[0]);
                if (!pcap.isAbsolute()) pcap = new File(manifest.getParentFile(), c[0]);
                extract(pcap, c[0], c[1] + "," + c[2], idle, g, f);
            }
        }
    }

    private static void extract(File pcap, String capture, String label, double idle,
                                PrintWriter g, PrintWriter f) throws Exception {
        Map<FlowKey, Flow> active = new HashMap<>();
        int flows = 0;
        long groups = 0, dropped = 0;
        List<Flow> done = new ArrayList<>();
        try (PcapReader in = new PcapReader(pcap)) {
            for (PacketRecord p; (p = in.next()) != null; ) {
                FlowKey k = FlowKey.of(p);
                Flow flow = active.get(k);
                if (flow == null || p.time - flow.last > idle) {
                    if (flow != null) done.add(flow);
                    flow = new Flow();
                    flow.key = k;
                    flow.id = capture + "#" + flows++;
                    flow.initiator = p;
                    active.put(k, flow);
                }
                flow.last = p.time;
                flow.packets++;
                flow.pending.add(p);
                if (flow.pending.size() == GroupFeatures.GROUP_SIZE) {
                    double[] x = GroupFeatures.compute(flow.pending, flow.initiator);
                    StringBuilder s = new StringBuilder(512);
                    s.append(capture).append(',').append(flow.id).append(',')
                     .append(flow.groups++).append(',').append(label);
                    for (double v : x) s.append(',').append((float) v);
                    g.println(s);
                    flow.pending.clear();
                    groups++;
                }
            }
            done.addAll(active.values());
            int withoutGroup = 0;
            for (Flow w : done) {
                dropped += w.pending.size();
                if (w.groups == 0) withoutGroup++;
                f.println(capture + "," + w.id + "," + w.key + "," + label + "," + w.packets + ","
                        + w.groups);
            }
            System.out.printf(Locale.ROOT, "%s [%s]: frames=%d non-TCP/UDP-IPv4=%d flows=%d "
                    + "flows<10pkts=%d groups=%d packets-in-incomplete-groups=%d%s%n", capture,
                    label, in.framesRead, in.framesSkipped, flows, withoutGroup, groups, dropped,
                    in.truncated ? " (file truncated)" : "");
        }
    }
}
