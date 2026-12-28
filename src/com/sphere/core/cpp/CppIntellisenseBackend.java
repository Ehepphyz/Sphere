package com.sphere.core.cpp;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import com.sphere.utils.AppLogger;
import com.sphere.utils.SecurityManager;

/**
 * Intelligent Language Server Protocol (LSP) backend manager for clangd.
 * Orchestrates non-blocking JSON-RPC message streaming for real-time C++ Intellisense
 * across cross-platform environments (Windows, Linux, macOS, and WSL).
 */
public final class CppIntellisenseBackend {
    // Replace the old rigid line with this adaptive initialization:
    private static final ExecutorService EXECUTOR = com.sphere.utils.ThreadUtils.createAdaptiveExecutor();
    
    private Process clangdProcess;
    private ClangdSession session;
    private IntellisenseListener activeListener;

    // Held while a message is written, so that messages leave whole and in the order they are sent. Not this
    // backend's own lock: stop() needs that one, also when clangd no longer reads what is written to it.
    private final Object pipe = new Object();

    public synchronized boolean isRunning() {
        return clangdProcess != null && clangdProcess.isAlive();
    }

    /**
     * Starts the clangd LSP server with intelligent default arguments and non-blocking stream consumers.
     * Supports automatic WSL wrapping and file path mapping if targeting a WSL environment.
     *
     * @param clangdExecutable    The absolute system path or name of the clangd binary.
     * @param compileCommandsPath Optional path pointing to the compile_commands.json location directory.
     * @param listener            The active callback receiver for structural JSON-RPC message frames.
     */
    public synchronized void start(String clangdExecutable, String compileCommandsPath, IntellisenseListener listener) throws IOException {
        if (isRunning()) {
            AppLogger.info("Clangd Intellisense instance is already running.");
            return;
        }

        if (clangdExecutable == null || !SecurityManager.isCommandSafe(clangdExecutable)) {
            throw new SecurityException("Security Violation: Rejected unsafe clangd binary path invocation.");
        }

        this.activeListener = listener;

        // Automatically determine if target toolchain is running inside WSL
        boolean isWslTarget = clangdExecutable.toLowerCase().contains("wsl") || 
                              (compileCommandsPath != null && compileCommandsPath.toLowerCase().contains("wsl"));

        List<String> rawArgs = new ArrayList<>();
        rawArgs.add(normalizePathForToolchain(clangdExecutable, isWslTarget));
        
        // Smart performance flags for responsive IDE behavior
        rawArgs.add("-log=error");               // Reduce console noise, focus on actual runtime errors
        rawArgs.add("--background-index");       // Build index in background tasks automatically
        rawArgs.add("--clang-tidy");             // Enable live linting and code diagnostics
        rawArgs.add("--completion-style=detailed"); // Provide enriched payload for code completions
        
        if (compileCommandsPath != null && !compileCommandsPath.isEmpty()) {
            String cleanCommandsDir = normalizePathForToolchain(compileCommandsPath, isWslTarget);
            rawArgs.add("--compile-commands-dir=" + cleanCommandsDir);
        }

        // Apply WSL execution command mapping wrap if active
        List<String> finalCommand = rawArgs;
        if (isWslTarget) {
            List<String> wrappedCmd = new ArrayList<>();
            wrappedCmd.add("wsl");
            for (String arg : rawArgs) {
                if (arg.contains(":\\") || arg.contains(":/")) {
                    wrappedCmd.add(normalizePathForToolchain(arg, true));
                } else {
                    wrappedCmd.add(arg);
                }
            }
            finalCommand = wrappedCmd;
        }

        ProcessBuilder pb = new ProcessBuilder(finalCommand);
        pb.redirectErrorStream(false);
        Path declaredDatabase = compileCommandsPath == null || compileCommandsPath.isEmpty() ? null : folder(compileCommandsPath);

        try {
            Process process = pb.start();
            clangdProcess = process;
            session = new ClangdSession(json -> send(process, json), EXECUTOR, isWslTarget, declaredDatabase);

            // Spawn concurrent volatile task workers to safely empty OS stream pipe allocations
            startStdoutConsumer(process, session);
            startStderrConsumer();
            
            AppLogger.info("Clangd LSP Intellisense engine successfully initialized.");
        } catch (IOException e) {
            stop();
            throw e;
        }
    }

    private static Path folder(String name) throws IOException {
        try {
            return Path.of(name);
        } catch (InvalidPathException notOne) {
            throw new IOException("The folder of compile_commands.json cannot be named \"" + name + "\": " + notOne.getReason(), notOne);
        }
    }

    /** The conversation with the running clangd, or null when it is stopped. */
    public synchronized ClangdSession session() {
        return isRunning() ? session : null;
    }

    /**
     * Writes one JSON-RPC message to clangd, framed as the protocol wants it. The caller waits while clangd is busy
     * reading: the messages that open a file and those that ask about it must reach it in that order.
     */
    private void send(Process process, String jsonPayload) throws IOException {
        byte[] body = jsonPayload.getBytes(StandardCharsets.UTF_8);
        synchronized (pipe) {
            OutputStream toClangd = process.getOutputStream();
            toClangd.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            toClangd.write(body);
            toClangd.flush();
        }
    }

    /**
     * Terminates the compilation context and safely closes internal streaming channels.
     */
    public synchronized void stop() {
        if (session != null) {
            session.hangUp();
            session = null;
        }

        if (clangdProcess != null) {
            if (clangdProcess.isAlive()) {
                clangdProcess.destroy();
                try {
                    if (!clangdProcess.waitFor(3, TimeUnit.SECONDS)) {
                        clangdProcess.destroyForcibly();
                    }
                } catch (InterruptedException e) {
                    clangdProcess.destroyForcibly();
                    Thread.currentThread().interrupt();
                }
            }
            try {
                clangdProcess.getOutputStream().close();
            } catch (IOException ignored) {
                // what was still to be written has nobody left to read it
            }
            clangdProcess = null;
        }
        activeListener = null;
    }

    /**
     * Normalizes absolute host paths into correct POSIX paths whenever WSL is active.
     */
    private String normalizePathForToolchain(String path, boolean isWsl) {
        if (path == null) return "";
        String forwardSlashes = path.replace("\\", "/");
        if (isWsl && forwardSlashes.matches("^[a-zA-Z]:.*")) {
            String drive = forwardSlashes.substring(0, 1).toLowerCase();
            return "/mnt/" + drive + forwardSlashes.substring(2);
        }
        return forwardSlashes;
    }

    /**
     * One header line, read a byte at a time up to its CRLF.
     *
     * Headers are ASCII by the protocol, so reading them as bytes is exact.
     * Reading them through a Reader is what cannot be mixed with a byte-exact
     * payload read: the Reader buffers ahead and swallows part of the body.
     * Null when the stream ended.
     */
    private static String readHeaderLine(java.io.InputStream in) throws IOException {
        java.io.ByteArrayOutputStream line = new java.io.ByteArrayOutputStream(64);
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                byte[] bytes = line.toByteArray();
                int end = bytes.length;
                if (end > 0 && bytes[end - 1] == '\r') {
                    end--;
                }
                return new String(bytes, 0, end, java.nio.charset.StandardCharsets.US_ASCII);
            }
            line.write(c);
        }
        return line.size() == 0 ? null
             : new String(line.toByteArray(), java.nio.charset.StandardCharsets.US_ASCII);
    }

    /**
     * Processes incoming structural message sequences emitted on stdout by clangd.
     */
    private void startStdoutConsumer(Process process, ClangdSession conversation) {
        EXECUTOR.submit(() -> {
            // Framed in bytes, not in characters. Content-Length counts bytes,
            // and a Reader hands back characters: one non-ASCII character in a
            // payload -- a curly quote in a diagnostic, an accented path --
            // makes the byte count larger than the character count, so a reader
            // asked for that many characters waits for ones that only arrive
            // with the next message and every frame after it is misaligned.
            try (java.io.InputStream in = new java.io.BufferedInputStream(
                    process.getInputStream())) {

                while (true) {
                    int contentLength = -1;
                    String header;
                    // Headers end at the blank line, each terminated by CRLF.
                    while ((header = readHeaderLine(in)) != null && !header.isEmpty()) {
                        if (header.regionMatches(true, 0, "Content-Length:", 0, 15)) {
                            try {
                                contentLength = Integer.parseInt(header.substring(15).trim());
                            } catch (NumberFormatException notALength) {
                                // A header that is not a number is not a frame we
                                // can follow, so the stream is left to resynchronize
                                // on the next one rather than guessing a size.
                                contentLength = -1;
                            }
                        }
                    }
                    if (header == null) {
                        break;
                    }
                    if (contentLength <= 0) {
                        continue;
                    }

                    byte[] payload = new byte[contentLength];
                    int filled = 0;
                    while (filled < contentLength) {
                        final int chunk = in.read(payload, filled, contentLength - filled);
                        if (chunk < 0) {
                            break;
                        }
                        filled += chunk;
                    }
                    if (filled < contentLength) {
                        break;
                    }

                    final String rpcResponse =
                        new String(payload, 0, filled, StandardCharsets.UTF_8);
                    conversation.hear(rpcResponse);
                    IntellisenseListener currentListener = this.activeListener;
                    if (currentListener != null) {
                        currentListener.onLspResponse(rpcResponse);
                    }
                }
            } catch (IOException e) {
                AppLogger.error("Intellisense stdout channel loop closed: " + e.getMessage());
            } finally {
                conversation.hangUp();
            }
        });
    }

    /**
     * Consumes diagnostics and operational logs routed over stderr by the clangd executable.
     */
    private void startStderrConsumer() {
        EXECUTOR.submit(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(clangdProcess.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    AppLogger.error("[Clangd Diagnostic] " + line);
                }
            } catch (IOException e) {
                // Pipe stream dropped during safe process termination sequences
            }
        });
    }

    /**
     * Direct interface definition to process streamed async LSP notifications or response frames.
     */
    public interface IntellisenseListener {
        void onLspResponse(String rawJsonRpcMessage);
    }
}