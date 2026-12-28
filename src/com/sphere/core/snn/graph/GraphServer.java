package com.sphere.core.snn.graph;

import com.sphere.core.commands.components.rootview.Json;
import com.sphere.core.snn.Snn;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The graph cortex kept running, on one platform ('graph serve'): a request a line, answered a line. Started once (the
 * seconds a Python takes to start in WSL), it then writes the program of a graph, or reads a hand's program back into
 * it, in a few hundredths of a second -- what lets the graph follow the code in :scode as it is typed. Each answer finds
 * its request by its id; a cortex that stopped is started again at the next request.
 */
final class GraphServer {

    private static final String MARK = "SNNGRAPH ";

    private final String distro;
    private Process process;
    private BufferedWriter toIt;
    private final AtomicInteger ids = new AtomicInteger();
    private volatile boolean ready;        // it has answered once: warm, its answers come in hundredths of a second
    private volatile boolean warming;
    private final Map<Integer, CompletableFuture<String>> waiting = new ConcurrentHashMap<>();

    GraphServer(String distro) {
        this.distro = distro;
    }

    /** Started when it is not running (its first answer, a ping, says it is ready). */
    synchronized void start() throws IOException {
        if (process != null && process.isAlive()) {
            return;
        }
        final Process p = Snn.cortexProcess(List.of("graph", "serve"), distro, Map.of()).start();
        process = p;
        toIt = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
        final Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    if (!line.startsWith(MARK)) {
                        continue;          // what a request printed by the way
                    }
                    ready = true;
                    final String json = line.substring(MARK.length());
                    final Object id = Json.get(Json.parse(json), "id");
                    final CompletableFuture<String> f = id instanceof Number n ? waiting.remove(n.intValue()) : null;
                    if (f != null) {
                        f.complete(json);
                    }
                }
            } catch (IOException | RuntimeException ended) {
                // the process is gone
            }
            ready = false;
            warming = false;
            for (CompletableFuture<String> f : waiting.values()) {
                f.completeExceptionally(new IOException("the graph cortex stopped"));
            }
            waiting.clear();
        }, "sphere-snn-graph-server");
        reader.setDaemon(true);
        reader.start();
    }

    /**
     * A request answered: its JSON (an object, without its id) sent, the answer's JSON given back; an IOException when
     * the cortex cannot be started or does not answer in time (the caller then starts a cortex for the request).
     */
    String ask(String request, long millis) throws IOException {
        start();
        final int id = ids.incrementAndGet();
        final CompletableFuture<String> f = new CompletableFuture<>();
        waiting.put(id, f);
        synchronized (this) {
            toIt.write("{\"id\":" + id + "," + request.substring(request.indexOf('{') + 1).replace('\n', ' ').replace('\r', ' '));
            toIt.write("\n");
            toIt.flush();
        }
        try {
            return f.get(millis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            waiting.remove(id);
            throw new IOException("the graph cortex did not answer in " + millis / 1000 + " s");
        } catch (ExecutionException e) {
            throw new IOException(e.getCause() == null ? e.getMessage() : e.getCause().getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }

    boolean running() {
        return process != null && process.isAlive();
    }

    /** True once it has answered: the window asks it; before, it asks a cortex started for the request, as it always did. */
    boolean ready() {
        return ready && running();
    }

    /**
     * Started and warmed in the background, never waited for: a Python started in WSL, with the network read, takes from
     * a few seconds to half a minute the first time -- the requests made meanwhile go the way they always went.
     */
    void warm() {
        if (ready() || warming) {
            return;
        }
        warming = true;
        final Thread t = new Thread(() -> {
            try {
                ask("{\"cmd\":\"ping\"}", 600_000);
            } catch (IOException e) {
                // not this time: the next request tries again
            } finally {
                warming = false;
            }
        }, "sphere-snn-graph-server-warm");
        t.setDaemon(true);
        t.start();
    }

    /** Stopped with its window: its stdin closed (it ends by itself), then, if it lingers, ended. */
    synchronized void close() {
        if (process == null) {
            return;
        }
        final Process p = process;
        process = null;
        try {
            toIt.close();
        } catch (IOException ignored) {
            // already gone
        }
        final Thread end = new Thread(() -> {
            try {
                if (!p.waitFor(3, TimeUnit.SECONDS)) {
                    p.descendants().forEach(ProcessHandle::destroyForcibly);
                    p.destroyForcibly();
                }
            } catch (InterruptedException e) {
                p.destroyForcibly();
            }
        }, "sphere-snn-graph-server-end");
        end.setDaemon(true);
        end.start();
    }

    /** A text as a JSON string. */
    static String quoted(String s) {
        final StringBuilder b = new StringBuilder(s.length() + 16).append('"');
        for (int i = 0; i < s.length(); i++) {
            final char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }
}
