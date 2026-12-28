package com.sphere.utils;

import com.sphere.ui.ConsoleUI;
import com.sphere.ui.ConsoleUI.LogLevel;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/**
 * Thread-safe, high-velocity logging facility for the hybrid shell platform.
 * Routes diagnostics seamlessly to UI text panes and persisted local storage contexts.
 */
public class AppLogger {

    // Thread visibility fences for cross-platform process streaming
    private static volatile ConsoleUI logTarget;
    private static volatile SessionManager session;
    // Off until debug mode is asked for: ":log level debug", or "Display Verbose [D]" in the console's menu
    private static volatile boolean debugEnabled = false;

    // Reusable, thread-safe date-time formatter for file serialization
    private static final DateTimeFormatter TIMESTAMP_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");

    public static void setLogTarget(ConsoleUI target) {
        logTarget = target;
    }

    /**
     * Whether what is logged can show characters beyond ASCII: Sphere's console can; without it the
     * messages go to the standard output, which can when its encoding is UTF-8.
     */
    public static boolean unicode() {
        return logTarget != null || java.nio.charset.StandardCharsets.UTF_8.equals(System.out.charset());
    }

    /**
     * A value with its error as the libraries write it for every engine ("1.23 +- 0.05", ASCII), with
     * the sign a reader expects where it can be shown: "1.23 ± 0.05".
     */
    public static String plusMinus(String text) {
        return unicode() ? text.replace(" +- ", " ± ") : text;
    }

    public static void setSession(SessionManager s) {
        session = s;
    }

    /**
     * Toggles the global visibility state of debug traces across the engine.
     */
    public static void setDebugEnabled(boolean enabled) {
        debugEnabled = enabled;
    }

    public static boolean isDebugEnabled() {
        return debugEnabled;
    }

    /* -------------------------------------------------------------------------
     * Public Logging API (Prefix tokens preserved for ConsoleUI context compilation)
     * ------------------------------------------------------------------------- */
    
    /**
     * A notice: something that informs without being what a command was asked
     * for, such as progress ("Compiling 3 macros..."), a background event
     * (a plugin loaded, an engine publishing a plot), a hint. Marked [i].
     * The answer of a command goes through {@link #result} instead.
     */
    public static void info(String message) {
        log("[i] " + message);
    }

    /**
     * The answer of a command: the value it was asked for (":root version"
     * gives 6.41.01), the confirmation that it was done ("Entered root
     * persistent execution mode."), the heading of the table it prints.
     * Printed as it is, without a marker: [i] announces a notice, and a result
     * is not one. Never scanned for keywords either.
     */
    public static void result(String message) {
        writeToTargets(message, LogLevel.PLAIN);
    }
    
    public static void success(String message) { 
        log("[+] " + message); 
    }
    
    public static void error(String message) { 
        log("[!] " + message); 
    }

    /**
     * Logs an error message accompanied by an exception or throwable stack trace.
     */
    public static void error(String message, Throwable throwable) {
        if (throwable != null) {
            log("[!] " + message + " | Exception: " + throwable.getMessage());
        } else {
            log("[!] " + message);
        }
    }
    
    public static void recall(String message) { 
        log("[>] " + message); 
    }

    /**
     * Logs structural runtime warnings to flag non-breaking pipeline exceptions.
     */
    public static void warn(String message) { 
        log("[W] " + message);
    }

    /**
     * Logs fine-grained operational parameters. Automatically bypassed if debug visibility is deactivated.
     */
    public static void debug(String message) {
        if (debugEnabled) {
            log("[D] " + message);
        }
    }

    /**
     * Explicit state mutator that prints a message and dynamically activates debug-level logging.
     */
    public static void debugOn(String message) {
        setDebugEnabled(true);
        log("[D+] " + message);
    }

    /**
     * Explicit state mutator that prints a message and dynamically deactivates debug-level logging views.
     */
    public static void debugOff(String message) {
        log("[D-] " + message);
        setDebugEnabled(false);
    }

    /**
     * Direct string writer for text Sphere composes itself: command listings,
     * directory listings, file contents, configuration dumps.
     *
     * The console prints it exactly as given. It is never scanned for keywords,
     * so a line reading "python  not loaded" is not turned green by the word
     * "loaded". A command's answer goes through {@link #result}, which prints
     * the same way; success, warn and error mark a status, info a notice.
     */
    public static void raw(String message) {
        writeToTargets(message, LogLevel.PLAIN);
    }

    /**
     * Writer for the output of an external sub-process: compilers, linkers,
     * interpreters, pip. Those streams carry their own diagnostics, so the
     * console keeps scanning them for error and warning keywords.
     */
    public static void stream(String message) {
        writeToTargets(message, LogLevel.NONE);
    }

    /**
     * Triggers a clean screen purge operation across active user interface display buffers.
     */
    public static void clear() {
        log("[C] Clear requested");
    }

    /* -------------------------------------------------------------------------
     * Internal Core Log Engine
     * ------------------------------------------------------------------------- */
    
    private static void log(String message) {
        writeToTargets(message, LogLevel.NONE);
    }

    /**
     * Where the lines of a piece of work go instead of the console: a window that shows them (the Sphere Neural
     * Network's brain runs its commands this way). Closed, it lets the lines go to the console again.
     */
    public static final class Capture {
        private final java.util.function.Consumer<String> sink;
        private volatile boolean open = true;

        public Capture(java.util.function.Consumer<String> sink) {
            this.sink = sink;
        }

        public void close() {
            open = false;
        }
    }

    /** Inherited: the threads a captured piece of work starts are captured too. */
    private static final InheritableThreadLocal<Capture> CAPTURE = new InheritableThreadLocal<>();

    /** Runs a piece of work whose lines (and those of every thread it starts) go to the capture, not to the console. */
    public static void capture(Capture capture, Runnable work) {
        final Capture was = CAPTURE.get();
        CAPTURE.set(capture);
        try {
            work.run();
        } finally {
            CAPTURE.set(was);
        }
    }

    /**
     * Dispatches processed sequences synchronously to active text panes and files.
     * Maps inline token signatures cleanly to strict ConsoleUI LogLevels to preserve CPU cycles.
     *
     * @param untagged the level to use when the message carries no [x] marker.
     *                 PLAIN for Sphere's own text, NONE for sub-process streams.
     */
    private static void writeToTargets(String message, LogLevel untagged) {
        if (message == null) return;

        final Capture captured = CAPTURE.get();
        if (captured != null && captured.open) {
            captured.sink.accept(message);
            return;
        }

        ConsoleUI target = logTarget; // Local reference snapshot for thread safety

        if (target != null) {
            LogLevel level = untagged;
            String cleanMessage = message;

            // Extract level and strip single-character token markers to feed the high-performance UI layer
            if (message.startsWith("[C]")) {
                level = LogLevel.CLEAR;
                cleanMessage = ""; // Empty string payload serves as a visual flush trigger
            } else if (message.startsWith("[!]")) {
                level = LogLevel.ERROR;
                cleanMessage = message.substring(3).trim();
            } else if (message.startsWith("[+]")) {
                level = LogLevel.SUCCESS;
                cleanMessage = message.substring(3).trim();
            } else if (message.startsWith("[i]")) {
                level = LogLevel.INFO;
                cleanMessage = message.substring(3).trim();
            } else if (message.startsWith("[>]")) {
                level = LogLevel.PROMPT;
                cleanMessage = message.substring(3).trim();
            } else if (message.startsWith("[W]")) {
                level = LogLevel.WARN;
                cleanMessage = message.substring(3).trim();
            } else if (message.startsWith("[D+]")) {
                level = LogLevel.DEBUG_ON;
                cleanMessage = message.substring(4).trim();
            } else if (message.startsWith("[D-]")) {
                level = LogLevel.DEBUG_OFF;
                cleanMessage = message.substring(4).trim();
            } else if (message.startsWith("[D]")) {
                level = LogLevel.DEBUG;
                cleanMessage = message.substring(3).trim();
            }

            // Route execution with type metadata attached directly
            target.log(level, cleanMessage);
        } else {
            System.out.println(message);
        }

        // Phase 2: Route formatted content to tracking session log files with timestamps
        SessionManager activeSession = session; 
        if (activeSession != null && !message.startsWith("[C]")) {
            String timestamp = LocalTime.now().format(TIMESTAMP_FORMATTER);
            activeSession.write("[" + timestamp + "] " + message);
        }
    }

    /**
     * Generates an aesthetic clean break boundary across active console views.
     */
    public static void separator() {
        raw("------------------------------------------------------------");
    }
}
