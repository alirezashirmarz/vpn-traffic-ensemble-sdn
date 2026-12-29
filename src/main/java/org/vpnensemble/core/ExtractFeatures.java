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
 * <pre>ExtractFeatures manifest.csv outDir [idleTimeoutSeconds=600] [packets=10] [minPackets=0]</pre>
 *
 * The manifest has a header and the columns {@code path,vpn,app}; relative paths are resolved
 * against the manifest. Writes groups.csv (features) and flows.csv (5-tuples and labels, used to
 * score online decisions). An incomplete last group is dropped and counted. sequences.csv holds
 * signed lengths and gaps of the first ten packets of each flow.
 *
 * <p>With {@code minPackets} above zero, only the first group of flows with at least that many
 * packets is written. This gives the same flows for every group size, to compare group sizes.
 */
public final class ExtractFeatures {
    private ExtractFeatures() { }

    /** Seconds between the last observed packet and an active rule, for the "treated" columns. */
    private static final double[] DELAYS = {0, 0.01, 0.1};
    private static int size = GroupFeatures.GROUP_SIZE, minPackets;

    private static final class Flow {
        String id;
        FlowKey key;
        PacketRecord initiator;
        double last;
        int packets, groups;
        long bytes;
        double decided = Double.NaN;
        final long[] late = new long[2 * DELAYS.length];
        final StringBuilder sequence = new StringBuilder();
        String firstGroup;
        List<PacketRecord> pending = new ArrayList<>(GroupFeatures.GROUP_SIZE);
    }

    public static void main(String[] a) throws Exception {
        if (a.length < 2) throw new IllegalArgumentException("usage: manifest.csv outDir [idle]");
        File manifest = new File(a[0]).getAbsoluteFile(), out = new File(a[1]);
        double idle = a.length > 2 ? Double.parseDouble(a[2]) : 600;
        size = a.length > 3 ? Integer.parseInt(a[3]) : GroupFeatures.GROUP_SIZE;
        minPackets = a.length > 4 ? Integer.parseInt(a[4]) : 0;
        if (size < 2 || (minPackets > 0 && minPackets < size))
            throw new IllegalArgumentException("need 2 <= packets <= minPackets");
        out.mkdirs();
        try (BufferedReader r = new BufferedReader(new FileReader(manifest));
             PrintWriter g = new PrintWriter(new File(out, "groups.csv"), "UTF-8");
             PrintWriter f = new PrintWriter(new File(out, "flows.csv"), "UTF-8");
             PrintWriter q = new PrintWriter(new File(out, "sequences.csv"), "UTF-8")) {
            StringBuilder names = new StringBuilder("capture,flow_id,vpn,app");
            for (int i = 0; i < size; i++) names.append(",len").append(i).append(",gap").append(i);
            q.println(names);
            g.println("capture,flow_id,group,vpn,app," + String.join(",", GroupFeatures.NAMES));
            f.println("capture,flow_id,flow_key,vpn,app,packets,groups,bytes,packets_0ms,"
                    + "bytes_0ms,packets_10ms,bytes_10ms,packets_100ms,bytes_100ms");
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
                extract(pcap, c[0], c[1] + "," + c[2], idle, g, f, q);
            }
        }
    }

    private static void extract(File pcap, String capture, String label, double idle,
                                PrintWriter g, PrintWriter f, PrintWriter q) throws Exception {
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
                if (flow.packets < size) {
                    boolean fwd = p.srcIp == flow.initiator.srcIp && p.srcPort == flow.initiator.srcPort;
                    flow.sequence.append(',').append(fwd ? p.ipLength : -p.ipLength).append(',')
                        .append((float) (flow.packets == 0 ? 0 : Math.max(0, p.time - flow.last)));
                }
                for (int i = 0; i < DELAYS.length; i++)
                    if (p.time > flow.decided + DELAYS[i]) {
                        flow.late[2 * i]++;
                        flow.late[2 * i + 1] += p.ipLength;
                    }
                flow.last = p.time;
                flow.bytes += p.ipLength;
                flow.packets++;
                if (flow.packets == size) flow.decided = p.time;
                if (minPackets > 0 && flow.packets > size) continue;
                flow.pending.add(p);
                if (flow.pending.size() == size) {
                    double[] x = GroupFeatures.compute(flow.pending, flow.initiator);
                    StringBuilder s = new StringBuilder(512);
                    s.append(capture).append(',').append(flow.id).append(',')
                     .append(flow.groups++).append(',').append(label);
                    for (double v : x) s.append(',').append((float) v);
                    if (minPackets > 0) flow.firstGroup = s.toString();
                    else {
                        g.println(s);
                        groups++;
                    }
                    flow.pending.clear();
                }
            }
            done.addAll(active.values());
            int withoutGroup = 0;
            for (Flow w : done) {
                if (minPackets > 0) {
                    if (w.packets < minPackets) continue;
                    g.println(w.firstGroup);
                    groups++;
                }
                dropped += w.pending.size();
                if (w.packets >= size) q.println(capture + "," + w.id + "," + label + w.sequence);
                StringBuilder late = new StringBuilder();
                for (long v : w.late) late.append(',').append(v);
                if (w.groups == 0) withoutGroup++;
                f.println(capture + "," + w.id + "," + w.key + "," + label + "," + w.packets + ","
                        + w.groups + "," + w.bytes + late);
            }
            System.out.printf(Locale.ROOT, "%s [%s]: frames=%d non-TCP/UDP-IPv4=%d flows=%d "
                    + "flows-too-short=%d groups=%d packets-in-incomplete-groups=%d%s%n", capture,
                    label, in.framesRead, in.framesSkipped, flows, withoutGroup, groups, dropped,
                    in.truncated ? " (file truncated)" : "");
        }
    }
}
