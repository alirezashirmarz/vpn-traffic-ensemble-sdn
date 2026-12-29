# VPN and application traffic classification in an SDN controller

Weka and Floodlight code for the study *Accuracy–Delay Analysis of Ensemble Learning for VPN and
Application Traffic Classification in SDN Controllers*.

> **This is a reimplementation written in December 2026 from the paper's text.** It is not the code
> that produced the numbers in earlier drafts, and it has not yet been run on ISCXVPN2016. Any
> number reported from this repository must come from running it.

## What it does

1. `ExtractFeatures` reads pcap/pcapng files, builds bidirectional flows and computes 43 header and
   timing features for every ten consecutive packets.
2. `Experiment` trains and tests SVM, RF, NB, LR, DT, RF+SVM+LR, RF+SVM+DT and RF+SVM+NB in
   scenario A (tunnel status, then application) and scenario B (14 classes directly).
3. `EnsembleClassifierModule` runs a trained model inside Floodlight 1.2. It decides once per flow,
   from the first ten packets, and logs where the time goes.

## Build

Needs JDK 9+ to build (the output runs on Java 8) and, for the controller, Floodlight 1.2.

```bash
scripts/fetch_libs.sh   # needs pip and curl; checks SHA-256
git clone --depth 1 --branch v1.2 https://github.com/floodlight/floodlight ../floodlight
LIB=lib FLOODLIGHT=../floodlight ./build.sh
LIB=lib FLOODLIGHT=../floodlight JUNIT=junit/junit.jar:junit/hamcrest-core.jar ./test.sh
```

GitHub Actions runs the same commands on every push.

## Run everything

```bash
scripts/run_all.sh /data/ISCXVPN2016 quick          # check first: one seed, small sample of groups
scripts/run_all.sh /data/ISCXVPN2016 full           # five seeds, ten folds; can be restarted
scripts/run_extra.sh run-full                       # baselines, packet counts, ablations
sudo scripts/run_testbed.sh run-full ../floodlight  # online accuracy, delay and load
```

Needs Python 3, a JDK, pip and curl; the testbed also needs Mininet, Open vSwitch and tcpreplay.
A second dataset can be used for a cross-dataset test. File names of [VNAT](https://www.ll.mit.edu/r-d/datasets/vpnnonvpn-network-application-traffic-dataset-vnat)
are recognised:

```bash
WORK=run-vnat-full scripts/run_all.sh /data/VNAT full
scripts/run_extra.sh run-full run-vnat-full
```

`run-full/tables.md` holds the result tables. Look at `run-quick/logs/manifest.txt` for captures
without a clear label.

`run_all.sh` compares three ways to split the data. Two are sound; `group` is deliberately flawed.

* `--split flow` keeps each flow on one side of the split. `--split capture` keeps whole files on
  one side, which is stricter: flows of one capture share a host, a session and a network path.
* `--split group` lets groups of one flow fall on both sides. It exists only to measure how much
  this common mistake inflates scores.
* Scaling, class weights and, where used, PCA are fitted inside the classifier, on its own training data only,
  in every cross-validation fold.
* Scenario A is scored on the final joint label after following the *predicted* branch.
* `selected` marks the best model by cross-validation. Test scores do not influence it.
* `test_first_group_accuracy` uses only the first ten packets of each flow, as the controller does.

### On GitHub Actions without a local copy

*Actions > Study > Run workflow* downloads a dataset, drops all payload while downloading, and runs
`run_all.sh` and `run_extra.sh`. The default source is VNAT. For ISCXVPN2016, give the download links
of the zip files, or put a zip on Google Drive, share it by link and enter `drive:FILE_ID`. The delay
measurements should still run on your own machine, because GitHub runners are shared.

### On GitHub Actions

The captures (about 28 GB) are too large for GitHub. There are two ways to run there.

**A sample.** `SampleCaptures` picks random flows from every capture and drops all payload. Lengths
are read from headers, so a kept packet gives the same features as in the original file:

```bash
java -Xmx12g -cp build/vpn-ensemble.jar org.vpnensemble.core.SampleCaptures \
     manifest.csv sample 30 500      # 30 flows per capture, first 500 packets of each
zip -j captures.zip sample/*
gh release create sample-v1 captures.zip --title "ISCXVPN2016 header-only sample" \
   --notes "Derived from ISCXVPN2016 (Draper-Gil et al., ICISSP 2016, doi:10.5220/0005740704070414)"
```

A sample shows that the pipeline works and lets others repeat it. It changes the class balance and
flow lengths, so its scores do not stand for the full dataset. The headers keep the dataset's IP
addresses.

**All features.** Extract them where the captures are and attach the result:

```bash
gzip -k features/groups.csv
gh release create features-v1 features/groups.csv.gz --title "ISCXVPN2016 features" \
   --notes "Derived from ISCXVPN2016 (Draper-Gil et al., ICISSP 2016, doi:10.5220/0005740704070414)"
```

Then start *Actions > Experiment > Run workflow*. Each seed is a separate job, limited to six hours.
`groups.csv` has no IP addresses or ports; `flows.csv` does, and is not needed there.

## Controller testbed

```bash
FL=../floodlight
java -cp "build/vpn-ensemble-floodlight.jar:build/vpn-ensemble.jar:$FL/target/bin:$(printf '%s:' lib/*.jar $FL/lib/*.jar)" \
     net.floodlightcontroller.core.Main -cf config/floodlight-ensemble.properties
sudo python3 scripts/testbed.py capture.pcap       # add --userspace without the OVS kernel module
python3 scripts/score_online.py decisions.csv features/flows.csv capture.pcap
```

The decision log separates the time to observe ten packets, queueing, inference, sending the rule
and its activation (confirmed by an OpenFlow barrier). It also counts packets forwarded before the
rule was active.

## Differences from the paper's description

| Topic | Paper | Here |
|---|---|---|
| Features | CICFlowMeter output, list not recorded | 43 documented features, same code offline and online |
| Preprocessing in cross-validation | fitted once on all training data | fitted in each fold |
| Feature transform | PCA to 23 components, then min-max scaling | min-max scaling only; `--components 23` restores PCA |
| Scenario A score | product of stage scores | final joint label |
| Ground truth in replay | label written into the port number | 5-tuple lookup; captures keep their ports |
| Scenario A testbed | two switches with intermediate hosts | both stages in one controller decision |
| Delay | source-to-sink packet timestamps | component timings at the controller |
| Vote | not recorded | average of probabilities; `--vote majority` available |
| Logistic regression | not recorded | at most 200 iterations; the Weka default may not stop |
| Groups per flow | not recorded | at most 50, evenly spaced; `--max-groups 0` uses all |

Why PCA is not the default: scaling the components to a common range after PCA enlarges those that
carry almost no variance, and rotating the features makes axis-aligned tree splits less effective.
Both effects were large on synthetic data. The choice was made before any run on real traffic, and
the PCA variant is reported as an ablation.

## Known limits

* ISCXVPN2016 file names do not identify web browsing captures. `make_manifest.py` reports the gap
  instead of guessing, so without manual labels the experiment has fewer than 14 classes.
  Video-call files are left out for the same reason.
* Labels apply to whole captures, so background traffic in a capture carries that capture's label.
* Only IPv4 TCP and UDP are used. Flows shorter than ten packets are never classified; the
  extractor prints how many there are.
* Online timing features use packet arrival at the controller, so they include control-channel
  jitter that the training features do not have.
* Captured packets above 9000 bytes may not pass the testbed links.
* `Synthetic` generates artificial traffic for tests. Scores on it have no scientific meaning.
* Model files use Java serialization. Load only files you created.
