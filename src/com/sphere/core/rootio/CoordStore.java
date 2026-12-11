package com.sphere.core.rootio;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * A TTree's events laid out so that the reader finds one by arithmetic rather
 * than through branches, baskets and their cache: the coordinate-indexed read
 * path. Sphere's tree reader keeps one basket per branch; an event list that
 * leaves that basket makes every branch read and inflate another one, so a
 * list in no particular order costs a basket per branch per event. Here an
 * event costs one or two requests whatever the order.
 *
 * <p>Two kinds of store:
 * <ul>
 *   <li>a projection: one record of fixed width per event, eight bytes a field.
 *       A branch holding one number per event gives one field (an int64 for an
 *       integer or a boolean, a float64 otherwise); a branch holding
 *       several (an array, a vector, a split collection) gives two, how many
 *       and the first. Field f of event i is at {@code records + i × width + 8 f}.
 *       It does not carry the collections themselves, nor strings or objects;</li>
 *   <li>the whole event: every branch that holds data, as the bytes ROOT wrote
 *       for it at that event, in a slice of its own behind an index record of
 *       fixed width ({@code index + 16 i}). The bytes are decoded by the tree
 *       reader itself ({@link RTree.RBranch#value(long, RTree.Entries)} with the
 *       store as their source), so every value, objects and strings included,
 *       is the one the baskets give, bit for bit.</li>
 * </ul>
 *
 * <p>The ROOT file is not touched: a store sits beside it, keeps the file's
 * size and modification time, and is refused once the file has changed. It is
 * read through positional reads (one per event, counted), mapped into memory
 * (no read call at all), or with reads that bypass the system's cache
 * ({@link Access#DISK}: what the disk itself costs, for a measurement). A list
 * of events in no particular order can also be read in the order the events
 * lie in the store, neighbours sharing a request, and handed back in the order
 * of the list ({@link #inFileOrder}): on a disk that seeks, a sweep instead of a
 * seek per event.
 *
 * <p>For TTree only: an RNTuple is not concerned.
 *
 * <p>The layout, little-endian throughout, so that every engine can map it as
 * it maps SPX:
 * <pre>
 *   header, 128 bytes
 *     0  char[8]  "SPHRCRD1"
 *     8  int32    version (1)
 *    12  int32    kind: 1 projection, 2 whole event
 *    16  int64    events
 *    24  int32    width of a record: 8 per field (projection), 16 (index of a whole-event store)
 *    28  int32    number of fields
 *    32  int64    offset of the field table
 *    40  int64    offset of the names (UTF-8)
 *    48  int64    offset of the records (projection) or of the index (whole event)
 *    56  int64    offset of the slices (whole event; 0 for a projection)
 *    64  int64    size of the store
 *    72  int64    size of the ROOT file it was made from
 *    80  int64    that file's modification time, milliseconds since 1970
 *    88  int32    largest slice once inflated (whole event)
 *    92  int32    flags: 1 slices deflated (zlib) when that makes them smaller
 *    96  int32    offset of the tree's name in the names,  100 int32 its length
 *   104  int32    offset of the ROOT file's path in the names, 108 int32 its length
 *   112  int32    largest slice as stored (whole event)
 *   116  12 bytes 0
 *   field table, 16 bytes per field
 *     0  int32    offset of the field's name in the names
 *     4  int32    its length
 *     8  int32    what it holds: 1 a float64, 2 an int64, 3 how many numbers the branch
 *                 holds (int64), 4 the first of them (float64, NaN when there is none),
 *                 5 the bytes ROOT wrote for the branch (whole event)
 *    12  int32    the branch's index among the tree's branches, depth first
 *   records (projection): events × width bytes
 *   slices (whole event): per field an int32 length and the int32 position ROOT's tags
 *                 count the first byte from, then each field's bytes, in field order
 *   index (whole event): per event an int64 offset from the slices' start, an int32
 *                 length as stored and an int32 length once inflated (equal when the
 *                 slice is stored as it is)
 * </pre>
 */
public final class CoordStore implements AutoCloseable, RTree.Entries {

    public static final String MAGIC = "SPHRCRD1";
    public static final int VERSION = 1;
    static final int HEADER = 128;
    static final int FIELD = 16;
    static final int INDEX = 16;

    /** What a field holds. */
    public static final int F64 = 1;
    public static final int I64 = 2;
    public static final int COUNT = 3;
    public static final int FIRST = 4;
    public static final int BYTES = 5;

    static final int FLAG_DEFLATED = 1;

    /** A mapping covers at most this much, plus room for the largest record or slice. */
    private static final long CHUNK = 1L << 30;
    /** The index is held in memory up to this size; beyond it each event reads its own index record. */
    private static final long INDEX_IN_MEMORY = 256L << 20;
    /** A list read in file order is read this many events at a time at most... */
    static final int WINDOW_EVENTS = 1 << 16;
    /** ...and at most this many bytes of theirs. */
    static final long WINDOW_BYTES = 64L << 20;
    /** A read that bypasses the system's cache is cut into requests of this size at most. */
    private static final int DIRECT_CHUNK = 16 << 20;

    /** How a store is read. */
    public enum Access {
        /** One positional read per event, through the system's cache. */
        READ,
        /** Mapped into memory: no read call at all. */
        MAPPED,
        /**
         * Positional reads that bypass the system's cache (direct I/O: O_DIRECT on
         * Linux, no buffering on Windows, F_NOCACHE on macOS): every read goes to
         * the disk, so a measurement says what a store not yet in memory costs.
         * Not every file system allows it (tmpfs, some network and WSL mounts).
         */
        DISK
    }

    /**
     * How far apart two events may lie in the store and still be read in one
     * request, and how much one request may hold. The three presets are those of
     * Sphere's C++ loader (RootBatchLoader.h, CoalesceTuningParams): a disk that
     * seeks reads through a gap rather than seek across it.
     */
    public record Coalescing(String name, int gap, int span) {
        public static final Coalescing NVME = new Coalescing("nvme", 64 << 10, 4 << 20);
        public static final Coalescing SSD = new Coalescing("ssd", 256 << 10, 8 << 20);
        public static final Coalescing HDD = new Coalescing("hdd", 2 << 20, 16 << 20);

        public static Coalescing of(String name) {
            return switch (name.toLowerCase(java.util.Locale.ROOT)) {
                case "nvme" -> NVME;
                case "ssd", "sata" -> SSD;
                case "hdd" -> HDD;
                default -> throw new IllegalArgumentException("the media is nvme, ssd or hdd, not " + name);
            };
        }

        public static List<Coalescing> all() {
            return List.of(NVME, SSD, HDD);
        }
    }

    /** What is done with each event of a list read in file order, in the order of the list. */
    @FunctionalInterface
    public interface Visitor {
        void visit(long event) throws IOException;
    }

    /** An event's bytes as stored, and their length once inflated. */
    private record Piece(byte[] bytes, int raw) {
    }

    public enum Kind {
        PROJECTION(1, "proj"), EVENT(2, "event");

        final int code;
        final String suffix;

        Kind(int code, String suffix) {
            this.code = code;
            this.suffix = suffix;
        }

        public String suffix() {
            return suffix;
        }

        static Kind of(int code) throws IOException {
            for (Kind k : values()) if (k.code == code) return k;
            throw new IOException("not a kind of coordinate store: " + code);
        }
    }

    /** What a build made. */
    public record Built(Path path, Kind kind, long events, int fields, List<String> leftOut, long bytes,
                        long sourceBytes, double seconds, int width, int largestSlice) {
    }

    /* ---- reading ---------------------------------------------------------------------- */

    private final Path path;
    private final FileChannel channel;
    private final Kind kind;
    private final long events;
    private final int width;
    private final int fields;
    private final String[] names;
    private final int[] roles;
    private final int[] branchIndex;
    private final long recordsAt;
    private final long slicesAt;
    private final long size;
    private final long sourceBytes;
    private final long sourceModified;
    private final int flags;
    private final int largestSlice;
    private final int largestStored;
    private final String tree;
    private final String source;
    private final long[] indexOffset;
    private final int[] indexStored;
    private final int[] indexRaw;
    private final MappedByteBuffer[] maps;
    private final Access access;
    /** What a read that bypasses the cache is aligned on (0 otherwise). */
    private final int align;
    private final ThreadLocal<ByteBuffer> aligned = new ThreadLocal<>();
    private final LongAdder requests = new LongAdder();
    private final LongAdder bytesRead = new LongAdder();
    private volatile Map<RTree.RBranch, Integer> bound;
    private final ThreadLocal<Slot> slot = ThreadLocal.withInitial(Slot::new);

    /** The slice of the event read last on a thread, split into its fields; and the window of a list read in file order. */
    private static final class Slot {
        long event = -1;
        byte[] data;
        int[] start;
        int[] length;
        int[] origin;
        ByteBuffer record;
        Map<Long, Piece> window;
    }

    private CoordStore(Path path, FileChannel channel, Access access) throws IOException {
        this.path = path;
        this.channel = channel;
        this.access = access;
        this.align = access == Access.DISK ? alignment(path) : 0;
        this.size = channel.size();
        if (size < HEADER) throw new IOException(path + " is too short to be a coordinate store");
        final ByteBuffer h = readAt(0, HEADER);
        final byte[] magic = new byte[8];
        h.get(magic);
        if (!MAGIC.equals(new String(magic, StandardCharsets.US_ASCII))) {
            throw new IOException(path + " is not a coordinate store (it does not start with " + MAGIC + ")");
        }
        final int version = h.getInt(8);
        if (version != VERSION) throw new IOException(path + " is a coordinate store of version " + version + ", not " + VERSION);
        kind = Kind.of(h.getInt(12));
        events = h.getLong(16);
        width = h.getInt(24);
        fields = h.getInt(28);
        final long fieldsAt = h.getLong(32);
        final long namesAt = h.getLong(40);
        recordsAt = h.getLong(48);
        slicesAt = h.getLong(56);
        if (h.getLong(64) != size) throw new IOException(path + " is cut short: " + size + " bytes of " + h.getLong(64));
        sourceBytes = h.getLong(72);
        sourceModified = h.getLong(80);
        largestSlice = h.getInt(88);
        flags = h.getInt(92);
        largestStored = h.getInt(112);
        final ByteBuffer table = readAt(fieldsAt, (int) ((long) fields * FIELD));
        final int namesLength = (int) ((kind == Kind.PROJECTION ? recordsAt : slicesAt) - namesAt);
        final byte[] blob = new byte[namesLength];
        readAt(namesAt, namesLength).get(blob);
        names = new String[fields];
        roles = new int[fields];
        branchIndex = new int[fields];
        for (int f = 0; f < fields; f++) {
            names[f] = new String(blob, table.getInt(f * FIELD), table.getInt(f * FIELD + 4), StandardCharsets.UTF_8);
            roles[f] = table.getInt(f * FIELD + 8);
            branchIndex[f] = table.getInt(f * FIELD + 12);
        }
        tree = new String(blob, h.getInt(96), h.getInt(100), StandardCharsets.UTF_8);
        source = new String(blob, h.getInt(104), h.getInt(108), StandardCharsets.UTF_8);
        if (access == Access.MAPPED) {
            final long room = Math.max(64, Math.max(width, largestStored) + INDEX);
            final int n = (int) ((size + CHUNK - 1) / CHUNK);
            maps = new MappedByteBuffer[Math.max(1, n)];
            for (int k = 0; k < maps.length; k++) {
                final long from = k * CHUNK;
                final long length = Math.min(CHUNK + room, size - from);
                maps[k] = channel.map(FileChannel.MapMode.READ_ONLY, from, Math.max(0, length));
                maps[k].order(ByteOrder.LITTLE_ENDIAN);
            }
        } else {
            maps = null;
        }
        if (kind == Kind.EVENT && events * INDEX <= INDEX_IN_MEMORY) {
            indexOffset = new long[(int) events];
            indexStored = new int[(int) events];
            indexRaw = new int[(int) events];
            final ByteBuffer idx = readAt(recordsAt, (int) (events * INDEX));
            for (int i = 0; i < events; i++) {
                indexOffset[i] = idx.getLong(i * INDEX);
                indexStored[i] = idx.getInt(i * INDEX + 8);
                indexRaw[i] = idx.getInt(i * INDEX + 12);
            }
        } else {
            indexOffset = null;
            indexStored = null;
            indexRaw = null;
        }
        // What opening cost is not what reading events costs.
        requests.reset();
        bytesRead.reset();
    }

    /** Opens a store: mapped into memory, or read through positional reads, one per event. */
    public static CoordStore open(Path store, boolean map) throws IOException {
        return open(store, map ? Access.MAPPED : Access.READ);
    }

    /** Opens a store to be read that way. */
    public static CoordStore open(Path store, Access access) throws IOException {
        final FileChannel ch;
        try {
            if (access == Access.DISK) {
                final java.nio.file.OpenOption direct = DIRECT;
                if (direct == null) throw new UnsupportedOperationException("this Java has no direct reads");
                ch = FileChannel.open(store, StandardOpenOption.READ, direct);
            } else {
                ch = FileChannel.open(store, StandardOpenOption.READ);
            }
        } catch (IOException | UnsupportedOperationException refused) {
            if (access != Access.DISK || refused instanceof java.nio.file.NoSuchFileException) throw refused;
            throw new IOException("reads that bypass the system's cache are not available for " + store + " here ("
                + refused.getMessage() + ")");
        }
        try {
            return new CoordStore(store, ch, access);
        } catch (IOException | RuntimeException e) {
            ch.close();
            if (access == Access.DISK && !(e.getMessage() != null && e.getMessage().contains("coordinate store"))) {
                throw new IOException("reads that bypass the system's cache are not available for " + store + " here ("
                    + e.getMessage() + ")");
            }
            throw e;
        }
    }

    /**
     * The open option of direct reads, looked up by name: it lives in the module
     * jdk.unsupported, and naming it in the source makes javac warn. Null when
     * this Java does not have it.
     */
    private static final java.nio.file.OpenOption DIRECT = directOption();

    private static java.nio.file.OpenOption directOption() {
        try {
            final Class<?> c = Class.forName("com.sun.nio.file.ExtendedOpenOption");
            for (Object o : c.getEnumConstants()) {
                if (o instanceof Enum<?> e && e.name().equals("DIRECT") && o instanceof java.nio.file.OpenOption option) return option;
            }
        } catch (ReflectiveOperationException | LinkageError absent) {
            // Without it, a store is read through the cache only.
        }
        return null;
    }

    /** What reads that bypass the cache are aligned on: the file system's block, at least 4 KiB. */
    private static int alignment(Path store) {
        int a = 4096;
        try {
            final long block = Files.getFileStore(store).getBlockSize();
            if (block > a && block <= (1 << 20) && Long.bitCount(block) == 1) a = (int) block;
        } catch (IOException | UnsupportedOperationException unknown) {
            // 4 KiB is a multiple of every sector size in use.
        }
        return a;
    }

    @Override
    public void close() throws IOException {
        aligned.remove();
        channel.close();
    }

    /** How the store is read. */
    public Access access() {
        return access;
    }

    public Path path() {
        return path;
    }

    public Kind kind() {
        return kind;
    }

    public long events() {
        return events;
    }

    public int width() {
        return width;
    }

    public int fieldCount() {
        return fields;
    }

    public String fieldName(int f) {
        return names[f];
    }

    public int role(int f) {
        return roles[f];
    }

    public int branchIndex(int f) {
        return branchIndex[f];
    }

    /**
     * The field of that name: its full name (the branch's path, with #n or [0]
     * for the two fields of a collection), or the branch's own name when a
     * single field ends with it; -1 when there is none, -2 when the short name
     * is ambiguous.
     */
    public int field(String name) {
        for (int f = 0; f < fields; f++) if (names[f].equals(name)) return f;
        int found = -1;
        for (int f = 0; f < fields; f++) {
            final String n = names[f];
            if (n.endsWith("." + name) || n.equals(name)) {
                if (found >= 0) return -2;
                found = f;
            }
        }
        return found;
    }

    /**
     * A branch's name with those of the branches above it, so that two branches
     * of the same name (a HepMC3 tree has attribute_name in the event and in the
     * run information) stay apart. ROOT already writes some of them that way.
     */
    public static String path(RTree.RBranch b) {
        String name = b.name();
        for (RTree.RBranch p = b.parent(); p != null; p = p.parent()) {
            if (!name.startsWith(p.name() + ".") && !name.startsWith(p.name() + "_")) name = p.name() + "." + name;
        }
        return name;
    }

    public String tree() {
        return tree;
    }

    /** The ROOT file the store was made from, as it was named then. */
    public String source() {
        return source;
    }

    public long size() {
        return size;
    }

    public boolean mapped() {
        return maps != null;
    }

    public boolean deflated() {
        return (flags & FLAG_DEFLATED) != 0;
    }

    public int largestSlice() {
        return largestSlice;
    }

    /** The reads made for events since the store was opened (none when it is mapped). */
    public long requests() {
        return requests.sum();
    }

    public long bytesRead() {
        return bytesRead.sum();
    }

    /** Why the store no longer describes a ROOT file; null when it still does. */
    public String staleness(Path rootFile) throws IOException {
        final long bytes = Files.size(rootFile);
        final long modified = Files.getLastModifiedTime(rootFile).toMillis();
        if (bytes != sourceBytes) return "the file has " + bytes + " bytes, the store was made from " + sourceBytes;
        if (modified != sourceModified) return "the file was modified after the store was made";
        return null;
    }

    /* ---- the projection ------------------------------------------------------------- */

    /** Field f of an event, as a number (a count and an int64 as doubles). */
    public double number(long event, int f) throws IOException {
        final long at = recordsAt + event * width + 8L * f;
        if (maps != null) {
            final int k = (int) (at / CHUNK);
            final int rel = (int) (at - k * CHUNK);
            return roles[f] == I64 || roles[f] == COUNT ? maps[k].getLong(rel) : maps[k].getDouble(rel);
        }
        final ByteBuffer r = record(event);
        return roles[f] == I64 || roles[f] == COUNT ? r.getLong(8 * f) : r.getDouble(8 * f);
    }

    /** Field f of an event as an integer: an int64 or a count exactly, a float64 cut to a long. */
    public long integer(long event, int f) throws IOException {
        final long at = recordsAt + event * width + 8L * f;
        if (maps != null) {
            final int k = (int) (at / CHUNK);
            final int rel = (int) (at - k * CHUNK);
            return roles[f] == I64 || roles[f] == COUNT ? maps[k].getLong(rel) : (long) maps[k].getDouble(rel);
        }
        final ByteBuffer r = record(event);
        return roles[f] == I64 || roles[f] == COUNT ? r.getLong(8 * f) : (long) r.getDouble(8 * f);
    }

    /** The raw bits of field f of an event, as stored: what a check compares. */
    public long bits(long event, int f) throws IOException {
        final long at = recordsAt + event * width + 8L * f;
        if (maps != null) {
            final int k = (int) (at / CHUNK);
            return maps[k].getLong((int) (at - k * CHUNK));
        }
        return record(event).getLong(8 * f);
    }

    /** One event's record, read once per event on a thread. */
    private ByteBuffer record(long event) throws IOException {
        if (kind != Kind.PROJECTION) throw new IOException(path.getFileName() + " holds whole events, not a projection");
        if (event < 0 || event >= events) throw new IOException("event " + event + " is not in the store (0 to " + (events - 1) + ")");
        final Slot s = slot.get();
        if (s.event != event || s.record == null) {
            final Piece held = s.window == null ? null : s.window.get(event);
            s.record = held != null ? ByteBuffer.wrap(held.bytes()).order(ByteOrder.LITTLE_ENDIAN)
                : fetch(recordsAt + event * width, width);
            s.event = event;
        }
        return s.record;
    }

    /**
     * Fields of consecutive events, read in large blocks: what a scan of a few
     * columns over a range costs through the projection when it is not mapped.
     */
    public void scan(long from, long to, int[] fieldsWanted, double[] into, java.util.function.LongConsumer each) throws IOException {
        if (kind != Kind.PROJECTION) throw new IOException(path.getFileName() + " holds whole events, not a projection");
        final int perBlock = Math.max(1, (4 << 20) / width);
        for (long e = from; e < to; ) {
            final int n = (int) Math.min(perBlock, to - e);
            if (maps != null) {
                for (int i = 0; i < n; i++, e++) {
                    for (int j = 0; j < fieldsWanted.length; j++) into[j] = number(e, fieldsWanted[j]);
                    each.accept(e);
                }
            } else {
                final ByteBuffer block = fetch(recordsAt + e * width, n * width);
                for (int i = 0; i < n; i++, e++) {
                    for (int j = 0; j < fieldsWanted.length; j++) {
                        final int f = fieldsWanted[j];
                        final int at = i * width + 8 * f;
                        into[j] = roles[f] == I64 || roles[f] == COUNT ? block.getLong(at) : block.getDouble(at);
                    }
                    each.accept(e);
                }
            }
        }
    }

    /* ---- the whole event ------------------------------------------------------------ */

    /**
     * Ties the store to the tree it was made from, opened again: its branches
     * become the fields' sources. Refused when the branches are not those the
     * store was made with.
     */
    public synchronized CoordStore bind(RTree t) throws IOException {
        if (kind != Kind.EVENT) throw new IOException(path.getFileName() + " is a projection: it holds numbers, not the events' bytes");
        final List<RTree.RBranch> all = t.allBranches();
        final Map<RTree.RBranch, Integer> map = new IdentityHashMap<>();
        for (int f = 0; f < fields; f++) {
            final int i = branchIndex[f];
            if (i < 0 || i >= all.size() || !path(all.get(i)).equals(names[f])) {
                throw new IOException("the tree's branches are not those " + path.getFileName() + " was made with (field "
                    + names[f] + ")");
            }
            map.put(all.get(i), f);
        }
        if (t.entries() != events) throw new IOException("the tree has " + t.entries() + " entries, the store " + events);
        bound = map;
        return this;
    }

    @Override
    public RBuffer entry(RTree.RBranch branch, long event) throws IOException {
        final Map<RTree.RBranch, Integer> map = bound;
        if (map == null) throw new IOException("bind the store to its tree before reading events from it");
        final Integer f = map.get(branch);
        if (f == null) throw new IOException("the store has no field for branch " + branch.name());
        return entry(event, f);
    }

    /** The bytes ROOT wrote for field f at an event, as a buffer positioned on them, its tags counting as they did. */
    public RBuffer entry(long event, int f) throws IOException {
        final Slot s = slice(event);
        final int from = s.start[f];
        return new RBuffer(s.data, from, from + s.length[f], s.origin[f] - from);
    }

    /** The bytes the slice of an event holds once inflated: what the store gives for the event. */
    public int sliceLength(long event) throws IOException {
        return slice(event).data.length;
    }

    private Slot slice(long event) throws IOException {
        if (kind != Kind.EVENT) throw new IOException(path.getFileName() + " is a projection, not whole events");
        if (event < 0 || event >= events) throw new IOException("event " + event + " is not in the store (0 to " + (events - 1) + ")");
        final Slot s = slot.get();
        if (s.event == event && s.data != null) return s;
        final byte[] bytes;
        final int stored;
        final int raw;
        final Piece held = s.window == null ? null : s.window.get(event);
        if (held != null) {
            bytes = held.bytes();
            stored = bytes.length;
            raw = held.raw();
        } else {
            final long[] w = where(event);
            stored = (int) w[1];
            raw = (int) w[2];
            if (maps != null) {
                bytes = mappedBytes(slicesAt + w[0], stored);
            } else {
                bytes = new byte[stored];
                fetch(slicesAt + w[0], stored).get(bytes);
            }
        }
        byte[] data = bytes;
        if (stored != raw) {
            data = new byte[raw];
            final Inflater inflater = new Inflater();
            try {
                inflater.setInput(bytes);
                int n = 0;
                while (n < raw && !inflater.finished()) {
                    final int got = inflater.inflate(data, n, raw - n);
                    if (got == 0 && (inflater.needsInput() || inflater.needsDictionary())) break;
                    n += got;
                }
                if (n != raw) throw new IOException("the slice of event " + event + " inflates to " + n + " bytes, not " + raw);
            } catch (DataFormatException e) {
                throw new IOException("the slice of event " + event + " is damaged: " + e.getMessage());
            } finally {
                inflater.end();
            }
        }
        final ByteBuffer head = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (s.start == null || s.start.length != fields) {
            s.start = new int[fields];
            s.length = new int[fields];
            s.origin = new int[fields];
        }
        int at = fields * 8;
        for (int f = 0; f < fields; f++) {
            s.length[f] = head.getInt(f * 8);
            s.origin[f] = head.getInt(f * 8 + 4);
            s.start[f] = at;
            at += s.length[f];
        }
        if (at != data.length) throw new IOException("the slice of event " + event + " holds " + data.length + " bytes, its fields " + at);
        s.data = data;
        s.event = event;
        return s;
    }

    /** Where the slice of an event lies: its offset from the slices' start, its length as stored and once inflated. */
    private long[] where(long event) throws IOException {
        if (indexOffset != null) {
            final int i = (int) event;
            return new long[]{indexOffset[i], indexStored[i], indexRaw[i]};
        }
        final ByteBuffer idx = maps != null ? mapped(recordsAt + event * INDEX, INDEX) : fetch(recordsAt + event * INDEX, INDEX);
        return new long[]{idx.getLong(0), idx.getInt(8), idx.getInt(12)};
    }

    /* ---- a list in file order -------------------------------------------------------- */

    /**
     * Reads the events of a list in the order they lie in the store (the order of
     * their numbers: the store is written event after event), a window of the
     * list at a time, neighbours closer than the coalescing's gap sharing one
     * request; then visits them in the order of the list. While an event is
     * visited, {@link #entry(long, int)}, {@link #number(long, int)} and the
     * tree's {@code value(entry, store)} find it in memory. Events repeated in
     * the list are read once per window and visited each time.
     *
     * @param c how far apart two events may be and still share a request (null: {@link Coalescing#NVME})
     */
    public void inFileOrder(long[] events, Coalescing c, Visitor visitor) throws IOException {
        final Coalescing how = c == null ? Coalescing.NVME : c;
        final Slot s = slot.get();
        int i = 0;
        while (i < events.length) {
            final java.util.TreeSet<Long> window = new java.util.TreeSet<>();
            long bytes = 0;
            int j = i;
            while (j < events.length) {
                final long e = events[j];
                if (e < 0 || e >= this.events) {
                    throw new IOException("event " + e + " is not in the store (0 to " + (this.events - 1) + ")");
                }
                if (!window.contains(e)) {
                    final long size = kind == Kind.PROJECTION ? width
                        : indexStored != null ? indexStored[(int) e] : largestStored;
                    if (!window.isEmpty() && (window.size() >= WINDOW_EVENTS || bytes + size > WINDOW_BYTES)) break;
                    window.add(e);
                    bytes += size;
                }
                j++;
            }
            load(window, how, s);
            try {
                for (int k = i; k < j; k++) visitor.visit(events[k]);
            } finally {
                s.window = null;
                s.event = -1;
            }
            i = j;
        }
    }

    /** Reads the events of a window, in file order, into the thread's slot. */
    private void load(java.util.SortedSet<Long> window, Coalescing c, Slot s) throws IOException {
        final int n = window.size();
        final long[] ev = new long[n];
        int k = 0;
        for (long e : window) ev[k++] = e;
        final long[] at = new long[n];
        final int[] length = new int[n];
        final int[] raw = new int[n];
        if (kind == Kind.PROJECTION) {
            for (k = 0; k < n; k++) {
                at[k] = recordsAt + ev[k] * width;
                length[k] = width;
                raw[k] = width;
            }
        } else if (indexOffset != null) {
            for (k = 0; k < n; k++) {
                final int e = (int) ev[k];
                at[k] = slicesAt + indexOffset[e];
                length[k] = indexStored[e];
                raw[k] = indexRaw[e];
            }
        } else {
            // An index too large to be held: its records, in file order too.
            final long[] ia = new long[n];
            final int[] il = new int[n];
            for (k = 0; k < n; k++) {
                ia[k] = recordsAt + ev[k] * INDEX;
                il[k] = INDEX;
            }
            final byte[][] records = pieces(ia, il, c);
            for (k = 0; k < n; k++) {
                final ByteBuffer r = ByteBuffer.wrap(records[k]).order(ByteOrder.LITTLE_ENDIAN);
                at[k] = slicesAt + r.getLong(0);
                length[k] = r.getInt(8);
                raw[k] = r.getInt(12);
            }
        }
        final byte[][] got = pieces(at, length, c);
        final Map<Long, Piece> held = new java.util.HashMap<>(n * 2);
        for (k = 0; k < n; k++) held.put(ev[k], new Piece(got[k], raw[k]));
        s.window = held;
        s.event = -1;
    }

    /**
     * Pieces lying at increasing positions, read a span at a time: a piece
     * closer to the span's end than the gap joins it, as long as the span stays
     * within the coalescing's size (a piece larger than that is a span of its own).
     */
    private byte[][] pieces(long[] at, int[] length, Coalescing c) throws IOException {
        final byte[][] out = new byte[at.length][];
        int k = 0;
        while (k < at.length) {
            final long start = at[k];
            long end = at[k] + length[k];
            int m = k + 1;
            while (m < at.length && at[m] - end <= c.gap() && at[m] + length[m] - start <= c.span()) {
                end = Math.max(end, at[m] + length[m]);
                m++;
            }
            if (maps != null) {
                for (int q = k; q < m; q++) out[q] = mappedBytes(at[q], length[q]);
            } else {
                final ByteBuffer span = fetch(start, (int) (end - start));
                for (int q = k; q < m; q++) {
                    out[q] = new byte[length[q]];
                    span.get((int) (at[q] - start), out[q], 0, length[q]);
                }
            }
            k = m;
        }
        return out;
    }

    /* ---- bytes ---------------------------------------------------------------------- */

    private ByteBuffer mapped(long at, int length) {
        final int k = (int) (at / CHUNK);
        final ByteBuffer b = maps[k].slice((int) (at - k * CHUNK), length);
        return b.order(ByteOrder.LITTLE_ENDIAN);
    }

    private byte[] mappedBytes(long at, int length) {
        final byte[] out = new byte[length];
        final int k = (int) (at / CHUNK);
        maps[k].get((int) (at - k * CHUNK), out, 0, length);
        return out;
    }

    /** A read made for events: counted, with the bytes it moved (whole blocks when it bypasses the cache). */
    private ByteBuffer fetch(long at, int length) throws IOException {
        final ByteBuffer b = readAt(at, length);
        if (align > 0) {
            final long from = at - Math.floorMod(at, (long) align);
            final long to = Math.min(size + align - 1, at + length + align - 1) / align * align;
            requests.add((to - from + DIRECT_CHUNK - 1) / DIRECT_CHUNK);
            bytesRead.add(to - from);
        } else {
            requests.increment();
            bytesRead.add(length);
        }
        return b;
    }

    private ByteBuffer readAt(long at, int length) throws IOException {
        if (align > 0) return readDirect(at, length);
        final ByteBuffer b = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        while (b.hasRemaining()) {
            if (channel.read(b, at + b.position()) < 0) {
                throw new IOException(path.getFileName() + " ends at " + (at + b.position()) + ", before " + (at + length));
            }
        }
        b.flip();
        return b;
    }

    /**
     * The same bypassing the system's cache: whole aligned blocks are read into
     * an aligned buffer, in requests of 16 MiB at most, and the bytes asked for
     * are copied out.
     */
    private ByteBuffer readDirect(long at, int length) throws IOException {
        final byte[] out = new byte[length];
        final long first = at - Math.floorMod(at, (long) align);
        ByteBuffer buf = aligned.get();
        if (buf == null || buf.capacity() < DIRECT_CHUNK) {
            buf = ByteBuffer.allocateDirect(DIRECT_CHUNK + align).alignedSlice(align);
            aligned.set(buf);
        }
        int copied = 0;
        long block = first;
        while (copied < length) {
            final long want = Math.min(DIRECT_CHUNK, (at + length - block + align - 1) / align * align);
            buf.clear();
            buf.limit((int) want);
            int got = 0;
            while (got < want) {
                final int r = channel.read(buf, block + got);
                if (r <= 0) break;
                got += r;
                if (got % align != 0) break; // the file ends inside this block
            }
            final long useFrom = Math.max(at, block);
            final int skip = (int) (useFrom - block);
            final int n = Math.min(got - skip, length - copied);
            if (n <= 0) throw new IOException(path.getFileName() + " ends before " + (at + length));
            buf.get(skip, out, copied, n);
            copied += n;
            block += want;
        }
        return ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
    }

    /* ---- building ------------------------------------------------------------------- */

    /** The store of a tree's events beside its ROOT file: file.root.tree.proj.coord, file.root.tree.event.coord. */
    public static Path besides(Path rootFile, String tree, Kind kind) {
        return besides(rootFile, tree, kind, null);
    }

    /** The same in another folder (null: beside the file), for a file in a folder one cannot write to. */
    public static Path besides(Path rootFile, String tree, Kind kind, Path folder) {
        final String t = tree.replaceAll(";\\d+$", "").replaceAll("[^A-Za-z0-9._-]", "_");
        final String name = rootFile.getFileName() + "." + t + "." + kind.suffix + ".coord";
        return folder != null ? folder.resolve(name) : rootFile.toAbsolutePath().resolveSibling(name);
    }

    private record Planned(String name, int role, int branch, RTree.RBranch b) {
    }

    /**
     * Reads a tree once, in order (each basket once), and writes its store.
     *
     * @param only for a projection, the branches to keep (null: every branch
     *             holding numbers); a whole-event store keeps every branch that
     *             holds data, the counts its collections need among them
     * @param deflate deflate each slice of a whole-event store when it comes out smaller
     * @param out where to write it; null: beside the ROOT file
     */
    public static Built build(Path rootFile, RTree t, Kind kind, List<String> only, boolean deflate, Path out) throws IOException {
        final long t0 = System.nanoTime();
        final Path target = out != null ? out : besides(rootFile, t.name(), kind);
        final List<RTree.RBranch> all = t.allBranches();
        final List<Planned> plan = new ArrayList<>();
        final List<String> leftOut = new ArrayList<>();
        if (only != null) {
            for (String name : only) {
                boolean found = false;
                for (RTree.RBranch b : all) found |= b.name().equals(name) || path(b).equals(name);
                if (!found) throw new IOException("no branch named " + name + " in " + t.name());
            }
        }
        final long entries = t.entries();
        for (int i = 0; i < all.size(); i++) {
            final RTree.RBranch b = all.get(i);
            if (!b.hasData()) continue;
            final String name = path(b);
            if (kind == Kind.EVENT) {
                plan.add(new Planned(name, BYTES, i, b));
                continue;
            }
            if (only != null && !only.contains(b.name()) && !only.contains(name)) continue;
            final String type = b.typeName();
            final Object v;
            try {
                v = entries > 0 ? b.value(0) : null;
            } catch (IOException | RuntimeException unread) {
                leftOut.add(name + " (" + unread.getMessage() + ")");
                continue;
            }
            if (type.toLowerCase(java.util.Locale.ROOT).contains("string") || v instanceof String) {
                leftOut.add(name);
            } else if (v instanceof Long || v instanceof Integer || v instanceof Short || v instanceof Byte || v instanceof Boolean) {
                plan.add(new Planned(name, I64, i, b));
            } else if (v instanceof Number) {
                plan.add(new Planned(name, F64, i, b));
            } else if (numeric(v)) {
                plan.add(new Planned(name + "#n", COUNT, i, b));
                plan.add(new Planned(name + "[0]", FIRST, i, b));
            } else {
                leftOut.add(name);
            }
        }
        if (plan.isEmpty()) throw new IOException("no branch of " + t.name() + " can go into a " + kind.name().toLowerCase() + " store");

        // The names: fields, then the tree and the file.
        final int[] nameAt = new int[plan.size()];
        final int[] nameLen = new int[plan.size()];
        final java.io.ByteArrayOutputStream blob = new java.io.ByteArrayOutputStream();
        for (int f = 0; f < plan.size(); f++) {
            final byte[] n = plan.get(f).name().getBytes(StandardCharsets.UTF_8);
            nameAt[f] = blob.size();
            nameLen[f] = n.length;
            blob.writeBytes(n);
        }
        final byte[] treeName = t.name().getBytes(StandardCharsets.UTF_8);
        final int treeAt = blob.size();
        blob.writeBytes(treeName);
        final byte[] sourceName = rootFile.toAbsolutePath().normalize().toString().getBytes(StandardCharsets.UTF_8);
        final int sourceAt = blob.size();
        blob.writeBytes(sourceName);
        final byte[] nameBytes = blob.toByteArray();

        final int nf = plan.size();
        final long fieldsAt = HEADER;
        final long namesAt = fieldsAt + (long) nf * FIELD;
        final long dataAt = align(namesAt + nameBytes.length);
        final int width = kind == Kind.PROJECTION ? 8 * nf : INDEX;

        final Path tmp = target.resolveSibling(target.getFileName() + ".part");
        int largest = 0;
        int largestStored = 0;
        int flags = 0;
        long end;
        long indexAt = 0;
        try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                                               StandardOpenOption.WRITE, StandardOpenOption.READ)) {
            final ByteBuffer table = ByteBuffer.allocate(nf * FIELD).order(ByteOrder.LITTLE_ENDIAN);
            for (int f = 0; f < nf; f++) {
                table.putInt(nameAt[f]).putInt(nameLen[f]).putInt(plan.get(f).role()).putInt(plan.get(f).branch());
            }
            table.flip();
            writeAt(ch, table, fieldsAt);
            writeAt(ch, ByteBuffer.wrap(nameBytes), namesAt);

            if (kind == Kind.PROJECTION) {
                final int perBlock = Math.max(1, (4 << 20) / width);
                final ByteBuffer block = ByteBuffer.allocate(perBlock * width).order(ByteOrder.LITTLE_ENDIAN);
                long at = dataAt;
                final Object[] values = new Object[all.size()];
                final long[] filled = new long[all.size()];
                Arrays.fill(filled, -1);
                for (long e = 0; e < entries; e++) {
                    for (Planned p : plan) {
                        if (filled[p.branch()] != e) {
                            values[p.branch()] = p.b().value(e);
                            filled[p.branch()] = e;
                        }
                        final Object v = values[p.branch()];
                        switch (p.role()) {
                            case I64 -> block.putLong(v instanceof Boolean bo ? (bo ? 1 : 0) : ((Number) v).longValue());
                            case F64 -> block.putDouble(((Number) v).doubleValue());
                            case COUNT -> block.putLong(RTree.RBranch.flatten(v).length);
                            default -> {
                                final double[] d = RTree.RBranch.flatten(v);
                                block.putDouble(d.length > 0 ? d[0] : Double.NaN);
                            }
                        }
                    }
                    if (!block.hasRemaining()) {
                        block.flip();
                        at += writeAt(ch, block, at);
                        block.clear();
                    }
                }
                block.flip();
                at += writeAt(ch, block, at);
                end = at;
            } else {
                final Path indexTmp = target.resolveSibling(target.getFileName() + ".index.part");
                final FileChannel ix = FileChannel.open(indexTmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                                                        StandardOpenOption.WRITE, StandardOpenOption.READ);
                final ByteBuffer idx = ByteBuffer.allocate(1 << 20).order(ByteOrder.LITTLE_ENDIAN);
                long ixAt = 0;
                byte[] slice = new byte[1 << 16];
                final Deflater deflater = deflate ? new Deflater(1) : null;
                byte[] packed = new byte[1 << 16];
                long at = dataAt;
                try {
                    for (long e = 0; e < entries; e++) {
                        int n = nf * 8;
                        final int[] len = new int[nf];
                        final int[] origin = new int[nf];
                        final RBuffer[] parts = new RBuffer[nf];
                        for (int f = 0; f < nf; f++) {
                            final RBuffer b = plan.get(f).b().entry(e);
                            parts[f] = b;
                            len[f] = b.limit() - b.position();
                            origin[f] = (int) b.displacement();
                            n += len[f];
                        }
                        if (slice.length < n) slice = new byte[Math.max(n, slice.length * 2)];
                        final ByteBuffer head = ByteBuffer.wrap(slice).order(ByteOrder.LITTLE_ENDIAN);
                        int p = nf * 8;
                        for (int f = 0; f < nf; f++) {
                            head.putInt(f * 8, len[f]);
                            head.putInt(f * 8 + 4, origin[f]);
                            System.arraycopy(parts[f].array(), parts[f].position(), slice, p, len[f]);
                            p += len[f];
                        }
                        ByteBuffer write = ByteBuffer.wrap(slice, 0, n);
                        int kept = n;
                        if (deflater != null) {
                            deflater.reset();
                            deflater.setInput(slice, 0, n);
                            deflater.finish();
                            if (packed.length < n + 64) packed = new byte[n + 64];
                            int z = 0;
                            while (!deflater.finished() && z < packed.length) z += deflater.deflate(packed, z, packed.length - z);
                            if (deflater.finished() && z < n) {
                                write = ByteBuffer.wrap(packed, 0, z);
                                kept = z;
                                flags |= FLAG_DEFLATED;
                            }
                        }
                        idx.putLong(at - dataAt).putInt(kept).putInt(n);
                        if (!idx.hasRemaining()) {
                            idx.flip();
                            ixAt += writeAt(ix, idx, ixAt);
                            idx.clear();
                        }
                        largest = Math.max(largest, n);
                        largestStored = Math.max(largestStored, kept);
                        at += writeAt(ch, write, at);
                    }
                    idx.flip();
                    ixAt += writeAt(ix, idx, ixAt);
                    indexAt = align(at);
                    long moved = 0;
                    while (moved < ixAt) moved += ix.transferTo(moved, ixAt - moved, ch.position(indexAt + moved));
                    end = indexAt + ixAt;
                } finally {
                    if (deflater != null) deflater.end();
                    ix.close();
                    Files.deleteIfExists(indexTmp);
                }
            }

            final ByteBuffer h = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN);
            h.put(MAGIC.getBytes(StandardCharsets.US_ASCII));
            h.putInt(8, VERSION);
            h.putInt(12, kind.code);
            h.putLong(16, entries);
            h.putInt(24, width);
            h.putInt(28, nf);
            h.putLong(32, fieldsAt);
            h.putLong(40, namesAt);
            h.putLong(48, kind == Kind.PROJECTION ? dataAt : indexAt);
            h.putLong(56, kind == Kind.PROJECTION ? 0 : dataAt);
            h.putLong(64, end);
            h.putLong(72, Files.size(rootFile));
            h.putLong(80, Files.getLastModifiedTime(rootFile).toMillis());
            h.putInt(88, largest);
            h.putInt(92, flags);
            h.putInt(96, treeAt);
            h.putInt(100, treeName.length);
            h.putInt(104, sourceAt);
            h.putInt(108, sourceName.length);
            h.putInt(112, largestStored);
            h.position(0);
            writeAt(ch, h, 0);
            ch.truncate(end);
            ch.force(false);
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(tmp);
            throw e;
        }
        replace(tmp, target);
        final double seconds = (System.nanoTime() - t0) / 1e9;
        return new Built(target, kind, entries, nf, leftOut, Files.size(target), Files.size(rootFile), seconds, width, largest);
    }

    /**
     * Puts the new store in place of the old one. Windows refuses to replace a
     * file that is still mapped, and a mapping only goes when the collector
     * frees it, after its store is closed: the collector is asked, a few times.
     */
    private static void replace(Path tmp, Path target) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 6; attempt++) {
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (java.nio.file.AtomicMoveNotSupportedException notAtomic) {
                try {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                    return;
                } catch (IOException held) {
                    last = held;
                }
            } catch (IOException held) {
                last = held;
            }
            System.gc();
            try {
                Thread.sleep(100L << attempt);
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        Files.deleteIfExists(tmp);
        throw new IOException("cannot replace " + target + ": " + (last == null ? "interrupted" : last.getMessage())
            + " (on Windows, a store still mapped by a program cannot be replaced until it lets go)");
    }

    /** True for a value made of numbers only: an array, a vector, a list of them, an empty collection of numbers. */
    private static boolean numeric(Object v) {
        if (v == null) return false;
        if (v instanceof double[] || v instanceof float[] || v instanceof int[] || v instanceof long[]
            || v instanceof short[] || v instanceof byte[] || v instanceof boolean[]) {
            return true;
        }
        if (v instanceof List<?> l) {
            for (Object o : l) if (!(o instanceof Number || o instanceof Boolean || numeric(o))) return false;
            return true;
        }
        return false;
    }

    private static long align(long at) {
        return (at + 63) & ~63L;
    }

    private static int writeAt(FileChannel ch, ByteBuffer b, long at) throws IOException {
        final int n = b.remaining();
        long p = at;
        while (b.hasRemaining()) p += ch.write(b, p);
        return n;
    }
}
