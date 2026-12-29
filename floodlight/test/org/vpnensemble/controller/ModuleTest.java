package org.vpnensemble.controller;

import static org.junit.Assert.*;

import com.google.common.util.concurrent.SettableFuture;
import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.floodlightcontroller.core.IListener.Command;
import net.floodlightcontroller.core.IOFSwitch;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.projectfloodlight.openflow.protocol.*;
import org.projectfloodlight.openflow.protocol.action.OFActionOutput;
import org.projectfloodlight.openflow.types.*;
import org.vpnensemble.Synthetic;
import org.vpnensemble.core.*;
import org.vpnensemble.ml.*;
import org.vpnensemble.ml.TrafficModel.Scenario;

/** Drives the module with real OpenFlow 1.3 messages through a recording switch. */
public class ModuleTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private final OFFactory of = OFFactories.getFactory(OFVersion.OF_13);
    private final List<OFMessage> written = Collections.synchronizedList(new ArrayList<OFMessage>());
    private final SettableFuture<OFBarrierReply> barrier = SettableFuture.create();

    private IOFSwitch fakeSwitch() {
        return (IOFSwitch) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {IOFSwitch.class}, new InvocationHandler() {
            @Override public Object invoke(Object o, Method m, Object[] a) {
                switch (m.getName()) {
                    case "getId": return DatapathId.of(1);
                    case "getOFFactory": return of;
                    case "write": written.add((OFMessage) a[0]); return true;
                    case "writeRequest": return barrier;
                    default: throw new UnsupportedOperationException(m.getName());
                }
            }
        });
    }

    private OFPacketIn packetIn(byte[] data) {
        return of.buildPacketIn().setBufferId(OFBufferId.NO_BUFFER).setTotalLen(data.length)
                .setReason(OFPacketInReason.NO_MATCH).setData(data).build();
    }

    private static int port(List<?> actions) {
        return ((OFActionOutput) actions.get(0)).getPort().getPortNumber();
    }

    private int count(OFType t) {
        int n = 0;
        synchronized (written) { for (OFMessage m : written) if (m.getType() == t) n++; }
        return n;
    }

    @Test public void decidesOnceAfterTenPacketsWithoutHoldingTraffic() throws Exception {
        File manifest = Synthetic.write(tmp.newFolder("p"), 1, 6);
        File out = tmp.newFolder("f");
        ExtractFeatures.main(new String[] {manifest.getPath(), out.getPath()});
        TrafficModel model = TrafficModel.train(Scenario.A, "DT", new ModelFactory(23, false),
                GroupTable.load(new File(out, "groups.csv"), 0), 1);
        StringWriter csv = new StringWriter();
        EnsembleClassifierModule module = new EnsembleClassifierModule();
        module.configure(model, 2, "11,12,13,14,15,16,17,21,22,23,24,25,26,27", 60,
                new PrintWriter(csv));
        IOFSwitch sw = fakeSwitch();

        byte[] arp = new byte[60];
        arp[12] = 8;
        arp[13] = 6;
        assertEquals(Command.CONTINUE, module.receive(sw, packetIn(arp), null));

        for (int i = 0; i < 9; i++)
            assertEquals(Command.STOP, module.receive(sw,
                    packetIn(Synthetic.frame(5, 6, 1000, 443, i % 2 == 0, 200)), null));
        assertEquals(9, count(OFType.PACKET_OUT));
        assertEquals(0, count(OFType.FLOW_MOD));

        module.receive(sw, packetIn(Synthetic.frame(5, 6, 1000, 443, false, 200)), null);
        for (int i = 0; i < 500 && count(OFType.FLOW_MOD) < 2; i++) Thread.sleep(10);
        assertEquals("one rule per direction", 2, count(OFType.FLOW_MOD));

        // The rule is not confirmed yet: traffic still flows, by the default port.
        for (int i = 0; i < 3; i++)
            module.receive(sw, packetIn(Synthetic.frame(5, 6, 1000, 443, true, 200)), null);
        assertEquals(13, count(OFType.PACKET_OUT));
        for (OFMessage m : written)
            if (m instanceof OFPacketOut) assertEquals(2, port(((OFPacketOut) m).getActions()));
        assertEquals(1, csv.toString().trim().split("\n").length);

        barrier.set(of.buildBarrierReply().build());
        // The callback may run on the classifier thread.
        for (int i = 0; i < 500 && csv.toString().trim().split("\n").length < 2; i++) Thread.sleep(10);
        String[] lines = csv.toString().trim().split("\n");
        assertEquals(2, lines.length);
        String[] c = lines[1].trim().split(",");
        assertEquals(EnsembleClassifierModule.LOG_HEADER.split(",").length, c.length);
        assertEquals("13", c[c.length - 1]);
        int label = Labels.index(Labels.JOINT, c[2]);
        int expected = (label < 7 ? 11 : 14) + label;
        for (OFMessage m : written)
            if (m instanceof OFFlowMod) assertEquals(expected, port(((OFFlowMod) m).getActions()));

        // A straggler follows the decision and does not trigger another one.
        module.receive(sw, packetIn(Synthetic.frame(5, 6, 1000, 443, true, 200)), null);
        OFPacketOut last = (OFPacketOut) written.get(written.size() - 1);
        assertEquals(expected, port(last.getActions()));
        assertEquals(2, count(OFType.FLOW_MOD));
    }
}
