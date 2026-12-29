package org.vpnensemble.controller;

import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import io.netty.buffer.Unpooled;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import net.floodlightcontroller.core.FloodlightContext;
import net.floodlightcontroller.core.IFloodlightProviderService;
import net.floodlightcontroller.core.IOFMessageListener;
import net.floodlightcontroller.core.IOFSwitch;
import net.floodlightcontroller.core.module.FloodlightModuleContext;
import net.floodlightcontroller.core.module.FloodlightModuleException;
import net.floodlightcontroller.core.module.IFloodlightModule;
import net.floodlightcontroller.core.module.IFloodlightService;
import org.projectfloodlight.openflow.protocol.OFBarrierReply;
import org.projectfloodlight.openflow.protocol.OFFactories;
import org.projectfloodlight.openflow.protocol.OFFactory;
import org.projectfloodlight.openflow.protocol.OFMessage;
import org.projectfloodlight.openflow.protocol.OFPacketIn;
import org.projectfloodlight.openflow.protocol.OFPacketOut;
import org.projectfloodlight.openflow.protocol.OFType;
import org.projectfloodlight.openflow.protocol.OFVersion;
import org.projectfloodlight.openflow.protocol.action.OFAction;
import org.projectfloodlight.openflow.protocol.match.Match;
import org.projectfloodlight.openflow.protocol.match.MatchField;
import org.projectfloodlight.openflow.types.DatapathId;
import org.projectfloodlight.openflow.types.EthType;
import org.projectfloodlight.openflow.types.IPv4Address;
import org.projectfloodlight.openflow.types.IpProtocol;
import org.projectfloodlight.openflow.types.OFBufferId;
import org.projectfloodlight.openflow.types.OFPort;
import org.projectfloodlight.openflow.types.TransportPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.vpnensemble.core.FlowKey;
import org.vpnensemble.core.GroupFeatures;
import org.vpnensemble.core.Labels;
import org.vpnensemble.core.PacketRecord;
import org.vpnensemble.ml.TrafficModel;

/**
 * Classifies each new flow once, from its first ten packets, and installs a forwarding rule.
 *
 * <p>Until the rule is active every packet reaches the controller by table miss and is sent on to
 * {@code defaultPort}, so forwarding never waits for a decision. Both directions of a flow leave
 * by the port of its class: this is a replay testbed, where one host replays whole captures.
 *
 * <p>One line per decision goes to {@code logFile}. It separates observation, queueing, inference
 * and rule activation, and counts the packets that were forwarded before the rule was active.
 */
public class EnsembleClassifierModule implements IFloodlightModule, IOFMessageListener {
    private static final Logger log = LoggerFactory.getLogger(EnsembleClassifierModule.class);
    static final int PRIORITY = 200;
    static final String LOG_HEADER = "dpid,flow_key,label,observation_ms,queue_us,inference_us,"
            + "rule_send_us,rule_activation_us,decision_total_ms,packets_before_active";

    private enum Phase { COLLECTING, CLASSIFYING, ACTIVE }

    private static final class FlowState {
        final List<PacketRecord> group = new ArrayList<>(GroupFeatures.GROUP_SIZE);
        Phase phase = Phase.COLLECTING;
        PacketRecord first;
        long firstNs, tenthNs, lastNs, activeNs;
        int label = -1, packets;
    }

    private static final class StateKey {
        final DatapathId dpid;
        final FlowKey flow;

        StateKey(DatapathId dpid, FlowKey flow) {
            this.dpid = dpid;
            this.flow = flow;
        }

        @Override public boolean equals(Object o) {
            return o instanceof StateKey && ((StateKey) o).dpid.equals(dpid)
                    && ((StateKey) o).flow.equals(flow);
        }

        @Override public int hashCode() { return 31 * dpid.hashCode() + flow.hashCode(); }
    }

    private final Map<StateKey, FlowState> flows = new ConcurrentHashMap<>();
    private IFloodlightProviderService provider;
    private TrafficModel model;
    private OFPort defaultPort;
    private OFPort[] classPorts;
    private int idleTimeout;
    private PrintWriter decisions;
    /** One thread: Weka classifiers are not thread-safe, and queueing stays measurable. */
    private ExecutorService classifier;
    private ScheduledExecutorService janitor;

    @Override public void init(FloodlightModuleContext context) throws FloodlightModuleException {
        provider = context.getServiceImpl(IFloodlightProviderService.class);
        Map<String, String> c = context.getConfigParams(this);
        try {
            configure(TrafficModel.load(new File(require(c, "modelFile"))),
                    Integer.parseInt(require(c, "defaultPort")), require(c, "classPorts"),
                    c.containsKey("idleTimeout") ? Integer.parseInt(c.get("idleTimeout")) : 60,
                    new PrintWriter(new OutputStreamWriter(
                            new FileOutputStream(require(c, "logFile")), "UTF-8")));
        } catch (Exception e) {
            throw new FloodlightModuleException("Cannot start the ensemble classifier", e);
        }
    }

    void configure(TrafficModel model, int defaultPort, String ports, int idleTimeout,
                   PrintWriter decisions) throws Exception {
        String[] p = ports.trim().split("\\s*,\\s*");
        if (p.length != 14) throw new IllegalArgumentException("classPorts needs 14 ports, in the "
                + "order " + Arrays.toString(Labels.JOINT));
        if (model.packets != GroupFeatures.GROUP_SIZE)
            throw new IllegalArgumentException("model was trained on " + model.packets + " packets");
        this.model = model;
        this.defaultPort = OFPort.of(defaultPort);
        this.classPorts = new OFPort[14];
        for (int i = 0; i < 14; i++) classPorts[i] = OFPort.of(Integer.parseInt(p[i]));
        this.idleTimeout = idleTimeout;
        this.decisions = decisions;
        decisions.println(LOG_HEADER);
        decisions.flush();
        // Load classes and compile hot paths now, so the first flows are not slower than the rest.
        OFFactory of13 = OFFactories.getFactory(OFVersion.OF_13);
        for (int i = 0; i < 200; i++) {
            model.classify(new double[GroupFeatures.NAMES.length]);
            flowAdd(of13, 1, 1, 2, 2, i % 2 == 0 ? 6 : 17, this.defaultPort).writeTo(
                    Unpooled.buffer());
        }
        classifier = Executors.newSingleThreadExecutor(daemon("traffic-classifier"));
        janitor = Executors.newSingleThreadScheduledExecutor(daemon("flow-state-janitor"));
        // Outlives the rule's idle timeout, so an expired rule is reinstalled, not re-decided.
        final long keepNs = TimeUnit.SECONDS.toNanos(10L * Math.max(1, idleTimeout));
        janitor.scheduleWithFixedDelay(new Runnable() {
            @Override public void run() {
                long now = System.nanoTime();
                for (Map.Entry<StateKey, FlowState> e : flows.entrySet())
                    synchronized (e.getValue()) {
                        if (now - e.getValue().lastNs > keepNs) flows.remove(e.getKey());
                    }
            }
        }, 30, 30, TimeUnit.SECONDS);
        log.info("Loaded {} for scenario {}", model.algorithm, model.scenario);
    }

    private static ThreadFactory daemon(final String name) {
        return new ThreadFactory() {
            @Override public Thread newThread(Runnable r) {
                Thread t = new Thread(r, name);
                t.setDaemon(true);
                return t;
            }
        };
    }

    private static String require(Map<String, String> c, String key) {
        String v = c.get(key);
        if (v == null || v.trim().isEmpty())
            throw new IllegalArgumentException("missing property " + key);
        return v.trim();
    }

    @Override public void startUp(FloodlightModuleContext context) {
        provider.addOFMessageListener(OFType.PACKET_IN, this);
    }

    @Override public Command receive(IOFSwitch sw, OFMessage msg, FloodlightContext cntx) {
        long now = System.nanoTime();
        OFPacketIn in = (OFPacketIn) msg;
        PacketRecord p = parse(in.getData(), now / 1e9);
        if (p == null) return Command.CONTINUE; // ARP, LLDP, ICMP, ...: other modules
        FlowKey flowKey = FlowKey.of(p);
        StateKey key = new StateKey(sw.getId(), flowKey);
        FlowState s = flows.get(key);
        if (s == null) {
            FlowState fresh = new FlowState();
            fresh.lastNs = now;
            FlowState other = ((ConcurrentHashMap<StateKey, FlowState>) flows).putIfAbsent(key, fresh);
            s = other == null ? fresh : other;
        }
        OFPort out = defaultPort;
        synchronized (s) {
            s.lastNs = now;
            if (s.phase == Phase.ACTIVE) {
                out = classPorts[s.label];
                // Packets may still be in flight just after activation; later ones mean the rule
                // has expired.
                if (now - s.activeNs > TimeUnit.SECONDS.toNanos(1)) {
                    s.activeNs = now;
                    install(sw, flowKey, out);
                }
            } else {
                s.packets++;
                if (s.phase == Phase.COLLECTING) {
                    if (s.first == null) {
                        s.first = p;
                        s.firstNs = now;
                    }
                    s.group.add(p);
                    if (s.group.size() == GroupFeatures.GROUP_SIZE) {
                        s.tenthNs = now;
                        s.phase = Phase.CLASSIFYING;
                        submit(sw, flowKey, s);
                    }
                }
            }
        }
        forward(sw, in, out);
        return Command.STOP;
    }

    static PacketRecord parse(byte[] b, double time) {
        int t = 12;
        while (t + 2 <= b.length && ((b[t] & 0xff) << 8 | (b[t + 1] & 0xff)) == 0x8100) t += 4;
        if (t + 2 > b.length || ((b[t] & 0xff) << 8 | (b[t + 1] & 0xff)) != 0x0800) return null;
        return PacketRecord.parseIpv4(b, t + 2, b.length, time);
    }

    private void submit(final IOFSwitch sw, final FlowKey flowKey, final FlowState s) {
        classifier.execute(new Runnable() {
            @Override public void run() {
                try {
                    decide(sw, flowKey, s);
                } catch (Exception e) {
                    // The flow keeps using the default port.
                    log.error("Classification failed for " + flowKey, e);
                }
            }
        });
    }

    private void decide(final IOFSwitch sw, final FlowKey flowKey, final FlowState s)
            throws Exception {
        final long start = System.nanoTime();
        final int label = model.classify(GroupFeatures.compute(s.group, s.first));
        final long inferred = System.nanoTime();
        install(sw, flowKey, classPorts[label]);
        final long sent = System.nanoTime();
        // The barrier reply arrives only after the switch has processed the rule.
        Futures.addCallback(sw.writeRequest(sw.getOFFactory().buildBarrierRequest().build()),
                new FutureCallback<OFBarrierReply>() {
            @Override public void onSuccess(OFBarrierReply reply) {
                long active = System.nanoTime();
                int before;
                synchronized (s) {
                    s.label = label;
                    s.phase = Phase.ACTIVE;
                    s.activeNs = active;
                    s.group.clear();
                    before = s.packets;
                }
                synchronized (decisions) {
                    decisions.println(String.format(Locale.ROOT,
                            "%s,%s,%s,%.3f,%.1f,%.1f,%.1f,%.1f,%.3f,%d", sw.getId(), flowKey,
                            Labels.JOINT[label], (s.tenthNs - s.firstNs) / 1e6,
                            (start - s.tenthNs) / 1e3, (inferred - start) / 1e3,
                            (sent - inferred) / 1e3, (active - sent) / 1e3,
                            (active - s.tenthNs) / 1e6, before));
                    decisions.flush();
                }
            }

            @Override public void onFailure(Throwable t) {
                log.error("Rule for " + flowKey + " was not confirmed", t);
            }
        });
    }

    private void install(IOFSwitch sw, FlowKey k, OFPort out) {
        rule(sw, k.ipA, k.portA, k.ipB, k.portB, k.protocol, out);
        rule(sw, k.ipB, k.portB, k.ipA, k.portA, k.protocol, out);
    }

    private void rule(IOFSwitch sw, int src, int sport, int dst, int dport, int proto, OFPort out) {
        sw.write(flowAdd(sw.getOFFactory(), src, sport, dst, dport, proto, out));
    }

    private OFMessage flowAdd(OFFactory f, int src, int sport, int dst, int dport, int proto,
                              OFPort out) {
        boolean tcp = proto == 6;
        Match match = f.buildMatch()
                .setExact(MatchField.ETH_TYPE, EthType.IPv4)
                .setExact(MatchField.IP_PROTO, tcp ? IpProtocol.TCP : IpProtocol.UDP)
                .setExact(MatchField.IPV4_SRC, IPv4Address.of(src))
                .setExact(MatchField.IPV4_DST, IPv4Address.of(dst))
                .setExact(tcp ? MatchField.TCP_SRC : MatchField.UDP_SRC, TransportPort.of(sport))
                .setExact(tcp ? MatchField.TCP_DST : MatchField.UDP_DST, TransportPort.of(dport))
                .build();
        return f.buildFlowAdd().setMatch(match).setPriority(PRIORITY).setIdleTimeout(idleTimeout)
                .setBufferId(OFBufferId.NO_BUFFER).setActions(output(f, out)).build();
    }

    private static List<OFAction> output(OFFactory f, OFPort port) {
        return Collections.<OFAction>singletonList(
                f.actions().buildOutput().setPort(port).setMaxLen(0xffff).build());
    }

    private void forward(IOFSwitch sw, OFPacketIn in, OFPort out) {
        OFPacketOut.Builder b = sw.getOFFactory().buildPacketOut().setBufferId(in.getBufferId())
                .setInPort(OFPort.CONTROLLER).setActions(output(sw.getOFFactory(), out));
        if (in.getBufferId().equals(OFBufferId.NO_BUFFER)) b.setData(in.getData());
        sw.write(b.build());
    }

    @Override public String getName() { return "ensembleclassifier"; }

    @Override public boolean isCallbackOrderingPrereq(OFType type, String name) {
        return type == OFType.PACKET_IN
                && (name.equals("topology") || name.equals("linkdiscovery"));
    }

    @Override public boolean isCallbackOrderingPostreq(OFType type, String name) {
        return type == OFType.PACKET_IN && name.equals("forwarding");
    }

    @Override public Collection<Class<? extends IFloodlightService>> getModuleServices() {
        return null;
    }

    @Override public Map<Class<? extends IFloodlightService>, IFloodlightService> getServiceImpls() {
        return null;
    }

    @Override public Collection<Class<? extends IFloodlightService>> getModuleDependencies() {
        Collection<Class<? extends IFloodlightService>> d = new ArrayList<>();
        d.add(IFloodlightProviderService.class);
        return d;
    }
}
