/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cache;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import ch.castleridge.javals.indexing.bloom.IdentifierBloomFilter;
import ch.castleridge.javals.indexing.identifier.BloomIdentifierIndex;
import ch.castleridge.javals.indexing.identifier.IdentifierIndex;
import ch.castleridge.javals.indexing.identifier.IdentifierIndexKind;
import ch.castleridge.javals.indexing.index.InMemoryIndex;
import ch.castleridge.javals.indexing.model.ModuleEntry;
import ch.castleridge.javals.indexing.model.StringInterner;
import ch.castleridge.javals.indexing.model.StringTable;
import ch.castleridge.javals.indexing.model.TypeEntryCodec;
import ch.castleridge.javals.indexing.scan.SourceFingerprint;

/**
 * Binary {@code .jix} encode/decode for a per-source index slice.
 *
 * <pre>
 * [magic: 4 bytes "JIX1"]
 * [formatVersion: u32]
 * [flags: u32]              // low 8 bits = IdentifierIndexKind ordinal
 * [fingerprintSize: u64]
 * [fingerprintMtime: u64]
 * [logicalIdUtf8: u32-len + bytes]
 * [stringCount: u32][utf8…] // count includes id 0; then count-1 strings for ids 1..n-1
 * [typeBlobCount: u32][u32-len + bytes]…
 * [moduleCount: u32][u32-len + bytes]…
 * [identifierSection]
 * </pre>
 */
public final class IndexCacheFormat {

    public static final int FORMAT_VERSION = 1;
    private static final byte[] MAGIC = {'J', 'I', 'X', '1'};

    private IndexCacheFormat() {}

    public record Header(
            int formatVersion,
            IdentifierIndexKind identifierKind,
            SourceFingerprint fingerprint,
            String logicalId) {}

    /**
     * Encode a captured {@link CacheWritePayload} to {@code out}. Type blobs
     * are written against a file-local string table (no TypeEntry graph).
     * Process-encoded blobs are reinterned; already-local temp blobs are
     * reinterned from their captured local table (or written after copying
     * that table and encoding modules into it).
     */
    public static void write(OutputStream out, CacheKey key, SourceFingerprint fingerprint,
                             CacheWritePayload payload) throws IOException {
        if (key == null || fingerprint == null || payload == null) {
            throw new IllegalArgumentException("key, fingerprint, and payload are required");
        }
        FileLocalStringTable strings;
        List<byte[]> typeBlobs = new ArrayList<>();
        byte[][] sourceBlobs = payload.typeBlobs();
        if (payload.localStringTable() != null) {
            strings = FileLocalStringTable.fromStrings(payload.localStringTable());
            for (byte[] blob : sourceBlobs) {
                if (blob == null) continue;
                // Ids already refer to the captured local table; keep as-is.
                typeBlobs.add(blob);
            }
        } else {
            strings = new FileLocalStringTable();
            for (byte[] processBlob : sourceBlobs) {
                if (processBlob == null) continue;
                typeBlobs.add(TypeEntryCodec.reintern(
                        processBlob, StringInterner.PROCESS, strings, null));
            }
        }
        List<byte[]> moduleBlobs = new ArrayList<>(payload.modules().size());
        for (ModuleEntry module : payload.modules()) {
            if (module == null) continue;
            moduleBlobs.add(ModuleEntryCodec.encode(module, strings));
        }

        DataOutputStream data = new DataOutputStream(new BufferedOutputStream(out, 1 << 20));
        data.write(MAGIC);
        data.writeInt(FORMAT_VERSION);
        data.writeInt(payload.identifierKind().ordinal());
        data.writeLong(fingerprint.size());
        data.writeLong(fingerprint.mtimeMillis());
        writeUtf8(data, key.id());

        List<String> table = strings.strings();
        data.writeInt(table.size());
        for (int i = 1; i < table.size(); i++) {
            writeUtf8(data, table.get(i));
        }

        data.writeInt(typeBlobs.size());
        for (byte[] blob : typeBlobs) {
            data.writeInt(blob.length);
            data.write(blob);
        }
        data.writeInt(moduleBlobs.size());
        for (byte[] blob : moduleBlobs) {
            data.writeInt(blob.length);
            data.write(blob);
        }
        writeIdentifiers(data, payload.identifierKind(), payload.identifiers());
        data.flush();
    }

    public static void writeFile(Path file, CacheKey key, SourceFingerprint fingerprint,
                                 CacheWritePayload payload) throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp)) {
            write(out, key, fingerprint, payload);
        }
        try {
            Files.move(tmp, file,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicFailed) {
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Convenience for tests that still hold an {@link InMemoryIndex}. */
    public static void writeFile(Path file, CacheKey key, SourceFingerprint fingerprint,
                                 InMemoryIndex index) throws IOException {
        writeFile(file, key, fingerprint, CacheWritePayload.capture(index));
    }

    /**
     * Read header only; returns null if magic/version unsupported or truncated.
     */
    public static Header readHeader(InputStream in) throws IOException {
        DataInputStream data = in instanceof DataInputStream d
                ? d
                : new DataInputStream(new BufferedInputStream(in));
        byte[] magic = data.readNBytes(4);
        if (magic.length != 4 || magic[0] != MAGIC[0] || magic[1] != MAGIC[1]
                || magic[2] != MAGIC[2] || magic[3] != MAGIC[3]) {
            return null;
        }
        int version = data.readInt();
        if (version != FORMAT_VERSION) {
            return null;
        }
        int flags = data.readInt();
        IdentifierIndexKind kind = kindFromFlags(flags);
        long size = data.readLong();
        long mtime = data.readLong();
        String logicalId = readUtf8(data);
        return new Header(version, kind, new SourceFingerprint(size, mtime), logicalId);
    }

    /**
     * Load a cache file into a new {@link InMemoryIndex}, rewriting every
     * {@code sourceUri} to {@code liveSourceUri}.
     */
    public static InMemoryIndex read(InputStream in, String liveSourceUri,
                                     IdentifierIndexKind expectedKind) throws IOException {
        DataInputStream data = new DataInputStream(new BufferedInputStream(in, 1 << 20));
        Header header = readHeader(data);
        if (header == null) {
            throw new IOException("invalid or unsupported jix header");
        }
        if (expectedKind != null && header.identifierKind() != expectedKind) {
            throw new IOException("identifier kind mismatch: file="
                    + header.identifierKind() + " expected=" + expectedKind);
        }
        IndexCacheSlice slice = readBody(data, header.identifierKind(), liveSourceUri);
        InMemoryIndex index = new InMemoryIndex(header.identifierKind());
        index.importCacheSlice(slice.processTypeBlobs(), slice.modules(), slice.identifiers());
        return index;
    }

    /**
     * Validate header against {@code key}/{@code fingerprint}/{@code kind} and
     * return a slice ready to import into the live index. Null on miss.
     */
    public static IndexCacheSlice readSliceIfValid(InputStream in, CacheKey key,
                                                   SourceFingerprint fingerprint,
                                                   String liveSourceUri,
                                                   IdentifierIndexKind kind) throws IOException {
        DataInputStream data = new DataInputStream(new BufferedInputStream(in, 1 << 20));
        Header header = readHeader(data);
        if (header == null) {
            return null;
        }
        if (key != null && !key.id().equals(header.logicalId())) {
            return null;
        }
        if (kind != null && header.identifierKind() != kind) {
            return null;
        }
        if (fingerprint != null && !fingerprint.equals(header.fingerprint())) {
            return null;
        }
        return readBody(data, header.identifierKind(), liveSourceUri);
    }

    private static IndexCacheSlice readBody(DataInputStream data, IdentifierIndexKind kind,
                                            String liveSourceUri) throws IOException {
        int stringCount = data.readInt();
        if (stringCount < 1) {
            throw new IOException("invalid string table size: " + stringCount);
        }
        List<String> strings = new ArrayList<>(stringCount);
        strings.add(null);
        for (int i = 1; i < stringCount; i++) {
            strings.add(readUtf8(data));
        }
        // Intern each unique file-local string once, then rewrite blob ids
        // via the map (avoids per-occurrence StringTable.intern in reintern).
        int[] localToProcess = StringTable.internAll(strings);
        FileLocalStringTable table = FileLocalStringTable.fromStrings(strings);

        int typeCount = data.readInt();
        byte[][] rawBlobs = new byte[typeCount][];
        for (int i = 0; i < typeCount; i++) {
            rawBlobs[i] = readBlob(data);
        }
        byte[][] processBlobs = new byte[typeCount][];
        for (int i = 0; i < typeCount; i++) {
            processBlobs[i] = TypeEntryCodec.remapStringIds(
                    rawBlobs[i], localToProcess, liveSourceUri);
        }

        int moduleCount = data.readInt();
        List<ModuleEntry> modules = new ArrayList<>(moduleCount);
        for (int i = 0; i < moduleCount; i++) {
            byte[] blob = readBlob(data);
            ModuleEntry module = ModuleEntryCodec.decode(blob, table);
            modules.add(ModuleEntryCodec.withSourceUri(module, liveSourceUri));
        }

        IdentifierIndex idScratch = IdentifierIndex.create(kind);
        readIdentifiersInto(data, idScratch, liveSourceUri, kind);
        return new IndexCacheSlice(processBlobs, List.copyOf(modules), idScratch);
    }

    public static InMemoryIndex readFile(Path file, String liveSourceUri,
                                         IdentifierIndexKind expectedKind) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return read(in, liveSourceUri, expectedKind);
        }
    }

    /**
     * Peek header from a file without loading the body. Returns null on
     * missing/corrupt/unsupported files.
     */
    public static Header peekHeader(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        try (InputStream in = Files.newInputStream(file)) {
            return readHeader(in);
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeIdentifiers(DataOutputStream data, IdentifierIndexKind kind,
                                         IdentifierIndex ids) throws IOException {
        data.writeInt(kind.ordinal());
        if (kind == IdentifierIndexKind.BLOOM && ids instanceof BloomIdentifierIndex bloom) {
            List<BloomRow> rows = new ArrayList<>();
            bloom.forEachFilter((sourceUri, resourcePath, filter) ->
                    rows.add(new BloomRow(resourcePath, filter)));
            data.writeInt(rows.size());
            for (BloomRow row : rows) {
                writeUtf8(data, row.resourcePath());
                IdentifierBloomFilter f = row.filter();
                data.writeInt(f.bitCount());
                data.writeInt(f.hashCount());
                long[] bits = f.bitsRef();
                data.writeInt(bits.length);
                for (long bit : bits) {
                    data.writeLong(bit);
                }
            }
            return;
        }
        List<IdRow> rows = new ArrayList<>();
        if (ids != null) {
            ids.forEachRegistration((res, names) ->
                    rows.add(new IdRow(res.resourcePath(), List.copyOf(names))));
        }
        data.writeInt(rows.size());
        for (IdRow row : rows) {
            writeUtf8(data, row.resourcePath());
            data.writeInt(row.names().size());
            for (String name : row.names()) {
                writeUtf8(data, name);
            }
        }
    }

    private static void readIdentifiersInto(DataInputStream data, IdentifierIndex into,
                                            String liveSourceUri, IdentifierIndexKind kind)
            throws IOException {
        int storedKindOrd = data.readInt();
        IdentifierIndexKind storedKind = kindFromFlags(storedKindOrd);
        int rowCount = data.readInt();
        if (storedKind == IdentifierIndexKind.BLOOM && kind == IdentifierIndexKind.BLOOM
                && into instanceof BloomIdentifierIndex bloom) {
            for (int i = 0; i < rowCount; i++) {
                String resourcePath = readUtf8(data);
                int bitCount = data.readInt();
                int hashCount = data.readInt();
                int wordCount = data.readInt();
                long[] bits = new long[wordCount];
                for (int w = 0; w < wordCount; w++) {
                    bits[w] = data.readLong();
                }
                bloom.registerFilter(liveSourceUri, resourcePath,
                        IdentifierBloomFilter.fromBits(bits, bitCount, hashCount));
            }
            return;
        }
        for (int i = 0; i < rowCount; i++) {
            String resourcePath = readUtf8(data);
            if (storedKind == IdentifierIndexKind.BLOOM) {
                throw new IOException("cannot load bloom identifier section into " + kind);
            }
            int nameCount = data.readInt();
            List<String> names = new ArrayList<>(nameCount);
            for (int n = 0; n < nameCount; n++) {
                names.add(readUtf8(data));
            }
            into.register(liveSourceUri, resourcePath, names);
        }
    }

    private static IdentifierIndexKind kindFromFlags(int flags) {
        int ord = flags & 0xFF;
        IdentifierIndexKind[] values = IdentifierIndexKind.values();
        if (ord < 0 || ord >= values.length) {
            return IdentifierIndexKind.BLOOM;
        }
        return values[ord];
    }

    private static void writeUtf8(DataOutputStream data, String s) throws IOException {
        byte[] bytes = (s == null ? "" : s).getBytes(StandardCharsets.UTF_8);
        data.writeInt(bytes.length);
        data.write(bytes);
    }

    private static String readUtf8(DataInputStream data) throws IOException {
        int len = data.readInt();
        if (len < 0) throw new IOException("negative utf length");
        byte[] bytes = data.readNBytes(len);
        if (bytes.length != len) throw new IOException("truncated utf8");
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static byte[] readBlob(DataInputStream data) throws IOException {
        int len = data.readInt();
        if (len < 0) throw new IOException("negative blob length");
        byte[] bytes = data.readNBytes(len);
        if (bytes.length != len) throw new IOException("truncated blob");
        return bytes;
    }

    private record BloomRow(String resourcePath, IdentifierBloomFilter filter) {}

    private record IdRow(String resourcePath, List<String> names) {}
}
