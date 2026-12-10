package com.lenerd.spotifyplus.module.scripting;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ScriptDexLoaderTest {
    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void resolveProcessAbiPrefersNativeLibraryDirOverAdvertisedAbis() {
        String[] x86First = new String[] { "x86_64", "arm64-v8a" };
        assertEquals("x86_64", ScriptDexLoader.resolveProcessAbi("/data/app/pkg/lib/x86_64/", "aarch64", x86First));
        assertEquals("arm64-v8a", ScriptDexLoader.resolveProcessAbi("/data/app/pkg/lib/arm64", "x86_64", x86First));
        assertEquals("armeabi-v7a", ScriptDexLoader.resolveProcessAbi("/data/app/pkg/lib/arm", "x86_64", x86First));
        assertEquals("x86", ScriptDexLoader.resolveProcessAbi("/data/app/pkg/lib/x86", "aarch64", x86First));
    }

    @Test
    public void resolveProcessAbiFallsBackToOsArchThenFirstSupportedAbi() {
        String[] x86First = new String[] { "x86_64", "arm64-v8a" };
        assertEquals("arm64-v8a", ScriptDexLoader.resolveProcessAbi("/data/app/pkg/lib", "aarch64", x86First));
        assertEquals("x86_64", ScriptDexLoader.resolveProcessAbi(null, "amd64", new String[] { "arm64-v8a" }));
        assertEquals("x86", ScriptDexLoader.resolveProcessAbi(null, "i686", new String[] { "x86_64" }));
        assertEquals("x86_64", ScriptDexLoader.resolveProcessAbi(null, "unknown-arch", x86First));
        assertNull(ScriptDexLoader.resolveProcessAbi(null, null, new String[0]));
    }

    @Test
    public void hasIncompatibleNativeLibrariesOnlyHandlesDexAndApkVariants() throws IOException {
        File rawDex = temp.newFile("plugin.dex");
        try (FileOutputStream out = new FileOutputStream(rawDex)) {
            out.write(new byte[] { 'd', 'e', 'x', '\n', '0', '3', '5', 0 });
        }
        assertFalse(ScriptDexLoader.hasIncompatibleNativeLibrariesOnly(rawDex, "x86_64"));

        File pureDexApk = writeApk("pure-dex.apk", "classes.dex");
        assertFalse(ScriptDexLoader.hasIncompatibleNativeLibrariesOnly(pureDexApk, "x86_64"));
        assertFalse(ScriptDexLoader.hasIncompatibleNativeLibrariesOnly(pureDexApk, "arm64-v8a"));

        File armOnlyApk = writeApk("arm-only.apk", "classes.dex", "lib/arm64-v8a/liblyricsaudio.so");
        assertFalse(ScriptDexLoader.hasIncompatibleNativeLibrariesOnly(armOnlyApk, "arm64-v8a"));
        assertTrue(ScriptDexLoader.hasIncompatibleNativeLibrariesOnly(armOnlyApk, "x86_64"));

        File dualAbiApk = writeApk(
            "dual-abi.apk",
            "classes.dex",
            "lib/arm64-v8a/liblyricsaudio.so",
            "lib/x86_64/liblyricsaudio.so"
        );
        assertFalse(ScriptDexLoader.hasIncompatibleNativeLibrariesOnly(dualAbiApk, "arm64-v8a"));
        assertFalse(ScriptDexLoader.hasIncompatibleNativeLibrariesOnly(dualAbiApk, "x86_64"));
    }

    private File writeApk(String fileName, String... entries) throws IOException {
        File apk = temp.newFile(fileName);
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(apk))) {
            for (String entry : entries) {
                zip.putNextEntry(new ZipEntry(entry));
                zip.write("stub".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return apk;
    }
}
