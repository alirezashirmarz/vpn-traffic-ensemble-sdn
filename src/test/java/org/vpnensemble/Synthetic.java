package org.vpnensemble;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.util.Random;
import org.vpnensemble.core.Labels;

/** Artificial captures for testing the software. Scores on them say nothing about real traffic. */
public final class Synthetic {
    private Synthetic() { }

    public static void main(String[] a) throws Exception { write(new File(a[0]), 3, 15); }

    public static File write(File dir, int captures, int flows) throws Exception {
        dir.mkdirs();
        File manifest = new File(dir, "manifest.csv");
        try (PrintWriter m = new PrintWriter(manifest, "UTF-8")) {
            m.println("path,vpn,app");
            for (int c = 0; c < 14; c++)
                for (int k = 0; k < captures; k++) {
                    String name = Labels.JOINT[c] + "-" + k + ".pcap";
                    capture(new File(dir, name), c, c * 100 + k, flows);
                    m.println(name + "," + Labels.VPN[c / 7] + "," + Labels.APPS[c % 7]);
                }
        }
        return manifest;
    }

    private static void capture(File f, int c, int id, int flows) throws Exception {
        Random r = new Random(id);
        try (DataOutputStream o = new DataOutputStream(new FileOutputStream(f))) {
            o.writeInt(0xa1b2c3d4);
            o.writeInt(0x00020004);
            o.writeLong(0);
            o.writeInt(65535);
            o.writeInt(1);
            double t = 1000;
            for (int i = 0; i < flows; i++) {
                int packets = 15 + r.nextInt(40);
                for (int p = 0; p < packets; p++) {
                    t += -Math.log(1 - r.nextDouble()) * 0.002 * (1 + c % 7);
                    boolean fwd = p == 0 || r.nextDouble() < 0.3 + 0.05 * (c % 7);
                    int payload = (int) Math.max(1, 100 + 150 * (c % 7) + (c / 7) * 60
                            + r.nextGaussian() * 80);
                    byte[] b = frame(0x0a000001 + id, 0xc0a80001, 20000 + i, 443, fwd, payload);
                    o.writeInt((int) t);
                    o.writeInt((int) ((t - (int) t) * 1e6));
                    o.writeInt(54); // headers only, like a snap length
                    o.writeInt(b.length);
                    o.write(b, 0, 54);
                }
            }
        }
    }

    /** Ethernet + IPv4 + TCP. */
    public static byte[] frame(int client, int server, int cport, int sport, boolean fwd, int payload) {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(54 + payload);
        b.putShort(12, (short) 0x0800);
        b.put(14, (byte) 0x45);
        b.putShort(16, (short) (40 + payload));
        b.put(22, (byte) 64);
        b.put(23, (byte) 6);
        b.putInt(26, fwd ? client : server);
        b.putInt(30, fwd ? server : client);
        b.putShort(34, (short) (fwd ? cport : sport));
        b.putShort(36, (short) (fwd ? sport : cport));
        b.put(46, (byte) 0x50);
        b.put(47, (byte) 0x18);
        return b.array();
    }
}
