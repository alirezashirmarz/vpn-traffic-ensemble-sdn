package org.vpnensemble.core;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/** Minimal streaming reader for classic pcap and pcapng (ISCXVPN2016 contains both). */
public final class PcapReader implements Closeable {
    private static final int MAX_BLOCK = 64 << 20;

    private final DataInputStream in;
    private final boolean ng;
    private ByteOrder order;
    private double tick;                                     // classic only
    private int link;                                        // classic only
    private final List<double[]> interfaces = new ArrayList<>(); // {linktype, tick}
    public long framesRead, framesSkipped;
    /** Raw bytes behind the last returned packet, and where its IPv4 header starts. */
    public byte[] frame;
    public int ipOffset;
    /** True if the file ended in the middle of a record. */
    public boolean truncated;

    public PcapReader(File f) throws IOException {
        in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 1 << 20));
        int magic = in.readInt();
        if (magic == 0x0a0d0d0a) {
            ng = true;
            readSectionHeader();
            return;
        }
        ng = false;
        switch (magic) {
            case 0xa1b2c3d4: order = ByteOrder.BIG_ENDIAN; tick = 1e-6; break;
            case 0xd4c3b2a1: order = ByteOrder.LITTLE_ENDIAN; tick = 1e-6; break;
            case 0xa1b23c4d: order = ByteOrder.BIG_ENDIAN; tick = 1e-9; break;
            case 0x4d3cb2a1: order = ByteOrder.LITTLE_ENDIAN; tick = 1e-9; break;
            default:
                in.close();
                throw new IOException("Not a pcap/pcapng file: " + f);
        }
        link = read(20).getInt(16) & 0xffff;
    }

    /** Next IPv4 TCP/UDP packet, or null at end of file. */
    public PacketRecord next() throws IOException {
        try {
            while (true) {
                PacketRecord p = ng ? nextNg() : nextClassic();
                if (p != null) return p;
            }
        } catch (EndOfCapture e) {
            return null;
        } catch (EOFException e) {
            truncated = true;
            return null;
        }
    }

    private PacketRecord nextClassic() throws IOException {
        ByteBuffer h = read(4, true);
        long sec = h.getInt(0) & 0xffffffffL;
        h = read(12);
        double time = sec + (h.getInt(0) & 0xffffffffL) * tick;
        int captured = h.getInt(4);
        return decode(read(captured).array(), 0, captured, link, time);
    }

    private PacketRecord nextNg() throws IOException {
        int type = read(4, true).getInt(0);
        if (type == 0x0a0d0d0a) {
            readSectionHeader();
            return null;
        }
        int bodyLen = read(4).getInt(0) - 12;
        ByteBuffer b = read(bodyLen);
        read(4);
        if (type == 1) {
            interfaces.add(new double[] {b.getShort(0) & 0xffff, tickOf(b)});
        } else if (type == 6) {
            double[] itf = interfaces.get(b.getInt(0));
            long units = (b.getInt(4) & 0xffffffffL) << 32 | (b.getInt(8) & 0xffffffffL);
            int captured = b.getInt(12);
            return decode(b.array(), 20, 20 + captured, (int) itf[0], units * itf[1]);
        } else if (type == 2 || type == 3) {
            framesRead++;       // obsolete / timestamp-less packet blocks: counted, not used
            framesSkipped++;
        }
        return null;
    }

    private static double tickOf(ByteBuffer b) {
        for (int i = 8; i + 4 <= b.limit(); ) {
            int code = b.getShort(i) & 0xffff, len = b.getShort(i + 2) & 0xffff;
            if (code == 0) break;
            if (code == 9 && len >= 1) {
                int r = b.get(i + 4);
                return (r & 0x80) != 0 ? Math.pow(2, -(r & 0x7f)) : Math.pow(10, -r);
            }
            i += 4 + (len + 3) / 4 * 4;
        }
        return 1e-6;
    }

    /** Called with the block type already consumed. */
    private void readSectionHeader() throws IOException {
        order = ByteOrder.BIG_ENDIAN;
        ByteBuffer h = read(8);
        if (h.getInt(4) == 0x4d3c2b1a) order = ByteOrder.LITTLE_ENDIAN;
        else if (h.getInt(4) != 0x1a2b3c4d) throw new IOException("Bad pcapng byte-order magic");
        h.order(order);
        read(h.getInt(0) - 12);
        interfaces.clear();
    }

    private PacketRecord decode(byte[] b, int off, int end, int linkType, double time) {
        framesRead++;
        int ip = -1;
        switch (linkType) {
            case 1: // Ethernet, with optional VLAN tags
                int t = off + 12;
                while (t + 2 <= end && (PacketRecord.u16(b, t) == 0x8100
                        || PacketRecord.u16(b, t) == 0x88a8)) t += 4;
                if (t + 2 <= end && PacketRecord.u16(b, t) == 0x0800) ip = t + 2;
                break;
            case 0:             // BSD loopback
                ip = off + 4;
                break;
            case 12: case 14: case 101: case 228: // raw IP, as captured on tun interfaces
                ip = off;
                break;
            case 113:           // Linux cooked
                ip = off + 16;
                break;
            default:
                break;
        }
        PacketRecord p = ip < 0 ? null : PacketRecord.parseIpv4(b, ip, end, time);
        if (p == null) framesSkipped++;
        frame = b;
        ipOffset = ip;
        return p;
    }

    private ByteBuffer read(int n) throws IOException { return read(n, false); }

    private ByteBuffer read(int n, boolean recordStart) throws IOException {
        if (n < 0 || n > MAX_BLOCK) throw new IOException("Corrupt record length " + n);
        byte[] b = new byte[n];
        int first = 0;
        if (recordStart) {
            int c = in.read();
            if (c < 0) throw new EndOfCapture();
            b[0] = (byte) c;
            first = 1;
        }
        in.readFully(b, first, n - first);
        return ByteBuffer.wrap(b).order(order);
    }

    @Override public void close() throws IOException { in.close(); }

    private static final class EndOfCapture extends IOException {
        private static final long serialVersionUID = 1L;
    }
}
