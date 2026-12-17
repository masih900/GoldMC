package com.goldmc.launcher;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Safe extractor for Android Java runtime ZIP, TAR, and TAR.XZ packages. */
public final class RuntimeArchiveExtractor {
    private static final int MAX_ENTRIES = 100_000;
    private static final long MAX_EXPANDED_BYTES = 2_500_000_000L;
    private static final int BUFFER_SIZE = 64 * 1024;

    private RuntimeArchiveExtractor() {}

    public static void extract(File archive, File destination) throws IOException {
        File root = destination.getCanonicalFile();
        if (!root.mkdirs() && !root.isDirectory()) {
            throw new IOException("Could not create runtime staging directory.");
        }

        byte[] magic = new byte[6];
        try (InputStream input = new FileInputStream(archive)) {
            int offset = 0;
            while (offset < magic.length) {
                int count = input.read(magic, offset, magic.length - offset);
                if (count < 0) break;
                offset += count;
            }
        }
        boolean zip = magic[0] == 'P' && magic[1] == 'K';
        boolean xz = magic[0] == (byte) 0xFD && magic[1] == 0x37 && magic[2] == 0x7A
                && magic[3] == 0x58 && magic[4] == 0x5A && magic[5] == 0x00;

        if (zip) {
            extractZip(archive, root);
        } else if (xz) {
            try (InputStream raw = new BufferedInputStream(new FileInputStream(archive));
                 InputStream decompressed = new XZCompressorInputStream(raw)) {
                extractTar(decompressed, root);
            }
        } else {
            try (InputStream raw = new BufferedInputStream(new FileInputStream(archive))) {
                extractTar(raw, root);
            }
        }
    }

    private static void extractZip(File archive, File root) throws IOException {
        long expanded = 0;
        int entries = 0;
        byte[] buffer = new byte[BUFFER_SIZE];
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(new FileInputStream(archive)))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > MAX_ENTRIES) throw new IOException("Runtime archive contains too many entries.");
                File output = safePath(root, entry.getName());
                if (entry.isDirectory()) {
                    ensureDirectory(output);
                } else {
                    ensureDirectory(output.getParentFile());
                    try (FileOutputStream out = new FileOutputStream(output)) {
                        int count;
                        while ((count = zip.read(buffer)) >= 0) {
                            if (count == 0) continue;
                            expanded += count;
                            if (expanded > MAX_EXPANDED_BYTES) {
                                throw new IOException("Expanded runtime archive exceeds the 2.5 GB safety limit.");
                            }
                            out.write(buffer, 0, count);
                        }
                    }
                }
                zip.closeEntry();
            }
        }
    }

    private static void extractTar(InputStream input, File root) throws IOException {
        final class DeferredLink {
            final File output;
            final String target;
            final boolean symbolic;
            DeferredLink(File output, String target, boolean symbolic) {
                this.output = output;
                this.target = target;
                this.symbolic = symbolic;
            }
        }

        List<DeferredLink> links = new ArrayList<>();
        long expanded = 0;
        int entries = 0;
        byte[] buffer = new byte[BUFFER_SIZE];
        try (TarArchiveInputStream tar = new TarArchiveInputStream(new BufferedInputStream(input))) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextTarEntry()) != null) {
                if (++entries > MAX_ENTRIES) throw new IOException("Runtime archive contains too many entries.");
                File output = safePath(root, entry.getName());
                if (entry.isDirectory()) {
                    ensureDirectory(output);
                } else if (entry.isSymbolicLink()) {
                    validateRelativeLink(entry.getLinkName());
                    links.add(new DeferredLink(output, entry.getLinkName(), true));
                } else if (entry.isLink()) {
                    validateRelativeLink(entry.getLinkName());
                    links.add(new DeferredLink(output, entry.getLinkName(), false));
                } else if (entry.isFile()) {
                    ensureDirectory(output.getParentFile());
                    try (FileOutputStream out = new FileOutputStream(output)) {
                        int count;
                        while ((count = tar.read(buffer)) >= 0) {
                            if (count == 0) continue;
                            expanded += count;
                            if (expanded > MAX_EXPANDED_BYTES) {
                                throw new IOException("Expanded runtime archive exceeds the 2.5 GB safety limit.");
                            }
                            out.write(buffer, 0, count);
                        }
                    }
                } else {
                    throw new IOException("Runtime archive contains an unsupported special file: " + entry.getName());
                }
            }
        }

        // Defer links until regular files are complete, preventing symlink-based write escapes.
        for (DeferredLink link : links) {
            if (!link.symbolic) {
                File target = safePath(root, link.target);
                if (!target.isFile()) throw new IOException("Runtime hard-link target is missing: " + link.target);
                ensureDirectory(link.output.getParentFile());
                if (Files.exists(link.output.toPath(), LinkOption.NOFOLLOW_LINKS)) throw new IOException("Duplicate runtime archive path: " + link.output);
                Files.createLink(link.output.toPath(), target.toPath());
            }
        }
        for (DeferredLink link : links) {
            if (link.symbolic) {
                File target = new File(link.output.getParentFile(), link.target).getCanonicalFile();
                if (!isInside(root, target)) throw new IOException("Runtime symbolic link escapes the runtime directory.");
                ensureDirectory(link.output.getParentFile());
                if (Files.exists(link.output.toPath(), LinkOption.NOFOLLOW_LINKS)) throw new IOException("Duplicate runtime archive path: " + link.output);
                Files.createSymbolicLink(link.output.toPath(), Paths.get(link.target));
            }
        }
    }

    private static void validateRelativeLink(String link) throws IOException {
        if (link == null || link.isEmpty() || new File(link).isAbsolute() || link.indexOf('\0') >= 0) {
            throw new IOException("Runtime archive contains an unsafe absolute or empty link.");
        }
    }

    private static File safePath(File root, String name) throws IOException {
        if (name == null || name.trim().isEmpty() || name.indexOf('\0') >= 0) {
            throw new IOException("Runtime archive contains an invalid path.");
        }
        File output = new File(root, name).getCanonicalFile();
        if (!isInside(root, output)) throw new IOException("Runtime archive contains a path traversal entry.");
        return output;
    }

    private static boolean isInside(File root, File file) {
        return file.equals(root) || file.getPath().startsWith(root.getPath() + File.separator);
    }

    private static void ensureDirectory(File directory) throws IOException {
        if (directory != null && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("Could not create runtime directory: " + directory);
        }
    }
}
