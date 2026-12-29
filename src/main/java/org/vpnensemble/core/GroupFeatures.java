package org.vpnensemble.core;

import java.util.List;

/**
 * Features of one group of consecutive packets. The offline extractor and the Floodlight module
 * both call {@link #compute}, so training and deployment cannot drift apart.
 *
 * <p>IP addresses, ports, protocol number and TTL are deliberately not features.
 */
public final class GroupFeatures {
    public static final int GROUP_SIZE = 10;

    private static final String[] STATS = {"min", "mean", "max", "std"};
    public static final String[] NAMES = names();

    private GroupFeatures() { }

    private static String[] names() {
        String[] n = new String[43];
        int i = 0;
        n[i++] = "duration";
        for (String s : new String[] {"fwd", "bwd"}) {
            n[i++] = s + "_packets";
            n[i++] = s + "_bytes";
            n[i++] = s + "_payload_packets";
        }
        n[i++] = "bytes_per_second";
        n[i++] = "packets_per_second";
        n[i++] = "bwd_fwd_packet_ratio";
        n[i++] = "bwd_fwd_byte_ratio";
        n[i++] = "direction_changes";
        for (String s : new String[] {"len", "fwd_len", "bwd_len", "iat", "fwd_iat", "bwd_iat"})
            for (String t : STATS) n[i++] = s + "_" + t;
        for (String s : new String[] {"fin", "syn", "rst", "psh", "ack"}) n[i++] = s + "_count";
        n[i++] = "payload_mean";
        n[i++] = "payload_std";
        if (i != n.length) throw new AssertionError(i);
        return n;
    }

    /**
     * @param group     at least two packets in arrival order; the controller uses {@link #GROUP_SIZE}
     * @param initiator first packet of the whole flow; it defines the forward direction
     */
    public static double[] compute(List<PacketRecord> group, PacketRecord initiator) {
        int n = group.size();
        if (n < 2) throw new IllegalArgumentException("group of " + n);
        Stat len = new Stat(), iat = new Stat(), payload = new Stat();
        Stat[] dLen = {new Stat(), new Stat()}, dIat = {new Stat(), new Stat()};
        int[] payloadPackets = new int[2], flags = new int[5];
        double[] last = {Double.NaN, Double.NaN};
        double previous = Double.NaN;
        int changes = 0, previousDir = -1;
        for (PacketRecord p : group) {
            int d = p.srcIp == initiator.srcIp && p.srcPort == initiator.srcPort ? 0 : 1;
            len.add(p.ipLength);
            dLen[d].add(p.ipLength);
            payload.add(p.payloadLength);
            if (p.payloadLength > 0) payloadPackets[d]++;
            // Captures can be slightly out of order; a negative gap is treated as zero.
            if (!Double.isNaN(previous)) iat.add(Math.max(0, p.time - previous));
            if (!Double.isNaN(last[d])) dIat[d].add(Math.max(0, p.time - last[d]));
            previous = p.time;
            last[d] = p.time;
            if (previousDir >= 0 && previousDir != d) changes++;
            previousDir = d;
            for (int f = 0; f < 5; f++) if ((p.tcpFlags >> f & 1) != 0) flags[f]++;
        }
        double duration = iat.sum;
        double rateBase = Math.max(duration, 1e-6);
        double[] x = new double[NAMES.length];
        int i = 0;
        x[i++] = duration;
        for (int d = 0; d < 2; d++) {
            x[i++] = dLen[d].n;
            x[i++] = dLen[d].sum;
            x[i++] = payloadPackets[d];
        }
        x[i++] = len.sum / rateBase;
        x[i++] = n / rateBase;
        x[i++] = (double) dLen[1].n / Math.max(1, dLen[0].n);
        x[i++] = dLen[1].sum / Math.max(1, dLen[0].sum);
        x[i++] = changes;
        for (Stat s : new Stat[] {len, dLen[0], dLen[1], iat, dIat[0], dIat[1]}) i = s.write(x, i);
        for (int f : flags) x[i++] = f;
        x[i++] = payload.mean();
        x[i++] = payload.std();
        return x;
    }

    private static final class Stat {
        int n;
        double sum, squares, min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;

        void add(double v) {
            n++;
            sum += v;
            squares += v * v;
            min = Math.min(min, v);
            max = Math.max(max, v);
        }

        double mean() { return n == 0 ? 0 : sum / n; }

        double std() {
            return n == 0 ? 0 : Math.sqrt(Math.max(0, squares / n - mean() * mean()));
        }

        int write(double[] x, int i) {
            x[i++] = n == 0 ? 0 : min;
            x[i++] = mean();
            x[i++] = n == 0 ? 0 : max;
            x[i++] = std();
            return i;
        }
    }
}
