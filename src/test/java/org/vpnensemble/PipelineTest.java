package org.vpnensemble;

import static org.junit.Assert.*;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.vpnensemble.core.*;
import org.vpnensemble.ml.*;
import org.vpnensemble.ml.GroupTable.Flow;
import org.vpnensemble.ml.TrafficModel.Scenario;

public class PipelineTest {
    @ClassRule public static TemporaryFolder tmp = new TemporaryFolder();
    private static List<Flow> flows;

    @BeforeClass public static void extract() throws Exception {
        File m = Synthetic.write(tmp.newFolder("pcap"), 3, 8);
        File out = tmp.newFolder("features");
        ExtractFeatures.main(new String[] {m.getPath(), out.getPath()});
        flows = GroupTable.load(new File(out, "groups.csv"), 0);
    }

    private static PacketRecord packet(double t, boolean fwd, int payload) {
        return PacketRecord.parseIpv4(Synthetic.frame(1, 2, 1000, 443, fwd, payload), 14,
                54 + payload, t);
    }

    @Test public void bothDirectionsShareAKey() {
        assertEquals(FlowKey.of(packet(0, true, 1)), FlowKey.of(packet(0, false, 1)));
    }

    @Test public void featuresMatchHandCalculation() {
        List<PacketRecord> g = new ArrayList<>();
        for (int i = 0; i < 10; i++) g.add(packet(i * 0.5, i % 2 == 0, i % 2 == 0 ? 60 : 160));
        double[] x = GroupFeatures.compute(g, g.get(0));
        List<String> n = Arrays.asList(GroupFeatures.NAMES);
        assertEquals(4.5, x[n.indexOf("duration")], 1e-9);
        assertEquals(500, x[n.indexOf("fwd_bytes")], 1e-9);
        assertEquals(1000, x[n.indexOf("bwd_bytes")], 1e-9);
        assertEquals(1500 / 4.5, x[n.indexOf("bytes_per_second")], 1e-9);
        assertEquals(9, x[n.indexOf("direction_changes")], 0);
        assertEquals(150, x[n.indexOf("len_mean")], 1e-9);
        assertEquals(50, x[n.indexOf("len_std")], 1e-9);
        assertEquals(1.0, x[n.indexOf("fwd_iat_mean")], 1e-9);
        assertEquals(10, x[n.indexOf("ack_count")], 0);
    }

    @Test public void readsPcapngWithRawIpAndNanoseconds() throws Exception {
        File f = tmp.newFile("x.pcapng");
        byte[] ip = Arrays.copyOfRange(Synthetic.frame(1, 2, 1000, 443, true, 6), 14, 60);
        try (DataOutputStream o = new DataOutputStream(new FileOutputStream(f))) {
            o.writeInt(0x0a0d0d0a); o.writeInt(28); o.writeInt(0x1a2b3c4d); o.writeInt(0x00010000);
            o.writeLong(-1); o.writeInt(28);
            o.writeInt(1); o.writeInt(32); o.writeShort(101); o.writeShort(0); o.writeInt(0);
            o.writeShort(9); o.writeShort(1); o.writeInt(9 << 24); o.writeInt(0); o.writeInt(32);
            int body = (ip.length + 3) / 4 * 4;
            o.writeInt(6); o.writeInt(32 + body); o.writeInt(0); o.writeLong(2_500_000_000L);
            o.writeInt(ip.length); o.writeInt(ip.length); o.write(ip);
            o.write(new byte[body - ip.length]); o.writeInt(32 + body);
        }
        try (PcapReader r = new PcapReader(f)) {
            PacketRecord p = r.next();
            assertEquals(2.5, p.time, 1e-9);
            assertEquals(46, p.ipLength);
            assertEquals(6, p.payloadLength);
            assertNull(r.next());
            assertFalse(r.truncated);
        }
    }

    @Test public void headerOnlySamplesKeepTheFeatures() throws Exception {
        File m = Synthetic.write(tmp.newFolder("full"), 1, 8);
        File sample = tmp.newFolder("sample"), a = tmp.newFolder("a"), b = tmp.newFolder("b");
        SampleCaptures.main(new String[] {m.getPath(), sample.getPath(), "3", "0", "1"});
        ExtractFeatures.main(new String[] {m.getPath(), a.getPath()});
        ExtractFeatures.main(new String[] {new File(sample, "manifest.csv").getPath(), b.getPath()});
        Set<String> full = new HashSet<>();
        for (Flow f : GroupTable.load(new File(a, "groups.csv"), 0)) full.add(describe(f));
        List<Flow> kept = GroupTable.load(new File(b, "groups.csv"), 0);
        assertEquals(14 * 3, kept.size());
        for (Flow f : kept) assertTrue(f.id, full.contains(describe(f)));
    }

    private static String describe(Flow f) {
        StringBuilder s = new StringBuilder().append(f.joint());
        for (double[] g : f.groups) s.append(Arrays.toString(g));
        return s.toString();
    }

    @Test public void splitsNeverShareAUnit() {
        for (Splitter.Unit u : Splitter.Unit.values()) {
            List<List<Flow>> s = Splitter.holdOut(flows, 0.2, u, 7);
            assertEquals(flows.size(), s.get(0).size() + s.get(1).size());
            Set<String> train = new HashSet<>();
            Set<Integer> tested = new HashSet<>();
            for (Flow f : s.get(0)) train.add(u == Splitter.Unit.FLOW ? f.id : f.capture);
            for (Flow f : s.get(1)) {
                assertFalse(train.contains(u == Splitter.Unit.FLOW ? f.id : f.capture));
                tested.add(f.joint());
            }
            assertEquals(14, tested.size());
            int n = 0;
            for (List<Flow> fold : Splitter.folds(s.get(0), 5, u, 7)) n += fold.size();
            assertEquals(s.get(0).size(), n);
        }
    }

    @Test public void groupSizesUseTheSameFlowsAndSplits() throws Exception {
        File m = Synthetic.write(tmp.newFolder("sizes"), 2, 10);
        List<Set<String>> tests = new ArrayList<>();
        for (int n : new int[] {3, 20}) {
            File out = tmp.newFolder("n" + n);
            ExtractFeatures.main(new String[] {m.getPath(), out.getPath(), "600", "" + n, "20"});
            List<Flow> f = GroupTable.load(new File(out, "groups.csv"), 0);
            Set<String> ids = new HashSet<>();
            for (Flow x : Splitter.holdOut(f, 0.2, Splitter.Unit.FLOW, 3).get(1)) {
                assertEquals(1, x.groups.size());
                ids.add(x.id);
            }
            tests.add(ids);
        }
        assertFalse(tests.get(0).isEmpty());
        assertEquals(tests.get(0), tests.get(1));
    }

    @Test public void treatedTrafficExcludesTheFirstTenPackets() throws Exception {
        File out = tmp.newFolder("treated");
        ExtractFeatures.main(new String[] {Synthetic.write(tmp.newFolder("t"), 1, 5).getPath(), out.getPath()});
        for (String l : java.nio.file.Files.readAllLines(new File(out, "flows.csv").toPath())) {
            String[] c = l.split(",");
            if (c[0].equals("capture")) continue;
            assertEquals(Integer.parseInt(c[5]) - 10, Integer.parseInt(c[8]));
            assertTrue(Integer.parseInt(c[10]) <= Integer.parseInt(c[8]));
        }
    }

    @Test public void blankingRemovesOneFamily() {
        int n = 0;
        for (String f : GroupFeatures.NAMES)
            for (String k : new String[] {"timing", "length", "flags", "direction"})
                if (belongs(f, k)) n++;
        assertEquals(GroupFeatures.NAMES.length, n);
    }

    private static boolean belongs(String feature, String family) {
        double[] g = new double[GroupFeatures.NAMES.length];
        Arrays.fill(g, 1);
        Flow f = GroupTable.separateGroups(flows.subList(0, 1)).get(0);
        f.groups.set(0, g);
        GroupTable.blank(Arrays.asList(f), family);
        return g[Arrays.asList(GroupFeatures.NAMES).indexOf(feature)] == 0;
    }

    @Test public void separatedGroupsKeepEveryVector() {
        int n = 0;
        for (Flow f : flows) n += f.groups.size();
        List<Flow> g = GroupTable.separateGroups(flows);
        assertEquals(n, g.size());
        for (Flow f : g) assertEquals(1, f.groups.size());
    }

    @Test public void classifyingDoesNotChangeTheModel() throws Exception {
        List<List<Flow>> s = Splitter.holdOut(flows, 0.2, Splitter.Unit.FLOW, 1);
        ModelFactory mf = new ModelFactory(23, false);
        TrafficModel m = TrafficModel.train(Scenario.B, "DT", mf, s.get(0), 1);
        double before = Metrics.evaluate(m, s.get(1)).flowAccuracy;
        double[] extreme = new double[GroupFeatures.NAMES.length];
        Arrays.fill(extreme, 1e9);
        m.classify(extreme);
        assertEquals(before, Metrics.evaluate(m, s.get(1)).flowAccuracy, 0);
    }

    @Test public void everyModelTrainsAndSurvivesSaving() throws Exception {
        List<List<Flow>> s = Splitter.holdOut(flows, 0.2, Splitter.Unit.FLOW, 1);
        for (Scenario sc : Scenario.values())
            for (String name : ModelFactory.ALL) {
                TrafficModel m = TrafficModel.train(sc, name, new ModelFactory(23, false), s.get(0), 1);
                Metrics e = Metrics.evaluate(m, s.get(1));
                assertTrue(sc + " " + name + " " + e.flowAccuracy, e.flowAccuracy > 0.15); // twice chance
                assertTrue(e.statusAccuracy >= e.flowAccuracy);
                File f = tmp.newFile();
                m.save(f);
                TrafficModel copy = TrafficModel.load(f);
                for (Flow x : s.get(1))
                    assertEquals(m.classify(x.groups.get(0)), copy.classify(x.groups.get(0)));
            }
    }
}
