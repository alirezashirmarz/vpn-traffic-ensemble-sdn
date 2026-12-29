package org.vpnensemble.core;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Writes a small, payload-free copy of labelled captures.
 *
 * <pre>SampleCaptures manifest.csv outDir flowsPerCapture [maxPacketsPerFlow=0] [seed=1]
 *   [idleTimeoutSeconds=600] [seconds=0]</pre>
 *
 * Picks flows at random among those with at least ten packets (0 = keep all of them, -1 = keep
 * short flows too), and keeps
 * only their IPv4 and transport headers and capture times. Lengths are read from headers, so
 * {@link ExtractFeatures} gives the same values for a kept packet as on the original file.
 * With {@code seconds} above zero, only that much time from the start of each capture is read.
 */
public final class SampleCaptures {
    private SampleCaptures() { }

    /** Numbers flows exactly as ExtractFeatures does. */
    private static final class Tracker {
        private static final class State { int id; double last; }

        final Map<FlowKey, State> active = new HashMap<>();
        final double idle;
        int flows;

        Tracker(double idle) { this.idle = idle; }

        int flowOf(PacketRecord p) {
            State s = active.get(FlowKey.of(p));
            if (s == null || p.time - s.last > idle) {
                s = new State();
                s.id = flows++;
                active.put(FlowKey.of(p), s);
            }
            s.last = p.time;
            return s.id;
        }
    }

    public static void main(String[] a) throws Exception {
        if (a.length < 3) throw new IllegalArgumentException(
                "usage: manifest.csv outDir flowsPerCapture [maxPacketsPerFlow] [seed] [idle] [seconds]");
        File manifest = new File(a[0]).getAbsoluteFile(), out = new File(a[1]);
        int flows = Integer.parseInt(a[2]);
        int maxPackets = a.length > 3 ? Integer.parseInt(a[3]) : 0;
        long seed = a.length > 4 ? Long.parseLong(a[4]) : 1;
        double idle = a.length > 5 ? Double.parseDouble(a[5]) : 600;
        double seconds = a.length > 6 ? Double.parseDouble(a[6]) : 0;
        out.mkdirs();
        Set<String> names = new HashSet<>();
        try (BufferedReader r = new BufferedReader(new FileReader(manifest));
             PrintWriter m = new PrintWriter(new File(out, "manifest.csv"), "UTF-8")) {
            if (!"path,vpn,app".equals(r.readLine()))
                throw new IllegalArgumentException("manifest header must be: path,vpn,app");
            m.println("path,vpn,app");
            for (String line; (line = r.readLine()) != null; ) {
                if (line.trim().isEmpty()) continue;
                String[] c = line.trim().split(",");
                File in = new File(c[0]);
                if (!in.isAbsolute()) in = new File(manifest.getParentFile(), c[0]);
                String name = in.getName().replaceFirst("\\.pcapng$", ".pcap");
                if (!names.add(name)) throw new IllegalArgumentException("two captures named " + name);
                File target = new File(out, name);
                if (target.getCanonicalFile().equals(in.getCanonicalFile()))
                    throw new IllegalArgumentException("outDir would overwrite " + in);
                if (sample(in, target, flows, maxPackets, seed ^ name.hashCode(), idle, seconds))
                    m.println(name + "," + c[1] + "," + c[2]);
            }
        }
    }

    static boolean sample(File in, File out, int flows, int maxPackets, long seed,
                                  double idle, double seconds) throws Exception {
        List<Integer> sizes = new ArrayList<>();
        try (PcapReader r = new PcapReader(in)) {
            Tracker t = new Tracker(idle);
            double start = Double.NaN;
            for (PacketRecord p; (p = r.next()) != null; ) {
                if (Double.isNaN(start)) start = p.time;
                if (seconds > 0 && p.time - start > seconds) break;
                int id = t.flowOf(p);
                if (id == sizes.size()) sizes.add(0);
                sizes.set(id, sizes.get(id) + 1);
            }
        }
        List<Integer> usable = new ArrayList<>();
        for (int i = 0; i < sizes.size(); i++)
            if (flows < 0 || sizes.get(i) >= GroupFeatures.GROUP_SIZE) usable.add(i);
        int total = usable.size();
        if (total == 0) {
            System.out.println(in.getName() + ": no flow with ten packets, left out");
            return false;
        }
        Collections.shuffle(usable, new Random(seed));
        Set<Integer> chosen = new HashSet<>(
                flows > 0 && flows < total ? usable.subList(0, flows) : usable);
        long written = 0;
        try (PcapReader r = new PcapReader(in);
             DataOutputStream o = new DataOutputStream(
                     new BufferedOutputStream(new FileOutputStream(out)))) {
            o.writeInt(0xa1b2c3d4);
            o.writeInt(0x00020004);
            o.writeLong(0);
            o.writeInt(65535);
            o.writeInt(1);
            Tracker t = new Tracker(idle);
            int[] kept = new int[sizes.size()];
            double start = Double.NaN;
            for (PacketRecord p; (p = r.next()) != null; ) {
                if (Double.isNaN(start)) start = p.time;
                if (seconds > 0 && p.time - start > seconds) break;
                int id = t.flowOf(p);
                if (!chosen.contains(id) || (maxPackets > 0 && kept[id] >= maxPackets)) continue;
                kept[id]++;
                written++;
                int ip = r.ipOffset, ihl = (r.frame[ip] & 0xf) * 4;
                int transport = p.protocol == 6 ? (r.frame[ip + ihl + 12] >> 4 & 0xf) * 4 : 8;
                int headers = Math.min(ihl + transport, r.frame.length - ip);
                long micros = Math.round(p.time * 1e6);
                o.writeInt((int) (micros / 1_000_000));
                o.writeInt((int) (micros % 1_000_000));
                o.writeInt(14 + headers);
                o.writeInt(14 + p.ipLength);
                o.write(new byte[12]); // MAC addresses are not kept
                o.writeShort(0x0800);
                o.write(r.frame, ip, headers);
            }
        }
        System.out.printf(Locale.ROOT, "%s: kept %d of %d usable flows, %d packets, %.1f MB -> %.1f MB%n",
                in.getName(), chosen.size(), total, written, in.length() / 1e6, out.length() / 1e6);
        return true;
    }
}
