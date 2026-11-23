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
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import ch.castleridge.javals.indexing.identifier.IdentifierResource;
import ch.castleridge.javals.indexing.model.ModuleEntry;
import ch.castleridge.javals.indexing.model.TypeEntry;
import ch.castleridge.javals.indexing.scan.DirInput;
import ch.castleridge.javals.indexing.scan.InputSource;
import ch.castleridge.javals.indexing.scan.JarInput;
import ch.castleridge.javals.indexing.scan.JrtInput;

/**
 * TCP client {@link IndexServerSession}. Failed RPCs return empty results
 * (reads) or swallow errors after logging to stderr (writes), matching the
 * design boundary that a down shard omits its sources.
 */
public final class RemoteIndexServerSession implements IndexServerSession {

    private final Socket socket;
    private final Object ioLock = new Object();
    private volatile Set<String> interest = Set.of();
    private volatile boolean closed;
    private volatile boolean failed;

    public RemoteIndexServerSession(String host, int port) throws IOException {
        this.socket = new Socket();
        this.socket.connect(new InetSocketAddress(host, port), 10_000);
        this.socket.setTcpNoDelay(true);
        this.socket.setSoTimeout(120_000);
    }

    /**
     * Parse {@code host:port} (IPv6 in brackets supported loosely as last {@code :}).
     */
    public static RemoteIndexServerSession connect(String endpoint) throws IOException {
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalArgumentException("endpoint must be non-blank");
        }
        int colon = endpoint.lastIndexOf(':');
        if (colon <= 0 || colon == endpoint.length() - 1) {
            throw new IllegalArgumentException("endpoint must be host:port: " + endpoint);
        }
        String host = endpoint.substring(0, colon);
        int port = Integer.parseInt(endpoint.substring(colon + 1));
        return new RemoteIndexServerSession(host, port);
    }

    @Override
    public void setInterestFilter(Set<String> sourceUris) {
        Set<String> next = sourceUris == null || sourceUris.isEmpty()
                ? Set.of()
                : Set.copyOf(sourceUris);
        interest = next;
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bos);
            out.writeByte(IndexServerProtocol.OP_SET_FILTER);
            IndexServerFraming.writeStringSet(out, next);
            out.flush();
            call(bos.toByteArray());
        } catch (IOException e) {
            markFailed(e);
        }
    }

    @Override
    public Set<String> interestFilter() {
        return interest;
    }

    @Override
    public void ensureIndexed(InputSource source) {
        if (source instanceof DirInput) {
            throw new IllegalArgumentException("DirInput cannot be delegated to a remote index server");
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bos);
            out.writeByte(IndexServerProtocol.OP_ENSURE_INDEXED);
            writeInputSource(out, source);
            out.flush();
            call(bos.toByteArray());
        } catch (IOException e) {
            markFailed(e);
        }
    }

    @Override
    public void dropSource(String sourceUri) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bos);
            out.writeByte(IndexServerProtocol.OP_DROP_SOURCE);
            IndexServerFraming.writeString(out, sourceUri);
            out.flush();
            call(bos.toByteArray());
        } catch (IOException e) {
            markFailed(e);
        }
        Set<String> current = interest;
        if (sourceUri != null && current.contains(sourceUri)) {
            java.util.LinkedHashSet<String> next = new java.util.LinkedHashSet<>(current);
            next.remove(sourceUri);
            interest = Set.copyOf(next);
        }
    }

    @Override
    public List<TypeEntry> getAll(String jvmName) {
        return readTypes(IndexServerProtocol.OP_GET_ALL, out ->
                IndexServerFraming.writeString(out, jvmName));
    }

    @Override
    public boolean contains(String jvmName) {
        return readBool(IndexServerProtocol.OP_CONTAINS, out ->
                IndexServerFraming.writeString(out, jvmName));
    }

    @Override
    public boolean hasPackage(String packageJvm) {
        return readBool(IndexServerProtocol.OP_HAS_PACKAGE, out ->
                IndexServerFraming.writeString(out, packageJvm));
    }

    @Override
    public List<TypeEntry> listPackage(String packageJvm, boolean recurse) {
        return readTypes(IndexServerProtocol.OP_LIST_PACKAGE, out -> {
            IndexServerFraming.writeString(out, packageJvm);
            out.writeBoolean(recurse);
        });
    }

    @Override
    public List<TypeEntry> searchTypesBySimpleNamePrefix(String prefix, int limit) {
        return readTypes(IndexServerProtocol.OP_SEARCH_PREFIX, out -> {
            IndexServerFraming.writeString(out, prefix);
            out.writeInt(limit);
        });
    }

    @Override
    public List<IdentifierResource> resourcesContaining(String simpleName) {
        return readResources(IndexServerProtocol.OP_RESOURCES_CONTAINING, out ->
                IndexServerFraming.writeString(out, simpleName));
    }

    @Override
    public boolean supportsResourcesMatching() {
        return readBool(IndexServerProtocol.OP_SUPPORTS_MATCHING, out -> {});
    }

    @Override
    public List<IdentifierResource> resourcesMatching(String query, int limit) {
        return readResources(IndexServerProtocol.OP_RESOURCES_MATCHING, out -> {
            IndexServerFraming.writeString(out, query);
            out.writeInt(limit);
        });
    }

    @Override
    public List<ModuleEntry> getAllModules(String moduleName) {
        return readModules(IndexServerProtocol.OP_GET_ALL_MODULES, out ->
                IndexServerFraming.writeString(out, moduleName));
    }

    @Override
    public List<ModuleEntry> allModules() {
        return readModules(IndexServerProtocol.OP_ALL_MODULES, out -> {});
    }

    @Override
    public List<ModuleEntry> modulesForSourceUri(String sourceUri) {
        return readModules(IndexServerProtocol.OP_MODULES_FOR_SOURCE, out ->
                IndexServerFraming.writeString(out, sourceUri));
    }

    @Override
    public Set<String> packagesInPackageRoot(String packageRootUri) {
        return readStrings(IndexServerProtocol.OP_PACKAGES_IN_ROOT, out ->
                IndexServerFraming.writeString(out, packageRootUri));
    }

    @Override
    public boolean packageRootDeclares(String packageRootUri, String packageJvm) {
        return readBool(IndexServerProtocol.OP_PACKAGE_ROOT_DECLARES, out -> {
            IndexServerFraming.writeString(out, packageRootUri);
            IndexServerFraming.writeString(out, packageJvm);
        });
    }

    @Override
    public Set<String> packageRootsDeclaring(String packageJvm) {
        return readStrings(IndexServerProtocol.OP_PACKAGE_ROOTS_DECLARING, out ->
                IndexServerFraming.writeString(out, packageJvm));
    }

    @Override
    public Collection<TypeEntry> all() {
        return readTypes(IndexServerProtocol.OP_ALL, out -> {});
    }

    @Override
    public int size() {
        return readInt(IndexServerProtocol.OP_SIZE);
    }

    @Override
    public int entryCount() {
        return readInt(IndexServerProtocol.OP_ENTRY_COUNT);
    }

    @Override
    public int moduleCount() {
        return readInt(IndexServerProtocol.OP_MODULE_COUNT);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bos.write(IndexServerProtocol.OP_CLOSE);
            call(bos.toByteArray());
        } catch (IOException ignored) {
            // closing
        }
        try {
            socket.close();
        } catch (IOException ignored) {
            // closing
        }
    }

    private interface PayloadWriter {
        void write(DataOutputStream out) throws IOException;
    }

    private List<TypeEntry> readTypes(byte op, PayloadWriter writer) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(call(request(op, writer))));
            return IndexServerFraming.readTypes(in);
        } catch (IOException e) {
            markFailed(e);
            return List.of();
        }
    }

    private List<ModuleEntry> readModules(byte op, PayloadWriter writer) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(call(request(op, writer))));
            return IndexServerFraming.readModules(in);
        } catch (IOException e) {
            markFailed(e);
            return List.of();
        }
    }

    private List<IdentifierResource> readResources(byte op, PayloadWriter writer) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(call(request(op, writer))));
            return IndexServerFraming.readResources(in);
        } catch (IOException e) {
            markFailed(e);
            return List.of();
        }
    }

    private Set<String> readStrings(byte op, PayloadWriter writer) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(call(request(op, writer))));
            return IndexServerFraming.readStringSet(in);
        } catch (IOException e) {
            markFailed(e);
            return Set.of();
        }
    }

    private boolean readBool(byte op, PayloadWriter writer) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(call(request(op, writer))));
            return in.readBoolean();
        } catch (IOException e) {
            markFailed(e);
            return false;
        }
    }

    private int readInt(byte op) {
        try {
            DataInputStream in = new DataInputStream(
                    new ByteArrayInputStream(call(request(op, out -> {}))));
            return in.readInt();
        } catch (IOException e) {
            markFailed(e);
            return 0;
        }
    }

    private static byte[] request(byte op, PayloadWriter writer) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        out.writeByte(op);
        writer.write(out);
        out.flush();
        return bos.toByteArray();
    }

    private byte[] call(byte[] request) throws IOException {
        if (closed || failed) {
            throw new IOException("index server session unavailable");
        }
        synchronized (ioLock) {
            IndexServerFraming.writeMessage(socket.getOutputStream(), request);
            byte[] response = IndexServerFraming.readMessage(socket.getInputStream());
            if (response.length == 0) {
                throw new IOException("empty response");
            }
            if (response[0] == IndexServerProtocol.STATUS_ERROR) {
                DataInputStream in = new DataInputStream(
                        new ByteArrayInputStream(response, 1, response.length - 1));
                throw new IOException(IndexServerFraming.readString(in));
            }
            if (response[0] != IndexServerProtocol.STATUS_OK) {
                throw new IOException("bad status: " + response[0]);
            }
            byte[] payload = new byte[response.length - 1];
            System.arraycopy(response, 1, payload, 0, payload.length);
            return payload;
        }
    }

    private static void writeInputSource(DataOutputStream out, InputSource source) throws IOException {
        switch (source) {
            case JarInput jar -> {
                out.writeByte(IndexServerProtocol.SOURCE_JAR);
                IndexServerFraming.writeString(out, jar.jar().toAbsolutePath().toString());
            }
            case JrtInput jrt -> {
                out.writeByte(IndexServerProtocol.SOURCE_JRT);
                IndexServerFraming.writeString(out, jrt.javaHome.toAbsolutePath().toString());
            }
            case DirInput ignored ->
                    throw new IllegalArgumentException("DirInput not supported remotely");
        }
    }

    private void markFailed(IOException e) {
        failed = true;
        System.err.println("index-server session error: " + e.getMessage());
    }

    /** Package-visible for tests. */
    boolean failed() {
        return failed;
    }
}
