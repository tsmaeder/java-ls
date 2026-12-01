/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import java.io.ByteArrayOutputStream;

import ch.castleridge.javals.indexing.model.ModuleEntry;
import ch.castleridge.javals.indexing.model.StringInterner;

/** Compact encoding of {@link ModuleEntry} using a {@link StringInterner}. */
final class ModuleEntryCodec {

    private ModuleEntryCodec() {}

    static byte[] encode(ModuleEntry m, StringInterner strings) {
        WireWriter w = new WireWriter(strings);
        w.writeString(m.resourcePath());
        w.writeString(m.sourceUri());
        w.writeString(m.name());
        w.writeString(m.version());
        w.writeVarInt(m.flags());
        w.writeVarInt(m.requires().length);
        for (ModuleEntry.Requires r : m.requires()) {
            w.writeString(r.moduleName());
            w.writeVarInt(r.flags());
            w.writeString(r.version());
        }
        w.writeVarInt(m.exports().length);
        for (ModuleEntry.Exports e : m.exports()) {
            w.writeString(e.packageJvm());
            w.writeStringArray(e.toModules());
            w.writeVarInt(e.flags());
        }
        w.writeVarInt(m.opens().length);
        for (ModuleEntry.Opens o : m.opens()) {
            w.writeString(o.packageJvm());
            w.writeStringArray(o.toModules());
            w.writeVarInt(o.flags());
        }
        w.writeStringArray(m.uses());
        w.writeVarInt(m.provides().length);
        for (ModuleEntry.Provides p : m.provides()) {
            w.writeString(p.serviceJvm());
            w.writeStringArray(p.implJvms());
        }
        w.writeStringArray(m.packages());
        w.writeString(m.mainClass());
        return w.toByteArray();
    }

    static ModuleEntry decode(byte[] blob, StringInterner strings) {
        WireReader r = new WireReader(blob, strings);
        String resourcePath = r.readString();
        String sourceUri = r.readString();
        String name = r.readString();
        String version = r.readString();
        int flags = r.readVarInt();
        int reqN = r.readVarInt();
        ModuleEntry.Requires[] requires = new ModuleEntry.Requires[reqN];
        for (int i = 0; i < reqN; i++) {
            requires[i] = new ModuleEntry.Requires(r.readString(), r.readVarInt(), r.readString());
        }
        int expN = r.readVarInt();
        ModuleEntry.Exports[] exports = new ModuleEntry.Exports[expN];
        for (int i = 0; i < expN; i++) {
            exports[i] = new ModuleEntry.Exports(r.readString(), r.readStringArray(), r.readVarInt());
        }
        int openN = r.readVarInt();
        ModuleEntry.Opens[] opens = new ModuleEntry.Opens[openN];
        for (int i = 0; i < openN; i++) {
            opens[i] = new ModuleEntry.Opens(r.readString(), r.readStringArray(), r.readVarInt());
        }
        String[] uses = r.readStringArray();
        int provN = r.readVarInt();
        ModuleEntry.Provides[] provides = new ModuleEntry.Provides[provN];
        for (int i = 0; i < provN; i++) {
            provides[i] = new ModuleEntry.Provides(r.readString(), r.readStringArray());
        }
        String[] packages = r.readStringArray();
        String mainClass = r.readString();
        return new ModuleEntry(resourcePath, sourceUri, name, version, flags,
                requires, exports, opens, uses, provides, packages, mainClass);
    }

    static ModuleEntry withSourceUri(ModuleEntry m, String sourceUri) {
        if (m == null || sourceUri == null || sourceUri.equals(m.sourceUri())) {
            return m;
        }
        return new ModuleEntry(m.resourcePath(), sourceUri, m.name(), m.version(), m.flags(),
                m.requires(), m.exports(), m.opens(), m.uses(), m.provides(), m.packages(),
                m.mainClass());
    }

    private static final class WireWriter {
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream(256);
        private final StringInterner strings;

        WireWriter(StringInterner strings) {
            this.strings = strings;
        }

        void writeString(String s) {
            writeUnsignedVarInt(strings.intern(s));
        }

        void writeStringArray(String[] arr) {
            String[] a = arr == null ? new String[0] : arr;
            writeVarInt(a.length);
            for (String s : a) writeString(s);
        }

        void writeVarInt(int value) {
            writeUnsignedVarInt((value << 1) ^ (value >> 31));
        }

        private void writeUnsignedVarInt(int value) {
            while ((value & ~0x7F) != 0) {
                buf.write((value & 0x7F) | 0x80);
                value >>>= 7;
            }
            buf.write(value);
        }

        byte[] toByteArray() {
            return buf.toByteArray();
        }
    }

    private static final class WireReader {
        private final byte[] data;
        private final StringInterner strings;
        private int pos;

        WireReader(byte[] data, StringInterner strings) {
            this.data = data;
            this.strings = strings;
        }

        String readString() {
            return strings.get(readUnsignedVarInt());
        }

        String[] readStringArray() {
            int n = readVarInt();
            String[] out = new String[n];
            for (int i = 0; i < n; i++) out[i] = readString();
            return out;
        }

        int readVarInt() {
            int raw = readUnsignedVarInt();
            return (raw >>> 1) ^ -(raw & 1);
        }

        private int readUnsignedVarInt() {
            int result = 0;
            int shift = 0;
            while (true) {
                if (pos >= data.length) throw new IllegalArgumentException("truncated module blob");
                byte b = data[pos++];
                result |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) return result;
                shift += 7;
                if (shift > 35) throw new IllegalArgumentException("malformed varint");
            }
        }
    }
}
