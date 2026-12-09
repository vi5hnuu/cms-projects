package com.example.objectstore;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Six real data nodes (the same DataNode class the containers run) on local ports, shared by all integration
 * tests. Tests stop, restart or hang them to play node loss; the files on "disk" can be inspected and damaged.
 */
final class LocalDataNodes {
    static final int COUNT = 6;
    private static final Path ROOT;
    private static final int[] PORTS = new int[COUNT];
    private static final DataNode[] NODES = new DataNode[COUNT];
    private static final ServerSocket[] HUNG = new ServerSocket[COUNT];

    static {
        try {
            ROOT = Files.createTempDirectory("datanodes");
            for (int i = 0; i < COUNT; i++) {
                NODES[i] = DataNode.start(0, dir(i));
                PORTS[i] = NODES[i].port();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private LocalDataNodes() {
    }

    static String urls() {
        return IntStream.range(0, COUNT).mapToObj(i -> "http://127.0.0.1:" + PORTS[i]).collect(Collectors.joining(","));
    }

    static Path dir(int i) {
        return ROOT.resolve("dn" + i);
    }

    static synchronized void stop(int i) {
        if (NODES[i] != null) NODES[i].stop();
        NODES[i] = null;
    }

    /** Accepts connections on the node's port but never answers: a stuck disk or a frozen process. */
    static synchronized void hang(int i) throws IOException {
        stop(i);
        HUNG[i] = new ServerSocket();
        HUNG[i].setReuseAddress(true);
        HUNG[i].bind(new InetSocketAddress(PORTS[i]));
    }

    /** Restarts every stopped or hung node with its old files. */
    static synchronized void startAll() throws IOException {
        for (int i = 0; i < COUNT; i++) {
            if (HUNG[i] != null) {
                HUNG[i].close();
                HUNG[i] = null;
            }
            if (NODES[i] == null) NODES[i] = DataNode.start(PORTS[i], dir(i));
        }
    }

    /** Object IDs that have at least one chunk file on node i. */
    static Set<ObjectId> objectIds(int i) throws IOException {
        try (Stream<Path> files = Files.list(dir(i))) {
            return files.map(p -> p.getFileName().toString()).filter(n -> !n.endsWith(".tmp"))
                    .map(n -> ObjectId.parse(n.substring(0, 36))).collect(Collectors.toSet());
        }
    }

    static Path chunkFile(int i, ObjectId id, int segment) {
        return dir(i).resolve(DataNodes.chunkName(id, segment, i));
    }
}
