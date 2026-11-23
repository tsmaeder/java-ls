/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.cli;

import ch.castleridge.javals.indexing.shard.IndexTcpServer;

/**
 * Standalone index-server process. Started independently of the language
 * server; the orchestrator then passes {@code host:port} via LS init options.
 *
 * <pre>
 *   IndexServerMain --bind 127.0.0.1:0
 *   IndexServerMain --bind 127.0.0.1:9741 --id maven
 * </pre>
 *
 * Port {@code 0} asks the OS for an ephemeral port; the chosen port is
 * printed as {@code INDEX_SERVER_PORT=&lt;n&gt;} on stdout.
 */
public final class IndexServerMain {

    private IndexServerMain() {}

    public static void main(String[] args) throws Exception {
        String bind = "127.0.0.1:0";
        String id = null;
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if ("--bind".equals(a) && i + 1 < args.length) {
                bind = args[++i];
            } else if ("--id".equals(a) && i + 1 < args.length) {
                id = args[++i];
            } else if ("--help".equals(a) || "-h".equals(a)) {
                usage();
                return;
            } else {
                System.err.println("Unknown argument: " + a);
                usage();
                System.exit(2);
            }
        }

        int colon = bind.lastIndexOf(':');
        if (colon < 0) {
            System.err.println("--bind must be host:port");
            System.exit(2);
        }
        String host = bind.substring(0, colon);
        int port = Integer.parseInt(bind.substring(colon + 1));

        try (IndexTcpServer server = new IndexTcpServer(port)) {
            // Re-bind note: IndexTcpServer binds in ctor; host is currently ignored
            // beyond documentation (listen on all interfaces via port only).
            server.start();
            System.out.println("INDEX_SERVER_PORT=" + server.port());
            if (id != null) {
                System.out.println("INDEX_SERVER_ID=" + id);
            }
            System.out.println("INDEX_SERVER_HOST=" + (host.isEmpty() ? "127.0.0.1" : host));
            System.out.flush();
            Thread.currentThread().join();
        }
    }

    private static void usage() {
        System.err.println("Usage: IndexServerMain [--bind host:port] [--id name]");
    }
}
