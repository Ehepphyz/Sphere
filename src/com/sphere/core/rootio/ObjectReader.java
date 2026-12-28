package com.sphere.core.rootio;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Reads objects out of a ROOT record the way TBufferFile does: by the
 * class's TStreamerInfo for every class streamed member by member, and by
 * hand for the classes ROOT streams with code of its own (TObject, TNamed,
 * TString, TList, TObjArray, TObjString, TClonesArray, TMap, TExMap, TRef,
 * TRefArray, TArray*, TBasket, TDatime, symmetric matrices, and the streamer
 * descriptions themselves).
 *
 * <p>STL collections are read element by element, or member by member when
 * ROOT wrote them so (the kStreamedMemberWise bit of their version): all the
 * first members of the elements, then all the second ones, and so on. A member
 * that needs a header then has one for all the elements, not one for each.
 *
 * <p>Nothing is taken for granted that the bytes can tell: what is read has to
 * end where its header says it ends. An object for which it does not keeps a
 * member "@unread" that says so, and a collection is not read at all.
 */
public final class ObjectReader {

    static final int IS_REFERENCED = 1 << 4;

    private final Streamers streamers;

    public ObjectReader(Streamers streamers) {
        this.streamers = streamers;
    }

    public Streamers streamers() {
        return streamers;
    }

    /* ---- ReadObjectAny -------------------------------------------------------- */

    /** A pointer member: null, an object already read, or a new object behind a class tag. */
    public Object readObjectAny(RBuffer b) {
        final long beg = b.displacement();
        long bcnt = b.u32();
        int vers;
        long start = 0;
        long tag;
        if ((bcnt & RBuffer.BYTE_COUNT_MASK) == 0 || bcnt == RBuffer.NEW_CLASS_TAG) {
            vers = 0;
            tag = bcnt;
            bcnt = 0;
            if (b.tagLog != null && tag != 0 && tag != RBuffer.NEW_CLASS_TAG) b.tagLog.add(b.position() - 4);
        } else {
            vers = 1;
            start = b.displacement();
            tag = b.u32();
            bcnt &= ~RBuffer.BYTE_COUNT_MASK;
            if (b.tagLog != null && tag != 0 && tag != RBuffer.NEW_CLASS_TAG) b.tagLog.add(b.position() - 4);
        }
        if ((tag & RBuffer.CLASS_MASK) == 0) {
            if (tag == 0) return null;
            final Object known = b.refs.get(tag);
            if (known == null) {
                b.moveToDisplacement(beg + bcnt + 4);
                return null;
            }
            return known;
        }
        final String className;
        if (tag == RBuffer.NEW_CLASS_TAG) {
            className = b.cstring();
            b.refs.put(vers > 0 ? start + RBuffer.MAP_OFFSET : (long) b.refs.size() + 1, new RBuffer.ClassTag(className));
        } else {
            final Object c = b.refs.get(tag & ~RBuffer.CLASS_MASK);
            if (!(c instanceof RBuffer.ClassTag ct)) {
                b.moveToDisplacement(beg + bcnt + 4);
                return null;
            }
            className = ct.name();
        }
        final long objectKey = vers > 0 ? beg + RBuffer.MAP_OFFSET : (long) b.refs.size() + 1;
        // registered before its members are read, as ROOT does, so that a member
        // may point back at it (a branch's fBranchCount at the branch holding it)
        final Object obj = readClass(b, className, objectKey);
        b.refs.put(objectKey, obj);
        if (bcnt > 0) b.moveToDisplacement(beg + bcnt + 4);
        return obj;
    }

    /* ---- one object of a known class ------------------------------------------------ */

    /** An object of that class, its header included. */
    public Object readClass(RBuffer b, String className) {
        return readClass(b, className, -1);
    }

    /** The same, the object registered under a tag before its members are read. */
    private Object readClass(RBuffer b, String className, long refKey) {
        switch (className) {
            case "TObject":
                return readTObject(b);
            case "TString":
                return b.tstring();
            case "TNamed":
                return readTNamed(b);
            case "TList":
            case "THashList":
                return readTList(b, className);
            case "TObjArray":
                return readTObjArray(b);
            case "TObjString":
                return readTObjString(b);
            case "TArrayC":
            case "TArrayS":
            case "TArrayI":
            case "TArrayL":
            case "TArrayL64":
            case "TArrayF":
            case "TArrayD":
                return readTArray(b, className);
            case "TDatime":
                return b.u32();
            case "TBasket":
                return readTBasket(b);
            case "TStreamerInfo":
                return readStreamerInfo(b);
            case "TClonesArray":
                return readTClonesArray(b);
            case "TRefArray":
                return readTRefArray(b);
            case "TRef":
                return readTRef(b);
            case "TMatrixTSym<float>":
            case "TMatrixTSym<double>":
            case "TMatrixFSym":
            case "TMatrixDSym":
                return readTMatrixTSym(b, className);
            case "TStreamerBase":
            case "TStreamerBasicType":
            case "TStreamerBasicPointer":
            case "TStreamerLoop":
            case "TStreamerObject":
            case "TStreamerObjectPointer":
            case "TStreamerObjectAny":
            case "TStreamerObjectAnyPointer":
            case "TStreamerString":
            case "TStreamerSTL":
            case "TStreamerSTLstring":
            case "TStreamerArtificial":
                return readStreamerElement(b, className);
            case "TMap":
                return readTMap(b);
            case "TExMap":
                return readTExMap(b);
            default:
                return switch (Cpp.of(className).sort()) {
                    case TEXT -> readText(b);
                    case SEQUENCE, MAP -> readSTL(b, className, 0);
                    default -> readByStreamer(b, className, refKey);
                };
        }
    }

    /** A class read by its TStreamerInfo: header, members, then on to where the header said it ends. */
    private Object readByStreamer(RBuffer b, String className, long refKey) {
        final RBuffer.Header h = b.header();
        final Streamers.Info info = described(className, h.version(), h.checksum());
        final RObject o = new RObject(className, h.version());
        if (refKey >= 0) b.refs.put(refKey, o);
        if (info == null) {
            o.members.put("@unread", "no description of " + className + " v" + h.version() + " in the file");
            b.end(h);
            return o;
        }
        readMembers(b, info, o);
        if (h.counted() && b.position() != h.end()) {
            // What the description says is not what was written, so none of the values is certain.
            o.members.put("@unread", explained(className + " v" + h.version(), b.position() - h.start(), h.end() - h.start()));
        }
        b.end(h);
        return o;
    }

    /** What to say of something whose reading does not end where it ends. */
    static String explained(String what, int read, int of) {
        return what + " takes " + of + " bytes, and what the file says of it " + (read > of ? "more than those" : "only " + read);
    }

    /** The description of a class; for a pair the file has none of, the one its name gives. */
    private Streamers.Info described(String className, int version, long checksum) {
        final Streamers.Info info = streamers.find(className, version, checksum);
        return info != null ? info : pair(className);
    }

    /** The classes whose own code is written here again; the others are read by their descriptions. */
    static final Set<String> BY_HAND = Set.of("TObject", "TString", "string", "TList", "THashList", "TObjArray", "TMap", "TExMap",
        "TArrayC", "TArrayS", "TArrayI", "TArrayL", "TArrayL64", "TArrayF", "TArrayD", "TDatime", "TBasket", "TStreamerInfo",
        "TClonesArray", "TRefArray", "TRef", "TMatrixTSym<float>", "TMatrixTSym<double>", "TMatrixFSym", "TMatrixDSym");

    /**
     * A whole object, as an entry of a branch that is not split holds it. ROOT writes its members with nothing in front of
     * them (TBranchElement::FillLeavesMember), for the branch says of which class it is; only a class with a Streamer of its
     * own puts a header there (FillLeavesCustomStreamer). The header that comes first may then be that of a part of the
     * object, what it has from the class it is based on. So a header is the object's own only when it counts all there is, and
     * when reading the object behind it ends there; otherwise its members are read from the first byte.
     *
     * @param version  the version of the class, as the branch says
     * @param checksum its checksum, by which a class without versions is known
     */
    public Object readWhole(RBuffer b, String className, int version, long checksum) {
        final Cpp type = Cpp.of(className);
        if (type.sort() != Cpp.Sort.OBJECT || BY_HAND.contains(type.name())) return readClass(b, className);
        final int start = b.position();
        final Streamers.Info info = described(className, version, checksum);
        Object own = null;
        RuntimeException failed = null;
        if (b.headedWhole()) {
            try {
                own = readClass(b, className);
                if (!(own instanceof RObject r) || !r.has("@unread")) return own;
            } catch (RuntimeException e) {
                failed = e;
            }
            b.position(start);
            b.refs.clear();
        }
        final RObject o = new RObject(className, info == null ? version : info.version());
        if (info == null) {
            if (failed != null) throw failed;
            o.members.put("@unread", "no description of " + className + " v" + version + " in the file");
            b.position(b.limit());
            return own != null ? own : o;
        }
        try {
            readMembers(b, info, o);
        } catch (RuntimeException e) {
            if (own == null && failed == null) throw e;
            b.position(start);
        }
        if (b.remaining() == 0 || own == null && failed == null) return o;
        if (failed != null) throw failed;
        b.position(b.limit());
        return own;
    }

    /* ---- the members of objects ----------------------------------------------------------- */

    /** Every member of a class description into an object (base members merged in). */
    public void readMembers(RBuffer b, Streamers.Info info, RObject into) {
        for (Streamers.Element e : info.elements()) put(into, e, readElement(b, e, into));
    }

    private static void put(RObject into, Streamers.Element e, Object v) {
        if (!e.isBase()) {
            into.members.put(e.name(), v);
        } else if (v instanceof RObject base) {
            into.members.putAll(base.members);
        } else if (v != null && v.getClass().isArray()) {
            // A TArray base (TH1D is a TH1 and a TArrayD) comes back as
            // its values: they are the bin contents, and were dropped.
            into.members.put("fArray", v);
        }
    }

    /**
     * What stands in front of a member that is a std::string, a collection or a counted array of objects: a header. ROOT
     * writes one for all the objects whose members come one after the other, and for all the elements when the member is an
     * array of them, so it belongs to no single value.
     */
    private final class Front {
        /** The last one met with anything behind it; null when there was none. */
        private RBuffer.Header header;
        /** Of which version, or checksum, the elements of a collection are when their members come one at a time. */
        private int version;
        private long checksum;

        /** In front of collections, where it is passed over as they come. */
        Front() {
        }

        /** In front of a member of n objects. */
        Front(RBuffer b, Streamers.Element e, int n) {
            if (isText(e)) {
                // not everybody writes one: what Sphere itself wrote for long has the texts alone
                if (b.headedStrings(n * Math.max(1, e.arrayLength()))) header = b.header();
            } else if (!e.isSTL()) {
                header = b.header();
            }
        }

        /**
         * Passes over the headers in front of a collection: the one for all of them, or the one that each has when somebody
         * else wrote them. One with nothing behind it is that of a member of no objects.
         */
        void pass(RBuffer b, int until) {
            while (b.position() < until && b.headed()) {
                final RBuffer.Header h = b.header();
                final boolean apart = h.memberWise() && h.end() > b.position();
                final int v = apart ? b.u16() : 0;
                final long sum = apart && v == 0 ? b.u32() : 0;
                if (h.end() > b.position()) {
                    header = h;
                    version = v;
                    checksum = sum;
                }
            }
        }

        boolean memberWise() {
            return header != null && header.memberWise();
        }

        /** Where the header says everything behind it ends, what was read has to end as well. */
        void end(RBuffer b, String what) {
            if (header == null) return;
            // the members of no objects, which some write a header for all the same
            final RBuffer.Header mine = header;
            pass(b, mine.end());
            header = mine;
            if (b.position() != mine.end()) {
                throw new IllegalStateException(explained(what, b.position() - mine.start(), mine.end() - mine.start()));
            }
        }
    }

    static boolean isText(Streamers.Element e) {
        return e.type() == Streamers.K_STLSTRING || e.kind().equals("TStreamerSTLstring")
            || e.kind().equals("TStreamerSTL") && Cpp.of(e.typeName()).sort() == Cpp.Sort.TEXT;
    }

    static boolean fronted(Streamers.Element e) {
        return e.isSTL() || e.type() == Streamers.K_STLSTRING || bare(e.type()) == Streamers.K_STREAMLOOP;
    }

    /** The kind of the elements, for that of an array of what is no number. */
    static int bare(int type) {
        final int t = type - Streamers.K_OFFSET_L;
        return t == Streamers.K_CHARSTAR || t >= Streamers.K_OBJECT && t <= Streamers.K_ANYPP || t == Streamers.K_STREAMLOOP ? t : type;
    }

    /** One member, of whatever kind its description says. */
    public Object readElement(RBuffer b, Streamers.Element e, RObject owner) {
        if (e.isBase()) return readClass(b, e.name());
        if (!fronted(e)) return member(b, e, owner, null);
        final Front f = new Front(b, e, 1);
        final Object v = member(b, e, owner, f);
        f.end(b, e.typeName() + " " + e.name());
        return v;
    }

    /**
     * One member of n objects, its values one after the other: the way ROOT writes the objects of a collection, whether all
     * their members are in one record or each of them has a branch.
     *
     * @param owners the objects, whose members read before say how long an array is; null when none has such a size
     */
    public List<Object> readElements(RBuffer b, Streamers.Element e, int n, List<RObject> owners) {
        final List<Object> out = new ArrayList<>(n);
        final Front f = !e.isBase() && fronted(e) ? new Front(b, e, n) : null;
        for (int i = 0; i < n; i++) {
            out.add(e.isBase() ? readClass(b, e.name()) : member(b, e, owners == null ? null : owners.get(i), f));
        }
        if (f != null) f.end(b, e.typeName() + " " + e.name());
        return out;
    }

    /** The member of one object, behind what stands in front of it: one value, or those of an array. */
    private Object member(RBuffer b, Streamers.Element e, RObject owner, Front f) {
        final int t = e.type();
        if (t > 0 && t < Streamers.K_OFFSET_P && t % Streamers.K_OFFSET_L != Streamers.K_CHARSTAR && !e.isSTL()) {
            return t < Streamers.K_OFFSET_L ? readBasic(b, t, e.title())
                : readBasicArray(b, t - Streamers.K_OFFSET_L, Math.max(e.arrayLength(), 0), e.title());
        }
        if (e.arrayDim() <= 0 && e.arrayLength() <= 1) return one(b, e, owner, f);
        final List<Object> out = new ArrayList<>(e.arrayLength());
        for (int i = 0; i < e.arrayLength(); i++) out.add(one(b, e, owner, f));
        return out;
    }

    private Object one(RBuffer b, Streamers.Element e, RObject owner, Front f) {
        if (isText(e)) return b.tstring();
        if (e.isSTL()) return collection(b, Cpp.of(e.typeName()), e.ctype(), f);
        final int t = bare(e.type());
        if (t > Streamers.K_OFFSET_P && t < Streamers.K_OBJECT) {
            // a pointer to numbers: whether it points to any, then as many as another member says
            return readBasicArray(b, t - Streamers.K_OFFSET_P, b.i8() != 0 ? size(e, owner) : 0, e.title());
        }
        switch (t) {
            case Streamers.K_CHARSTAR: {
                // char*: TBufferFile::ReadCharStar, a length then the characters. It
                // sits among the basic types by number but is not one of them.
                final int n = b.i32();
                return new String(b.bytes(Math.max(n, 0)), java.nio.charset.StandardCharsets.UTF_8);
            }
            case Streamers.K_OBJECT:
            case Streamers.K_ANY:
            case Streamers.K_OBJECTP:
            case Streamers.K_ANYP:
                // A pointer commented //-> is never null: TBufferFile::WriteFastArray
                // streams the object itself, header and all, with no class tag in
                // front (isPreAlloc). Reading a tag there took the object's byte
                // count for a class reference and lost the place.
                return readClass(b, stripPointer(e.typeName()));
            case Streamers.K_OBJECTPP:
            case Streamers.K_ANYPP:
                // a pointer that may be null: a tag, a new class, or a reference
                return readObjectAny(b);
            case Streamers.K_STREAMLOOP: {
                // Class *fArray; //[fN]: behind the header fN objects, each
                // streamed by its class, or each behind a tag for Class **.
                final int n = size(e, owner);
                final boolean pointers = e.typeName().strip().endsWith("**");
                final String cls = stripPointer(e.typeName());
                final List<Object> out = new ArrayList<>(Math.max(0, n));
                for (int i = 0; i < n; i++) out.add(pointers ? readObjectAny(b) : readClass(b, cls));
                return out;
            }
            case Streamers.K_TSTRING:
                return b.tstring();
            case Streamers.K_TOBJECT:
                return readTObject(b);
            case Streamers.K_TNAMED:
                return readTNamed(b);
            default:
                throw new IllegalStateException("member " + e.name() + " of type " + e.type() + " (" + e.typeName()
                    + ") is not read by this reader");
        }
    }

    /** How many elements an array has whose size is another member of the same object. */
    private static int size(Streamers.Element e, RObject owner) {
        if (owner == null || !owner.has(e.countName())) {
            throw new IllegalStateException("the size of " + e.name() + ", " + e.countName() + ", is not known");
        }
        return owner.integer(e.countName());
    }

    private static String stripPointer(String typeName) {
        String s = typeName.strip();
        while (s.endsWith("*")) s = s.substring(0, s.length() - 1).strip();
        return s;
    }

    /* ---- numbers ------------------------------------------------------------------------ */

    /**
     * A value of a basic type; Double32 and Float16 as their title's range says. A 64-bit number without a sign is the long
     * of the same bits, negative from 2^63 on.
     */
    public Object readBasic(RBuffer b, int type, String title) {
        return switch (type) {
            case Streamers.K_CHAR, Streamers.K_LEGACYCHAR -> b.i8();
            case Streamers.K_SHORT -> b.i16();
            case Streamers.K_INT, Streamers.K_COUNTER -> b.i32();
            case Streamers.K_LONG, Streamers.K_LONG64, Streamers.K_ULONG, Streamers.K_ULONG64 -> b.i64();
            case Streamers.K_FLOAT -> b.f32();
            case Streamers.K_DOUBLE -> b.f64();
            case Streamers.K_DOUBLE32 -> readDouble32(b, title, false);
            case Streamers.K_FLOAT16 -> (float) readDouble32(b, title, true);
            case Streamers.K_UCHAR -> b.u8();
            case Streamers.K_USHORT -> b.u16();
            case Streamers.K_UINT -> b.u32();
            case Streamers.K_BITS -> readBits(b);
            case Streamers.K_BOOL -> b.bool();
            default -> throw new IllegalStateException("basic type " + type + " is not read by this reader");
        };
    }

    /**
     * Double32_t and Float16_t, as TBufferFile::ReadDouble32 and ReadFloat16
     * read them from what TStreamerElement::GetRange made of the member's
     * comment:
     * <ul>
     * <li>a range [xmin,xmax(,nbits)] with xmin &lt; xmax: an unsigned integer
     *     over the range, factor = 2^nbits / (xmax - xmin) (0xffffffff for 32 bits);</li>
     * <li>[0,0,nbits] with nbits &lt; 15: a float truncated to nbits of mantissa,
     *     stored in three bytes (exponent, then sign and mantissa);</li>
     * <li>otherwise a Double32_t is a plain float, and a Float16_t is the
     *     truncated float with 12 bits of mantissa.</li>
     * </ul>
     * Reading four bytes where ROOT wrote three lost the place in the record
     * for every member after it.
     */
    private static double readDouble32(RBuffer b, String title, boolean float16) {
        final double[] range = double32Range(title);
        final double factor = range[0];
        final double xmin = range[1];
        if (factor != 0) {
            final long aint = b.u32();
            final double value = aint / factor + xmin;
            return float16 ? (float) value : value;
        }
        int nbits = (int) xmin;
        if (float16 && nbits == 0) nbits = 12;
        if (nbits == 0) return b.f32();
        return readWithNbits(b, nbits);
    }

    /** TBufferFile::ReadWithNbits: one byte of exponent, two of sign and truncated mantissa. */
    static float readWithNbits(RBuffer b, int nbits) {
        final int exponent = b.u8();
        final int mantissa = b.u16();
        int bits = exponent << 23;
        bits |= (mantissa & ((1 << (nbits + 1)) - 1)) << (23 - nbits);
        float value = Float.intBitsToFloat(bits);
        if (((1 << (nbits + 1)) & mantissa) != 0) value = -value;
        return value;
    }

    private static final java.util.Map<String, double[]> RANGES = new java.util.concurrent.ConcurrentHashMap<>();

    /** {factor, xmin, xmax} as TStreamerElement::GetRange derives them; zeros when the comment has none. */
    static double[] double32Range(String title) {
        if (title == null || title.indexOf('[') < 0) return NO_RANGE;
        return RANGES.computeIfAbsent(title, ObjectReader::parseRange);
    }

    private static final double[] NO_RANGE = new double[3];

    private static double[] parseRange(String comments) {
        int left = comments.indexOf('[');
        if (left < 0) return NO_RANGE;
        int right = comments.indexOf(']', left);
        if (right < 0) return NO_RANGE;
        int comma = comments.indexOf(',', left);
        if (comma < 0 || comma > right) {
            // the first bracket may be a dimension, as in [fN][0,1,12]
            left = comments.indexOf('[', right);
            if (left < 0) return NO_RANGE;
            right = comments.indexOf(']', left);
            if (right < 0) return NO_RANGE;
            comma = comments.indexOf(',', left);
            if (comma < 0 || comma > right) return NO_RANGE;
        }
        int comma2 = comments.indexOf(',', comma + 1);
        if (comma2 > right) comma2 = -1;
        int nbits = 32;
        if (comma2 >= 0) {
            nbits = (int) leadingNumber(comments.substring(comma2 + 1, right), 32);
            if (nbits < 2 || nbits > 32) nbits = 32;
            right = comma2;
        }
        double xmin = rangeValue(comments.substring(left + 1, comma));
        final double xmax = rangeValue(comments.substring(comma + 1, right));
        final double bigint = nbits < 32 ? (double) (1L << nbits) : 4294967295.0;
        double factor = 0;
        if (xmin < xmax) factor = bigint / (xmax - xmin);
        if (xmin >= xmax && nbits < 15) xmin = nbits + 0.1;
        return new double[]{factor, xmin, xmax};
    }

    /** One bound of a range: a number, or one of the spellings of pi GetRange knows. */
    private static double rangeValue(String raw) {
        final String s = raw.toLowerCase(Locale.ROOT).replace(" ", "");
        if (s.contains("pi")) {
            double v;
            if (s.contains("2pi") || s.contains("2*pi") || s.contains("twopi")) v = 2 * Math.PI;
            else if (s.contains("pi/2")) v = Math.PI / 2;
            else if (s.contains("pi/4")) v = Math.PI / 4;
            else v = Math.PI;
            return s.contains("-") ? -v : v;
        }
        return leadingNumber(s, 0);
    }

    /** What sscanf("%lg") would read at the start of the text; the fallback when it reads nothing. */
    private static double leadingNumber(String text, double fallback) {
        final String s = text.strip();
        final java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("^[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?").matcher(s);
        if (!m.find()) return fallback;
        try {
            return Double.parseDouble(m.group());
        } catch (NumberFormatException notANumber) {
            return fallback;
        }
    }

    /** The fBits of a TObject on their own: when it is referenced, the process it was made by comes behind them. */
    private static long readBits(RBuffer b) {
        final long bits = b.u32();
        if ((bits & IS_REFERENCED) != 0) b.u16();
        return bits;
    }

    /** n values of a basic type, as the primitive array that all of them fit in. */
    public Object readBasicArray(RBuffer b, int type, int n, String title) {
        switch (type) {
            case Streamers.K_CHAR, Streamers.K_LEGACYCHAR: {
                return b.bytes(n);
            }
            case Streamers.K_UCHAR: {
                final short[] out = new short[n];
                for (int i = 0; i < n; i++) out[i] = (short) b.u8();
                return out;
            }
            case Streamers.K_BOOL: {
                final boolean[] out = new boolean[n];
                for (int i = 0; i < n; i++) out[i] = b.bool();
                return out;
            }
            case Streamers.K_SHORT: {
                final short[] out = new short[n];
                for (int i = 0; i < n; i++) out[i] = b.i16();
                return out;
            }
            case Streamers.K_USHORT: {
                final int[] out = new int[n];
                for (int i = 0; i < n; i++) out[i] = b.u16();
                return out;
            }
            case Streamers.K_INT, Streamers.K_COUNTER: {
                final int[] out = new int[n];
                for (int i = 0; i < n; i++) out[i] = b.i32();
                return out;
            }
            case Streamers.K_UINT, Streamers.K_BITS: {
                final long[] out = new long[n];
                for (int i = 0; i < n; i++) out[i] = type == Streamers.K_BITS ? readBits(b) : b.u32();
                return out;
            }
            case Streamers.K_LONG, Streamers.K_LONG64, Streamers.K_ULONG, Streamers.K_ULONG64: {
                final long[] out = new long[n];
                for (int i = 0; i < n; i++) out[i] = b.i64();
                return out;
            }
            case Streamers.K_FLOAT: {
                final float[] out = new float[n];
                for (int i = 0; i < n; i++) out[i] = b.f32();
                return out;
            }
            case Streamers.K_DOUBLE: {
                final double[] out = new double[n];
                for (int i = 0; i < n; i++) out[i] = b.f64();
                return out;
            }
            case Streamers.K_DOUBLE32, Streamers.K_FLOAT16: {
                final double[] out = new double[n];
                for (int i = 0; i < n; i++) out[i] = ((Number) readBasic(b, type, title)).doubleValue();
                return out;
            }
            default:
                throw new IllegalStateException("arrays of type " + type + " are not read by this reader");
        }
    }

    /* ---- STL collections ---------------------------------------------------------- */

    /** The basic type a C++ type name stands for, or 0 when it is not one. */
    public static int basicType(String typeName) {
        return switch (typeName.strip()) {
            case "char", "Char_t", "signed char", "int8_t" -> Streamers.K_CHAR;
            case "unsigned char", "UChar_t", "Byte_t", "uint8_t" -> Streamers.K_UCHAR;
            case "short", "Short_t", "short int", "int16_t" -> Streamers.K_SHORT;
            case "unsigned short", "UShort_t", "unsigned short int", "uint16_t" -> Streamers.K_USHORT;
            case "int", "Int_t", "int32_t" -> Streamers.K_INT;
            case "unsigned int", "UInt_t", "unsigned", "uint32_t" -> Streamers.K_UINT;
            case "long", "Long_t", "long int" -> Streamers.K_LONG;
            case "unsigned long", "ULong_t", "unsigned long int", "size_t" -> Streamers.K_ULONG;
            case "long long", "Long64_t", "long long int", "int64_t" -> Streamers.K_LONG64;
            case "unsigned long long", "ULong64_t", "unsigned long long int", "uint64_t" -> Streamers.K_ULONG64;
            case "float", "Float_t" -> Streamers.K_FLOAT;
            case "double", "Double_t" -> Streamers.K_DOUBLE;
            case "Double32_t" -> Streamers.K_DOUBLE32;
            case "Float16_t" -> Streamers.K_FLOAT16;
            case "bool", "Bool_t" -> Streamers.K_BOOL;
            default -> 0;
        };
    }

    /** The template argument of "vector<X>" (X itself when it is not a template). */
    public static String innerType(String typeName) {
        final String s = typeName.strip();
        final int a = s.indexOf('<');
        final int z = s.lastIndexOf('>');
        if (a < 0 || z < a) return s;
        String inner = s.substring(a + 1, z).strip();
        // vector<T, allocator<T> >: the first argument only
        int depth = 0;
        for (int i = 0; i < inner.length(); i++) {
            final char c = inner.charAt(i);
            if (c == '<') depth++;
            else if (c == '>') depth--;
            else if (c == ',' && depth == 0) {
                inner = inner.substring(0, i).strip();
                break;
            }
        }
        if (inner.startsWith("const ")) inner = inner.substring(6).strip();
        return inner;
    }

    /**
     * A type of C++ taken apart by its name, once: what a collection holds follows from nothing else.
     *
     * @param number the basic type, 0 when it is not one
     * @param first  what a collection holds, the keys of a map, or what a pointer points to
     * @param second the values of a map
     */
    record Cpp(String name, Sort sort, int number, Cpp first, Cpp second) {
        enum Sort { NUMBER, TEXT, SEQUENCE, MAP, POINTER, OBJECT }

        private static final Map<String, Cpp> KNOWN = new ConcurrentHashMap<>();
        /** What changes nothing in what is written. */
        private static final Pattern NOISE =
            Pattern.compile("\\bstd::(?:__\\w+::)?|\\bconst\\b|\\bROOT::VecOps::(?=RVec\\b)|[\\s&]+$");

        static Cpp of(String typeName) {
            Cpp t = KNOWN.get(typeName);
            if (t == null) KNOWN.put(typeName, t = parse(NOISE.matcher(typeName).replaceAll("").strip()));
            return t;
        }

        private static Cpp parse(String s) {
            if (s.endsWith("*")) return new Cpp(s, Sort.POINTER, 0, of(s.substring(0, s.length() - 1)), null);
            final int basic = basicType(s);
            if (basic != 0) return new Cpp(s, Sort.NUMBER, basic, null, null);
            final int at = s.endsWith(">") ? s.indexOf('<') : -1;
            switch (at < 0 ? s : s.substring(0, at).strip()) {
                case "string", "TString", "basic_string":
                    return new Cpp(s, Sort.TEXT, 0, null, null);
                case "vector", "list", "forward_list", "deque", "set", "multiset", "unordered_set", "unordered_multiset", "RVec":
                    if (at > 0) return new Cpp(s, Sort.SEQUENCE, 0, of(ObjectWriter.templateArguments(s)[0]), null);
                    break;
                case "map", "multimap", "unordered_map", "unordered_multimap":
                    if (at > 0) {
                        final String[] kv = ObjectWriter.templateArguments(s);
                        return new Cpp(s, Sort.MAP, 0, of(kv[0]), of(kv[1]));
                    }
                    break;
                case "bitset":
                    if (at > 0) return new Cpp(s, Sort.SEQUENCE, 0, of("bool"), null);
                    break;
                default:
                    break;
            }
            return new Cpp(s, Sort.OBJECT, 0, null, null);
        }

        /** The class of what a map holds. */
        String pair() {
            return "pair<" + first.name + "," + second.name + (second.name.endsWith(">") ? " >" : ">");
        }
    }

    /** What a pair has when the file does not describe it: two members, of the types it is named after. */
    static Streamers.Info pair(String className) {
        final String s = Cpp.of(className).name();
        if (!s.startsWith("pair<")) return null;
        final String[] kv = ObjectWriter.templateArguments(s);
        return new Streamers.Info(className, "", ObjectWriter.pairChecksum(kv[0], kv[1]), 0,
            List.of(member("first", kv[0]), member("second", kv[1])), null);
    }

    private static Streamers.Element member(String name, String typeName) {
        final Cpp t = Cpp.of(typeName);
        final String kind;
        final int type;
        switch (t.sort()) {
            case NUMBER -> {
                kind = "TStreamerBasicType";
                type = t.number();
            }
            case TEXT -> {
                final boolean own = t.name().equals("TString");
                kind = own ? "TStreamerString" : "TStreamerSTLstring";
                type = own ? Streamers.K_TSTRING : Streamers.K_STLSTRING;
            }
            case SEQUENCE, MAP -> {
                kind = "TStreamerSTL";
                type = Streamers.K_STL;
            }
            case POINTER -> {
                kind = "TStreamerObjectAnyPointer";
                type = Streamers.K_ANYPP;
            }
            default -> {
                kind = "TStreamerObjectAny";
                type = Streamers.K_ANY;
            }
        }
        return new Streamers.Element(kind, name, "", type, 0, 0, 0, new int[5], t.name(), 0, "", "", 0, 0, null);
    }

    /**
     * An STL collection behind its header, which says whether its objects
     * were written one by one or member by member. Numbers come back as a
     * primitive array, strings as a List of String, objects as a List of
     * RObject, what a map holds as a List of two-element Lists (key, value),
     * and collections of collections as a List of any of these.
     */
    public Object readSTL(RBuffer b, String typeName, int ctype) {
        final Front f = new Front();
        final Object v = collection(b, Cpp.of(typeName), ctype, f);
        f.end(b, typeName);
        return v;
    }

    /** A std::string on its own, behind a header or not. */
    private static String readText(RBuffer b) {
        if (b.headedStrings(1)) b.header();
        return b.tstring();
    }

    /** One collection behind what stands in front of it: how many elements it has, and those. */
    private Object collection(RBuffer b, Cpp type, int ctype, Front f) {
        // a pointer to a collection is written as what it points to
        final Cpp t = type.sort() == Cpp.Sort.POINTER ? type.first() : type;
        f.pass(b, Integer.MAX_VALUE);
        final int n = b.i32();
        if (n < 0 || n > b.remaining() && !f.memberWise()) {
            throw new IllegalStateException("a " + t.name() + " of " + n + " elements where " + b.remaining() + " bytes are left");
        }
        if (t.sort() == Cpp.Sort.MAP) {
            final List<Object> out = new ArrayList<>(n);
            if (f.memberWise()) {
                for (RObject p : apart(b, t.pair(), n, f)) out.add(Arrays.asList(p.get("first"), p.get("second")));
            } else {
                for (int i = 0; i < n; i++) {
                    final Object key = value(b, t.first());
                    out.add(Arrays.asList(key, value(b, t.second())));
                }
            }
            return out;
        }
        if (t.sort() != Cpp.Sort.SEQUENCE) {
            // a name given to a collection, of which nothing is known but that it holds numbers
            if (ctype > 0 && ctype < Streamers.K_OFFSET_L && ctype != Streamers.K_CHARSTAR) return readBasicArray(b, ctype, n, "");
            throw new IllegalStateException("collections of type " + t.name() + " are not read by this reader");
        }
        return f.memberWise() ? new ArrayList<Object>(apart(b, t.first().name(), n, f)) : values(b, t.first(), ctype, n);
    }

    /** n objects whose members come one after the other: the first one of all of them, then the second one, ... */
    private List<RObject> apart(RBuffer b, String className, int n, Front f) {
        final Streamers.Info info = described(className, f.version, f.checksum);
        if (info == null) throw new IllegalStateException("no description of " + className + " in the file");
        if (n > b.remaining() && !info.elements().isEmpty()) {
            throw new IllegalStateException(n + " objects of class " + className + " where " + b.remaining() + " bytes are left");
        }
        final List<RObject> objects = new ArrayList<>(n);
        for (int i = 0; i < n; i++) objects.add(new RObject(className, f.version));
        readMemberWise(b, info, objects);
        return objects;
    }

    /** n values of a type, one after the other as a collection holds them. */
    private Object values(RBuffer b, Cpp type, int ctype, int n) {
        int basic = type.number();
        if (basic == 0 && type.sort() == Cpp.Sort.OBJECT && ctype > 0 && ctype < Streamers.K_OFFSET_L
            && ctype != Streamers.K_CHARSTAR && !streamers.knows(type.name())) {
            basic = ctype; // an enumeration, or another name of a number
        }
        if (basic != 0) return readBasicArray(b, basic, n, "");
        final List<Object> out = new ArrayList<>(n);
        switch (type.sort()) {
            case TEXT -> {
                final boolean one = n > 0 && b.headedStrings(n);
                if (one) b.header();
                for (int i = 0; i < n; i++) out.add(one ? b.tstring() : readText(b));
            }
            case SEQUENCE, MAP -> {
                final Front f = new Front();
                for (int i = 0; i < n; i++) out.add(collection(b, type, 0, f));
                f.end(b, type.name());
            }
            case POINTER -> {
                if (type.first().sort() == Cpp.Sort.NUMBER) {
                    throw new IllegalStateException("collections of " + type.name() + " are not read by this reader");
                }
                for (int i = 0; i < n; i++) out.add(readObjectAny(b));
            }
            default -> {
                for (int i = 0; i < n; i++) out.add(readClass(b, type.name()));
            }
        }
        return out;
    }

    private Object value(RBuffer b, Cpp type) {
        return type.number() != 0 ? readBasic(b, type.number(), "") : ((List<?>) values(b, type, 0, 1)).get(0);
    }

    /** All the first members of n objects, then all the second ones, ... */
    private void readMemberWise(RBuffer b, Streamers.Info info, List<RObject> objects) {
        final int n = objects.size();
        if (n == 0) return;
        for (Streamers.Element e : info.elements()) {
            final int t = e.type();
            if (e.isBase() && !e.name().equals("TNamed") && !BY_HAND.contains(e.name())) {
                // A base is spread member by member as well, unless it is written
                // by a Streamer of its own: then it is there whole for each object,
                // as TObject and TNamed always are.
                final Streamers.Info base = streamers.find(e.name(), e.baseVersion(), e.baseChecksum());
                if (!whole(b, e.name(), base == null ? e.baseVersion() : base.version(), n)) {
                    if (base == null) throw new IllegalStateException("no description of base " + e.name() + " in the file");
                    readMemberWise(b, base, objects);
                    continue;
                }
            } else if (!e.isBase() && t > 0 && t < Streamers.K_OFFSET_L && t != Streamers.K_CHARSTAR && !e.isSTL()) {
                for (int i = 0; i < n; i++) objects.get(i).members.put(e.name(), readBasic(b, t, e.title()));
                continue;
            }
            final List<Object> values = readElements(b, e, n, objects);
            for (int i = 0; i < n; i++) put(objects.get(i), e, values.get(i));
        }
    }

    /** Whether n objects of a class come next, each behind a header of its own. */
    private boolean whole(RBuffer b, String className, int version, int n) {
        final int start = b.position();
        boolean all = true;
        for (int i = 0; i < n && all; i++) {
            all = b.headed();
            if (all) {
                final RBuffer.Header h = b.header();
                final Streamers.Info of = h.checksum() == 0 ? null : streamers.byChecksum(h.checksum());
                all = h.version() != 0 ? h.version() == version : of != null && of == streamers.find(className, version, h.checksum());
                b.end(h);
            }
        }
        b.position(start);
        return all;
    }

    /* ---- the classes ROOT streams by hand ------------------------------------------------ */

    /** TObject: a version (no byte count), fUniqueID, fBits, and a process id when referenced. */
    public RObject readTObject(RBuffer b) {
        final int start = b.position();
        final long first = b.u32();
        int version;
        if ((first & RBuffer.BYTE_COUNT_MASK) != 0) {
            version = b.u16();
        } else {
            b.position(start);
            version = b.u16();
        }
        final RObject o = new RObject("TObject", version);
        o.members.put("fUniqueID", b.u32());
        final long bits = b.u32();
        o.members.put("fBits", bits);
        if ((bits & IS_REFERENCED) != 0) b.u16();
        return o;
    }

    public RObject readTNamed(RBuffer b) {
        final RBuffer.Header h = b.header();
        final RObject o = new RObject("TNamed", h.version());
        o.members.putAll(readTObject(b).members);
        o.members.put("fName", b.tstring());
        o.members.put("fTitle", b.tstring());
        b.end(h);
        return o;
    }

    private List<Object> readTList(RBuffer b, String className) {
        final RBuffer.Header h = b.header();
        final RList out = new RList();
        out.className = className;
        if (h.version() > 3) {
            out.bits = readTObject(b).number("fBits");
            out.name = b.tstring();
            final int n = b.i32();
            for (int i = 0; i < n; i++) {
                readItem(b, out);
                int nch = b.u8();
                if (h.version() > 4 && nch == 255) nch = b.i32();
                b.skip(nch);
            }
        }
        b.end(h);
        return out;
    }

    private List<Object> readTObjArray(RBuffer b) {
        final RBuffer.Header h = b.header();
        final RList out = new RList();
        if (h.version() > 2) out.bits = readTObject(b).number("fBits");
        if (h.version() > 1) out.name = b.tstring();
        final int n = b.i32();
        b.i32(); // fLowerBound
        for (int i = 0; i < n; i++) readItem(b, out);
        b.end(h);
        return out;
    }

    /** The next item of a list, which keeps what a TObjString has beside its text. */
    private void readItem(RBuffer b, RList out) {
        lastText = null;
        final Object item = readObjectAny(b);
        if (item instanceof String && lastText != null) {
            final long bits = lastText.number("fBits");
            final long id = lastText.number("fUniqueID");
            if (bits != RList.BITS) out.stringBits.put(out.size(), bits);
            if (id != 0) out.stringIds.put(out.size(), id);
        }
        out.add(item);
    }

    /** TMap::Streamer: TObject, name, how many there are, then every key and its value behind a tag; as Lists of the two. */
    private List<Object> readTMap(RBuffer b) {
        final RBuffer.Header h = b.header();
        final RList out = new RList();
        out.className = "TMap";
        if (h.version() > 2) out.bits = readTObject(b).number("fBits");
        if (h.version() > 1) out.name = b.tstring();
        final int n = b.i32();
        for (int i = 0; i < n; i++) {
            final Object key = readObjectAny(b);
            out.add(Arrays.asList(key, readObjectAny(b)));
        }
        b.end(h);
        return out;
    }

    /** The TObject that the last TObjString read is, for the list holding it. */
    private RObject lastText;

    private String readTObjString(RBuffer b) {
        final RBuffer.Header h = b.header();
        lastText = readTObject(b);
        final String s = b.tstring();
        b.end(h);
        return s;
    }

    /** TObject::kHasUUID: the reference carries a TUUID string rather than a process id. */
    static final long HAS_UUID = 1L << 7;
    /** TClonesArray::kBypassStreamer: the objects were written member by member. */
    static final long BYPASS_STREAMER = 1L << 12;

    /**
     * TClonesArray::Streamer: TObject, name, "Class;version", the count and the
     * lower bound, then the objects -- member by member (ReadClones, when the
     * kBypassStreamer bit travels in the TObject bits) or one by one, each
     * behind a byte saying whether the slot is filled.
     */
    private List<Object> readTClonesArray(RBuffer b) {
        final RBuffer.Header h = b.header();
        final RList out = new RList();
        out.className = "TClonesArray";
        long bits = 0;
        if (h.version() > 2) {
            bits = readTObject(b).number("fBits");
            out.bits = bits;
        }
        if (h.version() > 1) out.name = b.tstring();
        String cls = b.tstring();
        out.of = cls;
        int classVersion = 0;
        final int semi = cls.indexOf(';');
        if (semi >= 0) {
            try {
                classVersion = Integer.parseInt(cls.substring(semi + 1).strip());
            } catch (NumberFormatException noVersion) {
                classVersion = 0;
            }
            cls = cls.substring(0, semi);
        }
        int n = b.i32();
        if (n < 0) n = -n;
        b.i32();                                              // fLowerBound
        final boolean memberWise = h.version() == 3 ? (bits & (1L << 14)) != 0 : (bits & BYPASS_STREAMER) != 0;
        if (memberWise) {
            Streamers.Info info = streamers.find(cls, classVersion);
            if (info == null) throw new IllegalStateException("no description of " + cls + " in the file");
            final List<RObject> objects = new ArrayList<>(n);
            for (int i = 0; i < n; i++) objects.add(new RObject(cls, classVersion));
            readMemberWise(b, info, objects);
            out.addAll(objects);
        } else {
            for (int i = 0; i < n; i++) {
                final int filled = b.u8();
                out.add(filled != 0 ? readClass(b, cls) : null);
            }
        }
        b.end(h);
        return out;
    }

    /**
     * TMatrixTSym::Streamer, which ROOT writes by hand: the TMatrixTBase
     * members by that class's description (at the version of the symmetric
     * matrix), then only the upper triangle, row by row, without counts and
     * outside what the header counts. The lower triangle is filled back by
     * symmetry, as ROOT does on reading.
     */
    private RObject readTMatrixTSym(RBuffer b, String className) {
        final RBuffer.Header h = b.header();
        final boolean single = className.contains("float") || className.equals("TMatrixFSym");
        final String baseName = single ? "TMatrixTBase<float>" : "TMatrixTBase<double>";
        final RObject o = new RObject(className, h.version());
        final Streamers.Info base = streamers.find(baseName, h.version());
        if (base == null) {
            o.members.put("@unread", "no description of " + baseName + " in the file");
            b.end(h);
            return o;
        }
        readMembers(b, base, o);
        if (h.counted() && b.position() != h.end()) {
            o.members.put("@unread", explained(className + " v" + h.version(), b.position() - h.start(), h.end() - h.start()));
            b.end(h);
            return o;
        }
        final int rows = o.integer("fNrows");
        final int cols = o.integer("fNcols");
        final double[] all = new double[Math.max(0, rows * cols)];
        for (int i = 0; i < rows; i++) {
            for (int j = i; j < cols; j++) {
                all[i * cols + j] = single ? b.f32() : b.f64();
            }
        }
        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < i; j++) {
                all[i * cols + j] = all[j * rows + i];
            }
        }
        if (single) {
            final float[] f = new float[all.length];
            for (int i = 0; i < f.length; i++) f[i] = (float) all[i];
            o.members.put("fElements", f);
        } else {
            o.members.put("fElements", all);
        }
        return o;
    }

    /** TRefArray::Streamer: TObject, name, count, lower bound, the process id, then the unique ids. */
    private RObject readTRefArray(RBuffer b) {
        final RBuffer.Header h = b.header();
        final RObject o = new RObject("TRefArray", h.version());
        o.members.putAll(readTObject(b).members);
        o.members.put("fName", b.tstring());
        final int n = Math.max(0, b.i32());
        o.members.put("fLowerBound", b.i32());
        o.members.put("pid", b.u16());
        final long[] uids = new long[n];
        for (int i = 0; i < n; i++) uids[i] = b.u32();
        o.members.put("fUIDs", uids);
        b.end(h);
        return o;
    }

    /**
     * TExMap::Streamer: numbers filed under numbers. How many there are, then the hash, the key and the value of each one;
     * version 3 has the size of the table in front of them, and the place in the table in front of each.
     */
    private RObject readTExMap(RBuffer b) {
        final RBuffer.Header h = b.header();
        final RObject o = new RObject("TExMap", h.version());
        o.members.putAll(readTObject(b).members);
        final boolean placed = h.version() > 2;
        if (placed) o.members.put("fSize", b.i32());
        final int n = b.i32();
        o.members.put("fTally", n);
        final long needed = (long) n * (placed ? 28 : 24);
        final long there = h.counted() ? h.end() - b.position() : Math.min(needed, b.remaining());
        if (n < 0 || needed != there) {
            o.members.put("@unread", "TExMap v" + h.version() + " has " + there + " bytes for its " + n + " numbers, not " + needed);
            b.end(h);
            return o;
        }
        final int[] slots = new int[placed ? n : 0];
        final long[] hashes = new long[n];
        final long[] keys = new long[n];
        final long[] values = new long[n];
        for (int i = 0; i < n; i++) {
            if (placed) slots[i] = b.i32();
            hashes[i] = b.i64();
            keys[i] = b.i64();
            values[i] = b.i64();
        }
        if (placed) o.members.put("slots", slots);
        o.members.put("hashes", hashes);
        o.members.put("keys", keys);
        o.members.put("values", values);
        b.end(h);
        return o;
    }

    /** TRef::Streamer: TObject, then the TUUID string or the process id it refers through. */
    private RObject readTRef(RBuffer b) {
        final RObject o = new RObject("TRef", 1);
        final RObject base = readTObject(b);
        o.members.putAll(base.members);
        if ((base.number("fBits") & HAS_UUID) != 0) {
            o.members.put("uuid", b.tstring());
        } else {
            o.members.put("pid", b.u16());
        }
        return o;
    }

    /** TArrayX: its length, then its values (no header). */
    private Object readTArray(RBuffer b, String className) {
        final int n = b.i32();
        return switch (className) {
            case "TArrayC" -> readBasicArray(b, Streamers.K_CHAR, n, "");
            case "TArrayS" -> readBasicArray(b, Streamers.K_SHORT, n, "");
            case "TArrayI" -> readBasicArray(b, Streamers.K_INT, n, "");
            case "TArrayL", "TArrayL64" -> readBasicArray(b, Streamers.K_LONG64, n, "");
            case "TArrayF" -> readBasicArray(b, Streamers.K_FLOAT, n, "");
            default -> readBasicArray(b, Streamers.K_DOUBLE, n, "");
        };
    }

    /**
     * TBasket::Streamer: the TKey it is, its fields, its entry offsets, and,
     * for a basket kept inside its branch (written with the tree rather than
     * on its own), its whole buffer.
     */
    private RObject readTBasket(RBuffer b) {
        final RObject o = new RObject("TBasket", 0);
        o.members.put("fNbytes", b.i32());
        final int keyVersion = b.i16();
        o.members.put("fKeyVersion", keyVersion);
        o.members.put("fObjlen", b.i32());
        o.members.put("fDatime", b.u32());
        final int keylen = b.i16();
        o.members.put("fKeylen", keylen);
        o.members.put("fCycle", b.i16());
        if (keyVersion > 1000) {
            o.members.put("fSeekKey", b.i64());
            o.members.put("fSeekPdir", b.i64());
        } else {
            o.members.put("fSeekKey", b.u32());
            o.members.put("fSeekPdir", b.u32());
        }
        b.tstring();
        o.members.put("fName", b.tstring());
        o.members.put("fTitle", b.tstring());
        final int version = b.u16();
        o.members.put("fBufferSize", b.i32());
        int nevBufSize = b.i32();
        if (nevBufSize < 0) {
            nevBufSize = -nevBufSize;
            o.members.put("fIOBits", b.u8());
        }
        o.members.put("fNevBufSize", nevBufSize);
        final int nevBuf = b.i32();
        o.members.put("fNevBuf", nevBuf);
        final int last = b.i32();
        o.members.put("fLast", last);
        int flag = b.u8();
        // the places of the entries may be left out, to be made again from how many elements they have
        final boolean made = flag >= 80;
        if (made) {
            flag -= 80;
            o.members.put("placesLeftOut", true);
        }
        int[] offsets = null;
        if (!made && flag != 0 && flag % 10 != 2) {
            if (nevBuf > 0) {
                final int n = b.i32();
                offsets = (int[]) readBasicArray(b, Streamers.K_INT, n, "");
                if (flag > 20 && flag < 40) for (int i = 0; i < offsets.length; i++) offsets[i] &= ~0xFF000000;
            }
            if (flag > 40) {
                final int n = b.i32();
                readBasicArray(b, Streamers.K_INT, n, "");
            }
        }
        if (flag == 1 || flag > 10) {
            final byte[] buffer = version > 1 ? b.bytes(last) : b.bytes(b.i32());
            final int border = Math.max(0, last - keylen);
            final byte[] data = new byte[border];
            System.arraycopy(buffer, Math.min(keylen, buffer.length), data, 0, Math.min(border, Math.max(0, buffer.length - keylen)));
            o.members.put("header", java.util.Arrays.copyOf(buffer, Math.min(keylen, buffer.length)));
            o.members.put("data", data);
            if (offsets != null) {
                final int[] rel = new int[nevBuf + 1];
                for (int i = 0; i < nevBuf && i < offsets.length; i++) rel[i] = offsets[i] - keylen;
                rel[nevBuf] = border;
                o.members.put("offsets", rel);
            }
        }
        return o;
    }

    /* ---- the class descriptions themselves ------------------------------------------------ */

    private Streamers.Info readStreamerInfo(RBuffer b) {
        final RBuffer.Header h = b.header();
        final RObject named = readTNamed(b);
        final long checksum = b.u32();
        final int classVersion = b.i32();
        final Object elements = readObjectAny(b);
        b.end(h);
        final List<Streamers.Element> list = new ArrayList<>();
        if (elements instanceof List<?> l) {
            for (Object e : l) if (e instanceof Streamers.Element el) list.add(el);
        }
        // what writing it back takes: the versions, the bits, the elements' array
        final RObject raw = new RObject("TStreamerInfo", h.version());
        raw.members.put("fUniqueID", named.get("fUniqueID"));
        raw.members.put("fBits", named.get("fBits"));
        raw.members.put("namedVersion", named.version);
        if (elements instanceof RList r) {
            raw.members.put("elementsBits", r.bits);
            raw.members.put("elementsName", r.name);
        }
        return new Streamers.Info(named.string("fName"), named.string("fTitle"), checksum, classVersion, list, raw);
    }

    private Streamers.Element readStreamerElement(RBuffer b, String kind) {
        final RBuffer.Header outer = b.header();
        Streamers.Element base;
        if (kind.equals("TStreamerSTLstring")) {
            base = readStreamerElement(b, "TStreamerSTL");
            b.end(outer);
            final RObject raw = base.raw();
            raw.members.put("stlVersion", raw.version);
            final RObject sraw = new RObject(kind, outer.version());
            sraw.members.putAll(raw.members);
            return new Streamers.Element(kind, base.name(), base.title(), base.type(), base.size(), base.arrayLength(),
                base.arrayDim(), base.maxIndex(), base.typeName(), 0, "", "", base.stlType(), base.ctype(), sraw);
        }
        // TStreamerElement itself, with its own header
        final RBuffer.Header h = b.header();
        final RObject named = readTNamed(b);
        final RObject raw = new RObject(kind, outer.version());
        raw.members.put("elementVersion", h.version());
        raw.members.put("namedVersion", named.version);
        raw.members.put("fUniqueID", named.get("fUniqueID"));
        raw.members.put("fBits", named.get("fBits"));
        int type = b.i32();
        raw.members.put("fType", type);
        final int size = b.i32();
        final int arrayLength = b.i32();
        final int arrayDim = b.i32();
        int[] maxIndex;
        if (h.version() == 1) {
            final int n = b.i32();
            maxIndex = (int[]) readBasicArray(b, Streamers.K_INT, n, "");
        } else {
            maxIndex = (int[]) readBasicArray(b, Streamers.K_INT, 5, "");
        }
        final String typeName = b.tstring();
        if (type == Streamers.K_UCHAR && (typeName.equals("Bool_t") || typeName.equals("bool"))) type = Streamers.K_BOOL;
        b.end(h);
        int baseVersion = 0;
        String countName = "";
        String countClass = "";
        int stlType = 0;
        int ctype = 0;
        switch (kind) {
            case "TStreamerBase":
                if (outer.version() > 2) baseVersion = b.i32();
                break;
            case "TStreamerBasicPointer":
            case "TStreamerLoop":
                raw.members.put("fCountVersion", b.i32());
                countName = b.tstring();
                countClass = b.tstring();
                break;
            case "TStreamerSTL":
                stlType = b.i32();
                ctype = b.i32();
                break;
            default:
                break;
        }
        b.end(outer);
        return new Streamers.Element(kind, named.string("fName"), named.string("fTitle"), type, size, arrayLength,
            arrayDim, maxIndex, typeName, baseVersion, countName, countClass, stlType, ctype, raw);
    }

    /** For messages: a class name as ROOT prints it. */
    static String describe(Object o) {
        if (o == null) return "null";
        if (o instanceof RObject r) return r.className;
        return o.getClass().getSimpleName().toLowerCase(Locale.ROOT);
    }
}
