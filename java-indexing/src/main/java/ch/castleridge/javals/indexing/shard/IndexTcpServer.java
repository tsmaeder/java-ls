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
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import ch.castleridge.javals.indexing.FileIndexerRegistry;
import ch.castleridge.javals.indexing.identifier.IdentifierIndexKind;
import ch.castleridge.javals.indexing.scan.InputSource;
import ch.castleridge.javals.indexing.scan.JarInput;
import ch.castleridge.javals.indexing.scan.JrtInput;

/**
 * TCP index server: one shared {@link LocalIndexServer}, one session per connection.
 */
public final class IndexTcpServer implements AutoCloseable {

    private final LocalIndexServer store;
    private final ServerSocket serverSocket;
    private final ExecutorService acceptPool;
    private final ExecutorService sessionPool;
    private final AtomicBoolean running = new AtomicBoolean(true);

    public IndexTcpServer(int port) throws IOException {
        this(port, FileIndexerRegistry.defaults(), IdentifierIndexKind.BLOOM);
    }

    public IndexTcpServer(int port, FileIndexerRegistry indexers, IdentifierIndexKind kind)
            throws IOException {
        this.store = new LocalIndexServer(indexers, kind);
        this.serverSocket = new ServerSocket();
        this.serverSocket.setReuseAddress(true);
        this.serverSocket.bind(new InetSocketAddress(port));
        this.acceptPool = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "index-server-accept");
            t.setDaemon(true);
            return t;
        });
        this.sessionPool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "index-server-session");
            t.setDaemon(true);
            return t;
        });
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    public void start() {
        acceptPool.execute(this::acceptLoop);
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                Socket socket = serverSocket.accept();
                sessionPool.execute(() -> handleConnection(socket));
            } catch (SocketException e) {
                if (running.get()) {
                    System.err.println("index-server accept: " + e.getMessage());
                }
                return;
            } catch (IOException e) {
                if (running.get()) {
                    System.err.println("index-server accept: " + e.getMessage());
                }
            }
        }
    }

    private void handleConnection(Socket socket) {
        try (socket; IndexServerSession session = store.openSession()) {
            socket.setTcpNoDelay(true);
            while (running.get() && !socket.isClosed()) {
                byte[] request = IndexServerFraming.readMessage(socket.getInputStream());
                byte[] response = dispatch(session, request);
                IndexServerFraming.writeMessage(socket.getOutputStream(), response);
                if (request.length > 0 && request[0] == IndexServerProtocol.OP_CLOSE) {
                    break;
                }
            }
        } catch (IOException e) {
            // client disconnect is normal
        }
    }

    private static byte[] dispatch(IndexServerSession session, byte[] request) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(request));
            byte op = in.readByte();
            return switch (op) {
                case IndexServerProtocol.OP_SET_FILTER -> {
                    Set<String> filter = IndexServerFraming.readStringSet(in);
                    session.setInterestFilter(filter);
                    yield IndexServerFraming.okEmpty();
                }
                case IndexServerProtocol.OP_ENSURE_INDEXED -> {
                    session.ensureIndexed(readInputSource(in));
                    yield IndexServerFraming.okEmpty();
                }
                case IndexServerProtocol.OP_DROP_SOURCE -> {
                    session.dropSource(IndexServerFraming.readString(in));
                    yield IndexServerFraming.okEmpty();
                }
                case IndexServerProtocol.OP_GET_ALL ->
                        types(session.getAll(IndexServerFraming.readString(in)));
                case IndexServerProtocol.OP_CONTAINS ->
                        bool(session.contains(IndexServerFraming.readString(in)));
                case IndexServerProtocol.OP_HAS_PACKAGE ->
                        bool(session.hasPackage(IndexServerFraming.readString(in)));
                case IndexServerProtocol.OP_LIST_PACKAGE -> {
                    String pkg = IndexServerFraming.readString(in);
                    boolean recurse = in.readBoolean();
                    yield types(session.listPackage(pkg, recurse));
                }
                case IndexServerProtocol.OP_SEARCH_PREFIX -> {
                    String prefix = IndexServerFraming.readString(in);
                    int limit = in.readInt();
                    yield types(session.searchTypesBySimpleNamePrefix(prefix, limit));
                }
                case IndexServerProtocol.OP_RESOURCES_CONTAINING ->
                        resources(session.resourcesContaining(IndexServerFraming.readString(in)));
                case IndexServerProtocol.OP_RESOURCES_MATCHING -> {
                    String query = IndexServerFraming.readString(in);
                    int limit = in.readInt();
                    yield resources(session.resourcesMatching(query, limit));
                }
                case IndexServerProtocol.OP_SUPPORTS_MATCHING ->
                        bool(session.supportsResourcesMatching());
                case IndexServerProtocol.OP_GET_ALL_MODULES ->
                        modules(session.getAllModules(IndexServerFraming.readString(in)));
                case IndexServerProtocol.OP_ALL_MODULES ->
                        modules(session.allModules());
                case IndexServerProtocol.OP_MODULES_FOR_SOURCE ->
                        modules(session.modulesForSourceUri(IndexServerFraming.readString(in)));
                case IndexServerProtocol.OP_PACKAGES_IN_ROOT ->
                        strings(session.packagesInPackageRoot(IndexServerFraming.readString(in)));
                case IndexServerProtocol.OP_PACKAGE_ROOT_DECLARES -> {
                    String root = IndexServerFraming.readString(in);
                    String pkg = IndexServerFraming.readString(in);
                    yield bool(session.packageRootDeclares(root, pkg));
                }
                case IndexServerProtocol.OP_PACKAGE_ROOTS_DECLARING ->
                        strings(session.packageRootsDeclaring(IndexServerFraming.readString(in)));
                case IndexServerProtocol.OP_ALL ->
                        types(session.all());
                case IndexServerProtocol.OP_SIZE ->
                        intVal(session.size());
                case IndexServerProtocol.OP_ENTRY_COUNT ->
                        intVal(session.entryCount());
                case IndexServerProtocol.OP_MODULE_COUNT ->
                        intVal(session.moduleCount());
                case IndexServerProtocol.OP_CLOSE ->
                        IndexServerFraming.okEmpty();
                default -> IndexServerFraming.error("unknown opcode: " + op);
            };
        } catch (Exception e) {
            try {
                return IndexServerFraming.error(e.getClass().getSimpleName() + ": " + e.getMessage());
            } catch (IOException ioe) {
                return new byte[]{IndexServerProtocol.STATUS_ERROR};
            }
        }
    }

    private static InputSource readInputSource(DataInputStream in) throws IOException {
        byte kind = in.readByte();
        String path = IndexServerFraming.readString(in);
        return switch (kind) {
            case IndexServerProtocol.SOURCE_JAR -> new JarInput(Path.of(path));
            case IndexServerProtocol.SOURCE_JRT -> new JrtInput(Path.of(path));
            default -> throw new IOException("unsupported input source kind: " + kind);
        };
    }

    private static byte[] types(java.util.Collection<ch.castleridge.javals.indexing.model.TypeEntry> entries)
            throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        IndexServerFraming.writeTypes(out, entries);
        out.flush();
        return IndexServerFraming.ok(bos.toByteArray());
    }

    private static byte[] modules(java.util.Collection<ch.castleridge.javals.indexing.model.ModuleEntry> entries)
            throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        IndexServerFraming.writeModules(out, entries);
        out.flush();
        return IndexServerFraming.ok(bos.toByteArray());
    }

    private static byte[] resources(
            java.util.Collection<ch.castleridge.javals.indexing.identifier.IdentifierResource> entries)
            throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        IndexServerFraming.writeResources(out, entries);
        out.flush();
        return IndexServerFraming.ok(bos.toByteArray());
    }

    private static byte[] strings(Set<String> set) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        IndexServerFraming.writeStringSet(out, set);
        out.flush();
        return IndexServerFraming.ok(bos.toByteArray());
    }

    private static byte[] bool(boolean v) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        out.writeBoolean(v);
        out.flush();
        return IndexServerFraming.ok(bos.toByteArray());
    }

    private static byte[] intVal(int v) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        out.writeInt(v);
        out.flush();
        return IndexServerFraming.ok(bos.toByteArray());
    }

    @Override
    public void close() throws IOException {
        running.set(false);
        serverSocket.close();
        acceptPool.shutdownNow();
        sessionPool.shutdownNow();
        store.close();
    }
}
