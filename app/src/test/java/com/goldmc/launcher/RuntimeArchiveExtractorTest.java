package com.goldmc.launcher;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class RuntimeArchiveExtractorTest {
    @Test public void extractsTarXzAndPreservesSafeRelativeSymlinks() throws Exception {
        Path temp = Files.createTempDirectory("goldmc-runtime-ok");
        try {
            File archive = temp.resolve("runtime.tar.xz").toFile();
            createTarXz(archive, false, false);
            File root = temp.resolve("out").toFile();
            RuntimeArchiveExtractor.extract(archive, root);

            File runtimeRoot = new File(root, "runtime");
            assertTrue(new File(runtimeRoot, "release").isFile());
            File javaLink = new File(runtimeRoot, "bin/java");
            assertTrue(Files.isSymbolicLink(javaLink.toPath()));
            assertEquals(Path.of("../lib/java"), Files.readSymbolicLink(javaLink.toPath()));
            assertEquals("JAVA_VERSION=21", new String(Files.readAllBytes(new File(runtimeRoot, "release").toPath()), StandardCharsets.UTF_8));
        } finally {
            deleteRecursively(temp);
        }
    }

    @Test public void rejectsTarPathTraversal() throws Exception {
        Path temp = Files.createTempDirectory("goldmc-runtime-traversal");
        try {
            File archive = temp.resolve("bad.tar.xz").toFile();
            createTarXz(archive, true, false);
            try {
                RuntimeArchiveExtractor.extract(archive, temp.resolve("out").toFile());
                fail("Expected path traversal to be rejected");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("path traversal"));
            }
            assertFalse(Files.exists(temp.resolve("escape.txt")));
        } finally {
            deleteRecursively(temp);
        }
    }

    @Test public void rejectsSymlinkEscapingRuntimeRoot() throws Exception {
        Path temp = Files.createTempDirectory("goldmc-runtime-link-escape");
        try {
            File archive = temp.resolve("bad-link.tar.xz").toFile();
            createTarXz(archive, false, true);
            try {
                RuntimeArchiveExtractor.extract(archive, temp.resolve("out").toFile());
                fail("Expected escaping symlink to be rejected");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("symbolic link escapes"));
            }
        } finally {
            deleteRecursively(temp);
        }
    }

    @Test public void rejectsZipPathTraversal() throws Exception {
        Path temp = Files.createTempDirectory("goldmc-runtime-zip-traversal");
        try {
            File archive = temp.resolve("bad.zip").toFile();
            try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(archive))) {
                zip.putNextEntry(new ZipEntry("../escape.txt"));
                zip.write("bad".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            try {
                RuntimeArchiveExtractor.extract(archive, temp.resolve("out").toFile());
                fail("Expected ZIP path traversal to be rejected");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("path traversal"));
            }
            assertFalse(Files.exists(temp.resolve("escape.txt")));
        } finally {
            deleteRecursively(temp);
        }
    }

    private static void createTarXz(File archive, boolean traversal, boolean escapingLink) throws IOException {
        try (XZCompressorOutputStream xz = new XZCompressorOutputStream(new FileOutputStream(archive));
             TarArchiveOutputStream tar = new TarArchiveOutputStream(xz)) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            addDirectory(tar, "runtime/");
            addDirectory(tar, "runtime/bin/");
            addDirectory(tar, "runtime/lib/");
            addFile(tar, "runtime/release", "JAVA_VERSION=21".getBytes(StandardCharsets.UTF_8));
            addFile(tar, "runtime/lib/java", "binary".getBytes(StandardCharsets.UTF_8));
            if (escapingLink) {
                TarArchiveEntry link = new TarArchiveEntry("runtime/bin/escape", TarConstants.LF_SYMLINK);
                link.setLinkName("../../../outside");
                tar.putArchiveEntry(link);
                tar.closeArchiveEntry();
            } else {
                TarArchiveEntry link = new TarArchiveEntry("runtime/bin/java", TarConstants.LF_SYMLINK);
                link.setLinkName("../lib/java");
                tar.putArchiveEntry(link);
                tar.closeArchiveEntry();
            }
            if (traversal) addFile(tar, "../escape.txt", "bad".getBytes(StandardCharsets.UTF_8));
            tar.finish();
        }
    }

    private static void addDirectory(TarArchiveOutputStream tar, String name) throws IOException {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        tar.putArchiveEntry(entry);
        tar.closeArchiveEntry();
    }

    private static void addFile(TarArchiveOutputStream tar, String name, byte[] content) throws IOException {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        entry.setSize(content.length);
        tar.putArchiveEntry(entry);
        tar.write(content);
        tar.closeArchiveEntry();
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        try (var paths = Files.walk(root)) {
            paths.sorted((a, b) -> b.getNameCount() - a.getNameCount()).forEach(path -> {
                try { Files.deleteIfExists(path); } catch (IOException e) { throw new RuntimeException(e); }
            });
        }
    }
}
