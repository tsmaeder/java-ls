/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.shard;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import ch.castleridge.javals.indexing.identifier.IdentifierResource;
import ch.castleridge.javals.indexing.model.ModuleEntry;
import ch.castleridge.javals.indexing.model.TypeEntry;
import ch.castleridge.javals.indexing.model.TypeEntryCodec;

/** Shared read/write helpers for the length-prefixed index-server protocol. */
final class IndexServerFraming {

    private IndexServerFraming() {}

    static void writeMessage(OutputStream raw, byte[] body) throws IOException {
        DataOutputStream out = new DataOutputStream(raw);
        out.writeInt(body.length);
        out.write(body);
        out.flush();
    }

    static byte[] readMessage(InputStream raw) throws IOException {
        DataInputStream in = new DataInputStream(raw);
        int len = in.readInt();
        if (len < 0 || len > 64 * 1024 * 1024) {
            throw new IOException("invalid message length: " + len);
        }
        return in.readNBytes(len);
    }

    static void writeString(DataOutputStream out, String s) throws IOException {
        if (s == null) {
            out.writeInt(-1);
            return;
        }
        byte[] utf = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(utf.length);
        out.write(utf);
    }

    static String readString(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0) return null;
        return new String(in.readNBytes(n), StandardCharsets.UTF_8);
    }

    static void writeStringSet(DataOutputStream out, Set<String> set) throws IOException {
        out.writeInt(set.size());
        for (String s : set) {
            writeString(out, s);
        }
    }

    static Set<String> readStringSet(DataInputStream in) throws IOException {
        int n = in.readInt();
        Set<String> out = new LinkedHashSet<>(Math.max(4, n));
        for (int i = 0; i < n; i++) {
            out.add(readString(in));
        }
        return Set.copyOf(out);
    }

    static void writeTypes(DataOutputStream out, Collection<TypeEntry> entries) throws IOException {
        out.writeInt(entries.size());
        for (TypeEntry e : entries) {
            byte[] blob = TypeEntryCodec.encodeTransfer(e);
            out.writeInt(blob.length);
            out.write(blob);
        }
    }

    static List<TypeEntry> readTypes(DataInputStream in) throws IOException {
        int n = in.readInt();
        List<TypeEntry> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int len = in.readInt();
            out.add(TypeEntryCodec.decodeTransfer(in.readNBytes(len)));
        }
        return List.copyOf(out);
    }

    static void writeModules(DataOutputStream out, Collection<ModuleEntry> entries) throws IOException {
        out.writeInt(entries.size());
        for (ModuleEntry e : entries) {
            byte[] blob = ModuleEntryCodec.encode(e);
            out.writeInt(blob.length);
            out.write(blob);
        }
    }

    static List<ModuleEntry> readModules(DataInputStream in) throws IOException {
        int n = in.readInt();
        List<ModuleEntry> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int len = in.readInt();
            out.add(ModuleEntryCodec.decode(in.readNBytes(len)));
        }
        return List.copyOf(out);
    }

    static void writeResources(DataOutputStream out, Collection<IdentifierResource> entries)
            throws IOException {
        out.writeInt(entries.size());
        for (IdentifierResource e : entries) {
            writeString(out, e.sourceUri());
            writeString(out, e.resourcePath());
        }
    }

    static List<IdentifierResource> readResources(DataInputStream in) throws IOException {
        int n = in.readInt();
        List<IdentifierResource> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(new IdentifierResource(readString(in), readString(in)));
        }
        return List.copyOf(out);
    }

    static byte[] ok(byte[] payload) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(1 + payload.length);
        bos.write(IndexServerProtocol.STATUS_OK);
        bos.writeBytes(payload);
        return bos.toByteArray();
    }

    static byte[] okEmpty() {
        return new byte[]{IndexServerProtocol.STATUS_OK};
    }

    static byte[] error(String message) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        out.writeByte(IndexServerProtocol.STATUS_ERROR);
        writeString(out, message == null ? "error" : message);
        out.flush();
        return bos.toByteArray();
    }
}
