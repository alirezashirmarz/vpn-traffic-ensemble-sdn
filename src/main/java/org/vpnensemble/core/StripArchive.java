package org.vpnensemble.core;

import java.io.BufferedInputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Reads a zip archive from standard input and writes a header-only copy of every capture in it.
 *
 * <pre>curl -L URL | java org.vpnensemble.core.StripArchive outDir</pre>
 *
 * Only one capture is on disk in full at any time, so an archive may be larger than the disk.
 */
public final class StripArchive {
    private StripArchive() { }

    public static void main(String[] a) throws Exception {
        File out = new File(a[0]);
        out.mkdirs();
        Set<String> seen = new HashSet<>();
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(System.in, 1 << 20))) {
            for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                String name = new File(e.getName().replace('\\', '/')).getName();
                if (e.isDirectory() || name.startsWith(".") || !name.matches("(?i)[^,]+\\.(pcap|pcapng)"))
                    continue;
                File target = new File(out, name.replaceFirst("(?i)\\.pcapng$", ".pcap"));
                if (!seen.add(target.getName()) || target.exists())
                    throw new IllegalStateException("two captures named " + name);
                File full = File.createTempFile("capture", ".tmp", out);
                try {
                    Files.copy(zip, full.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    System.out.print(name + ", ");
                    SampleCaptures.sample(full, target, -1, 0, 1, 600, 0);
                } finally {
                    full.delete();
                }
            }
        }
        if (seen.isEmpty()) throw new IllegalStateException("no captures in the archive");
    }
}
