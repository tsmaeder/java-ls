/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.shard;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import ch.castleridge.javals.indexing.model.EmptyArrays;
import ch.castleridge.javals.indexing.model.ModuleEntry;

/**
 * Self-contained binary encoding of {@link ModuleEntry} for cross-process
 * transfer (UTF-8 strings inline — no {@code StringTable}).
 */
public final class ModuleEntryCodec {

    private ModuleEntryCodec() {}

    public static byte[] encode(ModuleEntry m) {
        if (m == null) {
            throw new IllegalArgumentException("module must not be null");
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(256);
            DataOutputStream out = new DataOutputStream(bos);
            writeString(out, m.resourcePath());
            writeString(out, m.sourceUri());
            writeString(out, m.name());
            writeString(out, m.version());
            out.writeInt(m.flags());
            writeRequires(out, m.requires());
            writeExports(out, m.exports());
            writeOpens(out, m.opens());
            writeStringArray(out, m.uses());
            writeProvides(out, m.provides());
            writeStringArray(out, m.packages());
            writeString(out, m.mainClass());
            out.flush();
            return bos.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("encode ModuleEntry", e);
        }
    }

    public static ModuleEntry decode(byte[] blob) {
        if (blob == null || blob.length == 0) {
            throw new IllegalArgumentException("blob must be non-empty");
        }
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(blob));
            String resourcePath = readString(in);
            String sourceUri = readString(in);
            String name = readString(in);
            String version = readString(in);
            int flags = in.readInt();
            ModuleEntry.Requires[] requires = readRequires(in);
            ModuleEntry.Exports[] exports = readExports(in);
            ModuleEntry.Opens[] opens = readOpens(in);
            String[] uses = readStringArray(in);
            ModuleEntry.Provides[] provides = readProvides(in);
            String[] packages = readStringArray(in);
            String mainClass = readString(in);
            return new ModuleEntry(
                    resourcePath, sourceUri, name, version, flags,
                    requires, exports, opens, uses, provides, packages, mainClass);
        } catch (IOException e) {
            throw new IllegalArgumentException("decode ModuleEntry", e);
        }
    }

    private static void writeRequires(DataOutputStream out, ModuleEntry.Requires[] arr) throws IOException {
        out.writeInt(arr.length);
        for (ModuleEntry.Requires r : arr) {
            writeString(out, r.moduleName());
            out.writeInt(r.flags());
            writeString(out, r.version());
        }
    }

    private static ModuleEntry.Requires[] readRequires(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n == 0) return EmptyArrays.REQUIRES;
        ModuleEntry.Requires[] out = new ModuleEntry.Requires[n];
        for (int i = 0; i < n; i++) {
            out[i] = new ModuleEntry.Requires(readString(in), in.readInt(), readString(in));
        }
        return out;
    }

    private static void writeExports(DataOutputStream out, ModuleEntry.Exports[] arr) throws IOException {
        out.writeInt(arr.length);
        for (ModuleEntry.Exports e : arr) {
            writeString(out, e.packageJvm());
            writeStringArray(out, e.toModules());
            out.writeInt(e.flags());
        }
    }

    private static ModuleEntry.Exports[] readExports(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n == 0) return EmptyArrays.EXPORTS;
        ModuleEntry.Exports[] out = new ModuleEntry.Exports[n];
        for (int i = 0; i < n; i++) {
            out[i] = new ModuleEntry.Exports(readString(in), readStringArray(in), in.readInt());
        }
        return out;
    }

    private static void writeOpens(DataOutputStream out, ModuleEntry.Opens[] arr) throws IOException {
        out.writeInt(arr.length);
        for (ModuleEntry.Opens e : arr) {
            writeString(out, e.packageJvm());
            writeStringArray(out, e.toModules());
            out.writeInt(e.flags());
        }
    }

    private static ModuleEntry.Opens[] readOpens(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n == 0) return EmptyArrays.OPENS;
        ModuleEntry.Opens[] out = new ModuleEntry.Opens[n];
        for (int i = 0; i < n; i++) {
            out[i] = new ModuleEntry.Opens(readString(in), readStringArray(in), in.readInt());
        }
        return out;
    }

    private static void writeProvides(DataOutputStream out, ModuleEntry.Provides[] arr) throws IOException {
        out.writeInt(arr.length);
        for (ModuleEntry.Provides p : arr) {
            writeString(out, p.serviceJvm());
            writeStringArray(out, p.implJvms());
        }
    }

    private static ModuleEntry.Provides[] readProvides(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n == 0) return EmptyArrays.PROVIDES;
        ModuleEntry.Provides[] out = new ModuleEntry.Provides[n];
        for (int i = 0; i < n; i++) {
            out[i] = new ModuleEntry.Provides(readString(in), readStringArray(in));
        }
        return out;
    }

    private static void writeStringArray(DataOutputStream out, String[] arr) throws IOException {
        out.writeInt(arr.length);
        for (String s : arr) {
            writeString(out, s);
        }
    }

    private static String[] readStringArray(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n == 0) return EmptyArrays.STRING;
        String[] out = new String[n];
        for (int i = 0; i < n; i++) {
            out[i] = readString(in);
        }
        return out;
    }

    private static void writeString(DataOutputStream out, String s) throws IOException {
        if (s == null) {
            out.writeInt(-1);
            return;
        }
        byte[] utf = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(utf.length);
        out.write(utf);
    }

    private static String readString(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0) return null;
        byte[] utf = in.readNBytes(n);
        return new String(utf, StandardCharsets.UTF_8);
    }
}
