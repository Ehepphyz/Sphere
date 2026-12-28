package com.sphere.core.rootio;

import com.sphere.core.rootio.ObjectReader.Cpp;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Writes objects into a ROOT record the way TBufferFile does, the inverse of
 * {@link ObjectReader}: by the class's TStreamerInfo (WriteClassBuffer), and
 * by hand for the classes ROOT streams with code of its own (TObject, TNamed,
 * TString, TObjString, TObjArray, TList, TClonesArray, TMap, TExMap, TRef,
 * TRefArray, TArray*, symmetric matrices, and a TBasket kept in memory). An
 * object that could not be read whole is not written.
 *
 * <p>A class without ClassDef (the HepMC3 data classes) is a foreign class:
 * WriteVersion writes it as version 0 followed by its checksum. Collections
 * of objects are written member-wise, as ROOT does by default. A std::string,
 * a collection and a counted array of objects have a header in front of them,
 * one for all those that are written one after the other: the elements of an
 * array, and the same member of the objects of a collection.
 */
public final class ObjectWriter {

    /** The version ROOT gives STL collections (TStreamerInfo's, 9, in the files described). */
    public static final int STL_VERSION = com.sphere.Sphere.ROOT_STL_VERSION;

    private final Streamers streamers;
    private final Set<String> foreignPrefixes;
    private final int stlVersion;

    public ObjectWriter(Streamers streamers, Set<String> foreignPrefixes) {
        this(streamers, foreignPrefixes, STL_VERSION);
    }

    /**
     * @param stlVersion the version STL collections are written with: TStreamerInfo's own,
     *                   9 for ROOT 6.20 and 10 for ROOT 6.36, as the descriptions written say
     */
    public ObjectWriter(Streamers streamers, Set<String> foreignPrefixes, int stlVersion) {
        this.streamers = streamers;
        this.foreignPrefixes = foreignPrefixes;
        this.stlVersion = stlVersion;
    }

    /** ROOT's own classes without ClassDef, written as foreign ones (version 0 and checksum). */
    private static final Set<String> ROOT_FOREIGN = Set.of("ROOT::TIOFeatures", "ROOT::Geom::Vertex_t", "TGeoFacet");

    private boolean foreign(Streamers.Info info) {
        if (info.version() > 1) return false;
        final String className = info.name();
        if (ROOT_FOREIGN.contains(className) || className.startsWith("pair<")) return true;
        for (String p : foreignPrefixes) if (className.startsWith(p)) return true;
        return false;
    }

    /** Which class it is that follows: its version, or 0 and its checksum when it has none. */
    private void writeVersion(WBuffer b, Streamers.Info info) {
        if (foreign(info)) {
            b.i16(0);
            b.u32(info.checksum());
        } else {
            b.i16(info.version());
        }
    }

    /* ---- WriteObjectAny ------------------------------------------------------ */

    /** A pointer: 0 for null, the tag of an object already written, or a class tag and the object. */
    public void writeObjectAny(WBuffer b, Object o) {
        if (o == null) {
            b.u32(0);
            return;
        }
        final Long seen = b.objects.get(o);
        if (seen != null) {
            b.u32(seen);
            return;
        }
        final String className = classOf(o);
        final int cntpos = b.reserveCount();
        final long beg = b.displacement() - 4;
        final Long cls = b.classes.get(className);
        if (cls != null) {
            b.u32(cls | RBuffer.CLASS_MASK);
        } else {
            final long at = b.displacement();
            b.u32(RBuffer.NEW_CLASS_TAG);
            b.cstring(className);
            b.classes.put(className, at + RBuffer.MAP_OFFSET);
        }
        b.objects.put(o, beg + RBuffer.MAP_OFFSET);
        writeClass(b, className, o);
        b.setCount(cntpos);
    }

    private static String classOf(Object o) {
        if (o instanceof RObject r) return r.className;
        if (o instanceof Collection c) return c.className();
        if (o instanceof RList r) return r.className;
        if (o instanceof Streamers.Info) return "TStreamerInfo";
        if (o instanceof Streamers.Element e) return e.kind();
        if (o instanceof String || o instanceof ObjString) return "TObjString";
        if (o instanceof double[]) return "TArrayD";
        if (o instanceof float[]) return "TArrayF";
        if (o instanceof int[]) return "TArrayI";
        if (o instanceof long[]) return "TArrayL64";
        if (o instanceof short[]) return "TArrayS";
        if (o instanceof byte[]) return "TArrayC";
        throw new IllegalArgumentException("no class for " + o.getClass().getSimpleName());
    }

    /** A TObjArray or TList written through a pointer. */
    public record Collection(String className, List<Object> items) {
    }

    /* ---- one object ------------------------------------------------------------ */

    public void writeClass(WBuffer b, String className, Object o) {
        if (o instanceof RObject r && r.has("@unread")) {
            throw new IllegalArgumentException("an object that could not be read is not written: " + r.get("@unread"));
        }
        switch (className) {
            case "TObject" -> writeTObject(b, (RObject) o);
            case "TString" -> b.tstring(String.valueOf(o));
            case "TNamed" -> writeTNamed(b, (RObject) o);
            case "TObjArray" -> writeTObjArray(b, o instanceof Collection c ? c.items() : (List<?>) o);
            case "TList", "THashList" -> writeTList(b, o instanceof Collection c ? c.items() : (List<?>) o);
            case "TClonesArray" -> writeTClonesArray(b, o == null ? new RList() : (List<?>) o);
            case "TMap" -> writeTMap(b, o == null ? new RList() : (List<?>) o);
            case "TExMap" -> writeTExMap(b, needed(className, o));
            case "TRef" -> writeTRef(b, needed(className, o));
            case "TRefArray" -> writeTRefArray(b, needed(className, o));
            case "TArrayC", "TArrayS", "TArrayI", "TArrayL", "TArrayL64", "TArrayF", "TArrayD" -> writeTArray(b, className, o);
            case "TBasket" -> writeTBasket(b, (RObject) o);
            case "TDatime" -> b.u32(o == null ? 0 : ((Number) o).longValue());
            case "TMatrixTSym<float>", "TMatrixTSym<double>", "TMatrixFSym", "TMatrixDSym" -> writeTMatrixTSym(b, className, needed(className, o));
            case "TObjString" -> {
                if (o instanceof ObjString os) writeTObjString(b, os.value(), os.bits(), os.id());
                else writeTObjString(b, String.valueOf(o), RList.BITS, 0);
            }
            case "TStreamerInfo" -> writeStreamerInfo(b, (Streamers.Info) o);
            case "TStreamerBase", "TStreamerBasicType", "TStreamerBasicPointer", "TStreamerLoop", "TStreamerObject",
                 "TStreamerObjectPointer", "TStreamerObjectAny", "TStreamerObjectAnyPointer", "TStreamerString",
                 "TStreamerSTL", "TStreamerSTLstring" -> writeStreamerElement(b, (Streamers.Element) o);
            case "string", "std::string" -> {
                final int cntpos = b.reserveCount();
                b.i16(stlVersion);
                b.tstring(o == null ? "" : o.toString());
                b.setCount(cntpos);
            }
            default -> {
                final Cpp.Sort sort = Cpp.of(className).sort();
                if (!(o instanceof RObject) && (sort == Cpp.Sort.SEQUENCE || sort == Cpp.Sort.MAP)) {
                    writeSTL(b, className, 0, o);
                } else {
                    final RObject r = needed(className, o);
                    writeByStreamer(b, className, r, streamers.find(className, r.version));
                }
            }
        }
    }

    /** An object that has to be there for a class to be written. */
    private static RObject needed(String className, Object o) {
        if (o instanceof RObject r) return r;
        throw new IllegalArgumentException("an object of class " + className + " is needed, not "
            + (o == null ? "nothing" : "a " + o.getClass().getSimpleName()));
    }

    private void writeByStreamer(WBuffer b, String className, RObject o, Streamers.Info info) {
        if (info == null) throw new IllegalStateException("no description of " + className + " to write it with");
        final int cntpos = b.reserveCount();
        writeVersion(b, info);
        writeMembers(b, info, o);
        b.setCount(cntpos);
    }

    public void writeMembers(WBuffer b, Streamers.Info info, RObject o) {
        for (Streamers.Element e : info.elements()) writeElement(b, e, e.isBase() ? o : o.get(e.name()), o);
    }

    /** What an object has from a class it is based on, whole: behind a header of its own, as that class writes it. */
    private void writeBase(WBuffer b, Streamers.Element e, RObject o) {
        switch (e.name()) {
            case "TObject" -> writeTObject(b, o);
            case "TNamed" -> writeTNamed(b, o);
            case "TArrayC", "TArrayS", "TArrayI", "TArrayL", "TArrayL64", "TArrayF", "TArrayD" -> writeTArray(b, e.name(), o.get("fArray"));
            default -> writeByStreamer(b, e.name(), o, streamers.find(e.name(), e.baseVersion(), e.baseChecksum()));
        }
    }

    /** One member of an object, which says how many elements it has when it is an array of a size told by another one. */
    public void writeElement(WBuffer b, Streamers.Element e, Object value, RObject owner) {
        if (e.isBase()) writeBase(b, e, owner);
        else if (!ObjectReader.fronted(e)) member(b, e, value, owner, null);
        else writeElements(b, e, Collections.singletonList(value), Collections.singletonList(owner));
    }

    /**
     * The same member of several objects, one value after the other: the way ROOT writes the objects of a collection,
     * whether all their members are in one record or each of them has a branch.
     *
     * @param values one for each object
     * @param owners the objects, which say how long their arrays are; null when no size is told by another member
     */
    public void writeElements(WBuffer b, Streamers.Element e, List<?> values, List<RObject> owners) {
        final Streamers.Info apart = e.isSTL() && !ObjectReader.isText(e) ? apart(Cpp.of(e.typeName()), e.ctype(), values) : null;
        final int front = ObjectReader.fronted(e) ? front(b, apart) : -1;
        for (int i = 0; i < values.size(); i++) member(b, e, values.get(i), owners == null ? null : owners.get(i), apart);
        if (front >= 0) b.setCount(front);
    }

    /** The member of one object, behind what stands in front of it: one value, or those of an array. */
    private void member(WBuffer b, Streamers.Element e, Object value, RObject owner, Streamers.Info apart) {
        final int t = e.type();
        if (t > 0 && t < Streamers.K_OFFSET_P && t % Streamers.K_OFFSET_L != Streamers.K_CHARSTAR && !e.isSTL()) {
            if (t < Streamers.K_OFFSET_L) writeBasic(b, t, value, e.title());
            else writeBasicArray(b, t - Streamers.K_OFFSET_L, value, Math.max(0, e.arrayLength()), e.title());
            return;
        }
        if (e.arrayDim() <= 0 && e.arrayLength() <= 1) {
            one(b, e, value, owner, apart);
            return;
        }
        for (int i = 0; i < e.arrayLength(); i++) one(b, e, value instanceof List<?> l && i < l.size() ? l.get(i) : null, owner, apart);
    }

    private void one(WBuffer b, Streamers.Element e, Object value, RObject owner, Streamers.Info apart) {
        if (ObjectReader.isText(e)) {
            b.tstring(value == null ? "" : value.toString());
            return;
        }
        if (e.isSTL()) {
            collection(b, Cpp.of(e.typeName()), e.ctype(), value, apart);
            return;
        }
        final int t = ObjectReader.bare(e.type());
        if (t > Streamers.K_OFFSET_P && t < Streamers.K_OBJECT) {
            // an empty array is what ObjectReader makes of a null pointer (flag 0)
            final int count = length(value) == 0 ? 0 : size(e, owner);
            b.i8(count > 0 ? 1 : 0);
            writeBasicArray(b, t - Streamers.K_OFFSET_P, value, count, e.title());
            return;
        }
        switch (t) {
            case Streamers.K_CHARSTAR -> {
                final byte[] text = value == null ? new byte[0] : value.toString().getBytes(StandardCharsets.UTF_8);
                b.i32(text.length);
                b.bytes(text);
            }
            case Streamers.K_OBJECT, Streamers.K_ANY -> writeClass(b, stripPointer(e.typeName()), value);
            // A pointer commented //-> is never null: TBufferFile::WriteFastArray (isPreAlloc)
            // streams the object itself, with no class tag in front, as ObjectReader reads it.
            case Streamers.K_OBJECTP, Streamers.K_ANYP -> {
                final String cls = stripPointer(e.typeName());
                writeClass(b, cls, value == null && isCollection(cls) ? new RList() : value);
            }
            case Streamers.K_OBJECTPP, Streamers.K_ANYPP -> writeObjectAny(b, value);
            case Streamers.K_STREAMLOOP -> {
                // Class *fArray; //[fN]: the objects one after the other, or each behind a tag for Class **
                final int n = size(e, owner);
                final boolean pointers = e.typeName().strip().endsWith("**");
                final List<?> of = value instanceof List<?> l ? l : List.of();
                if (of.size() < n && !pointers) {
                    throw new IllegalArgumentException(e.name() + " has " + of.size() + " objects, not the " + n + " that " + e.countName() + " says");
                }
                for (int i = 0; i < n; i++) {
                    if (pointers) writeObjectAny(b, i < of.size() ? of.get(i) : null);
                    else writeClass(b, stripPointer(e.typeName()), of.get(i));
                }
            }
            case Streamers.K_TSTRING -> b.tstring(value == null ? "" : value.toString());
            case Streamers.K_TOBJECT -> writeTObject(b, (RObject) value);
            case Streamers.K_TNAMED -> writeTNamed(b, (RObject) value);
            default -> throw new IllegalStateException("member " + e.name() + " of type " + e.type() + " is not written by this writer");
        }
    }

    /** How many elements an array has whose size is another member of the same object. */
    private static int size(Streamers.Element e, RObject owner) {
        if (owner == null || !owner.has(e.countName())) {
            throw new IllegalArgumentException("the size of " + e.name() + ", " + e.countName() + ", is not known");
        }
        return Math.max(0, owner.integer(e.countName()));
    }

    private static String stripPointer(String typeName) {
        String s = typeName.strip();
        while (s.endsWith("*")) s = s.substring(0, s.length() - 1).strip();
        return s;
    }

    /** The collections an empty list stands for, when a //-> pointer has nothing set. */
    private static boolean isCollection(String className) {
        return className.equals("TObjArray") || className.equals("TList") || className.equals("THashList");
    }

    /* ---- numbers ------------------------------------------------------------------ */

    /** A value of a basic type; Double32 and Float16 with as many bits as their title's range says. */
    public void writeBasic(WBuffer b, int type, Object v, String title) {
        final Number n = v instanceof Number num ? num : v instanceof Boolean bo ? (bo ? 1 : 0) : 0;
        switch (type) {
            case Streamers.K_CHAR, Streamers.K_LEGACYCHAR, Streamers.K_UCHAR -> b.i8(n.intValue());
            case Streamers.K_SHORT, Streamers.K_USHORT -> b.i16(n.intValue());
            case Streamers.K_INT, Streamers.K_COUNTER, Streamers.K_UINT -> b.i32((int) n.longValue());
            case Streamers.K_BITS -> b.u32(bits(n.longValue()));
            case Streamers.K_LONG, Streamers.K_LONG64, Streamers.K_ULONG, Streamers.K_ULONG64 -> b.i64(n.longValue());
            case Streamers.K_FLOAT -> b.f32(n.floatValue());
            case Streamers.K_DOUBLE32 -> writeDouble32(b, n.doubleValue(), title, false);
            case Streamers.K_FLOAT16 -> writeDouble32(b, n.floatValue(), title, true);
            case Streamers.K_DOUBLE -> b.f64(n.doubleValue());
            case Streamers.K_BOOL -> b.bool(n.intValue() != 0);
            default -> throw new IllegalStateException("basic type " + type + " is not written by this writer");
        }
    }

    /** n values of an array (any primitive array), as the basic type says. */
    public void writeBasicArray(WBuffer b, int type, Object array, int n, String title) {
        for (int i = 0; i < n; i++) writeBasic(b, type, element(array, i), title);
    }

    /**
     * Double32_t and Float16_t, as TBufferFile::WriteDouble32 and WriteFloat16 write them, which is what
     * {@link ObjectReader} reads: the place in the range as a whole number, a float of fewer bits, or a float.
     */
    private static void writeDouble32(WBuffer b, double v, String title, boolean float16) {
        final double[] range = ObjectReader.double32Range(title);
        if (range[0] != 0) {
            final double x = Math.min(Math.max(v, range[1]), range[2]);
            b.u32((long) (0.5 + range[0] * (x - range[1])));
            return;
        }
        final int nbits = range[1] == 0 && float16 ? 12 : (int) range[1];
        if (nbits == 0) {
            b.f32((float) v);
            return;
        }
        final int bits = Float.floatToRawIntBits((float) v);
        b.i8(bits << 1 >>> 24);
        int mantissa = ((1 << nbits + 1) - 1 & bits >>> 23 - nbits - 1) + 1 >>> 1;
        if ((mantissa & 1 << nbits) != 0) mantissa = (1 << nbits) - 1;
        b.i16((float) v < 0 ? mantissa | 1 << nbits + 1 : mantissa);
    }

    /** The bits of an object: the one that says others refer to it announces a number, which is not kept here. */
    private static long bits(long bits) {
        return bits & ~ObjectReader.IS_REFERENCED;
    }

    private static Object element(Object array, int i) {
        if (array instanceof int[] a) return i < a.length ? a[i] : 0;
        if (array instanceof long[] a) return i < a.length ? a[i] : 0L;
        if (array instanceof double[] a) return i < a.length ? a[i] : 0.0;
        if (array instanceof float[] a) return i < a.length ? a[i] : 0f;
        if (array instanceof short[] a) return i < a.length ? a[i] : (short) 0;
        if (array instanceof byte[] a) return i < a.length ? a[i] : (byte) 0;
        if (array instanceof boolean[] a) return i < a.length && a[i];
        if (array instanceof List<?> l) return i < l.size() ? l.get(i) : 0;
        return 0;
    }

    private static int length(Object array) {
        if (array instanceof int[] a) return a.length;
        if (array instanceof long[] a) return a.length;
        if (array instanceof double[] a) return a.length;
        if (array instanceof float[] a) return a.length;
        if (array instanceof short[] a) return a.length;
        if (array instanceof byte[] a) return a.length;
        if (array instanceof boolean[] a) return a.length;
        if (array instanceof List<?> l) return l.size();
        return 0;
    }

    /* ---- STL ---------------------------------------------------------------------------- */

    /**
     * An STL collection behind its header, as ROOT writes it: numbers and strings one by one, objects (a List of RObject)
     * and what a map holds (a List of two-element Lists, key and value) a member at a time, collections of collections (a
     * List of any of these) each with its size. These are the values that ObjectReader gives.
     */
    public void writeSTL(WBuffer b, String typeName, int ctype, Object value) {
        final Cpp type = Cpp.of(typeName);
        if (type.sort() == Cpp.Sort.TEXT) {
            writeClass(b, "string", value);
            return;
        }
        final Streamers.Info apart = apart(type, ctype, Collections.singletonList(value));
        final int front = front(b, apart);
        collection(b, type, ctype, value, apart);
        b.setCount(front);
    }

    /** What stands in front of collections, strings and arrays of objects: a version, and the class of objects whose members come one at a time. */
    private int front(WBuffer b, Streamers.Info apart) {
        final int cntpos = b.reserveCount();
        b.i16(apart == null ? stlVersion : stlVersion | RBuffer.STREAMED_MEMBER_WISE);
        if (apart != null) writeVersion(b, apart);
        return cntpos;
    }

    /**
     * The description of the objects of collections, whose members ROOT writes one at a time: of the version they are. What a
     * map holds are pairs, of a class that ROOT generates. Null for what has no members, which are enumerations too: of
     * these the file knows no more than the number that they are.
     */
    private Streamers.Info apart(Cpp type, int ctype, List<?> collections) {
        final Cpp t = type.sort() == Cpp.Sort.POINTER ? type.first() : type;
        final String of = t.sort() == Cpp.Sort.MAP ? t.pair() : t.sort() == Cpp.Sort.SEQUENCE && t.first().sort() == Cpp.Sort.OBJECT ? t.first().name() : null;
        // a class that writes itself does it one object at a time
        if (of == null || ObjectReader.BY_HAND.contains(of)) return null;
        final Streamers.Info info = streamers.find(of, version(collections));
        final Streamers.Info apart = info != null ? info : ObjectReader.pair(of);
        if (apart == null && !numbers(ctype)) throw new IllegalStateException("no description of " + of + " to write it with");
        return apart;
    }

    /** Whether the type given beside a collection's name is that of numbers. */
    private static boolean numbers(int ctype) {
        return ctype > 0 && ctype < Streamers.K_OFFSET_L && ctype != Streamers.K_CHARSTAR;
    }

    /** The version of the first object there is in collections, or in arrays of them; -1 when there is none. */
    private static int version(List<?> collections) {
        for (Object c : collections) {
            if (c instanceof RObject r) return r.version > 0 ? r.version : -1;
            final int v = c instanceof List<?> l ? version(l) : -1;
            if (v > 0) return v;
        }
        return -1;
    }

    /**
     * One collection behind its header: how many elements it has, and those.
     *
     * @param apart the description of its objects when their members come one at a time
     */
    private void collection(WBuffer b, Cpp type, int ctype, Object value, Streamers.Info apart) {
        // a pointer to a collection is written as what it points to
        final Cpp t = type.sort() == Cpp.Sort.POINTER ? type.first() : type;
        final int n = length(value);
        b.i32(n);
        if (n == 0) return;
        if (t.sort() == Cpp.Sort.MAP) {
            final List<Object> keys = new ArrayList<>(n);
            final List<Object> values = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                if (!(element(value, i) instanceof List<?> pair) || pair.size() != 2) {
                    throw new IllegalArgumentException("a " + t.name() + " is written from Lists of a key and a value");
                }
                keys.add(pair.get(0));
                values.add(pair.get(1));
            }
            if (apart != null) {
                writeElements(b, apart.elements().get(0), keys, null);
                writeElements(b, apart.elements().get(1), values, null);
            } else {
                for (int i = 0; i < n; i++) {
                    values(b, t.first(), 0, keys.subList(i, i + 1), 1);
                    values(b, t.second(), 0, values.subList(i, i + 1), 1);
                }
            }
        } else if (apart != null) {
            final List<RObject> objects = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                final RObject o = (RObject) element(value, i);
                if (o.version != apart.version() && !foreign(apart)) {
                    throw new IllegalArgumentException("a collection of objects of versions " + apart.version() + " and " + o.version + " of " + apart.name());
                }
                objects.add(o);
            }
            writeMemberWise(b, apart, objects);
        } else if (t.sort() == Cpp.Sort.SEQUENCE) {
            values(b, t.first(), ctype, value, n);
        } else if (numbers(ctype)) {
            // a name given to a collection, of which nothing is known but that it holds numbers
            writeBasicArray(b, ctype, value, n, "");
        } else {
            throw new IllegalStateException("collections of type " + t.name() + " are not written by this writer");
        }
    }

    /** n values of a type, one after the other as a collection holds them. */
    private void values(WBuffer b, Cpp type, int ctype, Object value, int n) {
        final int basic = type.number() == 0 && type.sort() == Cpp.Sort.OBJECT && numbers(ctype) && !streamers.knows(type.name())
            ? ctype : type.number();
        if (basic != 0) {
            writeBasicArray(b, basic, value, n, "");
            return;
        }
        if (type.sort() == Cpp.Sort.POINTER && type.first().sort() == Cpp.Sort.NUMBER) {
            throw new IllegalStateException("collections of " + type.name() + " are not written by this writer");
        }
        for (int i = 0; i < n; i++) {
            final Object v = element(value, i);
            switch (type.sort()) {
                case TEXT -> b.tstring(v == null ? "" : v.toString());
                case SEQUENCE, MAP -> collection(b, type, 0, v, null);
                case POINTER -> writeObjectAny(b, v);
                default -> writeClass(b, type.name(), v);
            }
        }
    }

    /** The first two arguments of a template, "map<string,double>" giving {string, double}. */
    static String[] templateArguments(String typeName) {
        final String s = typeName.substring(typeName.indexOf('<') + 1, typeName.lastIndexOf('>'));
        final List<String> args = new ArrayList<>();
        int depth = 0;
        int from = 0;
        for (int i = 0; i < s.length(); i++) {
            final char c = s.charAt(i);
            if (c == '<') depth++;
            else if (c == '>') depth--;
            else if (c == ',' && depth == 0) {
                args.add(s.substring(from, i).strip());
                from = i + 1;
            }
        }
        args.add(s.substring(from).strip());
        return new String[] {args.get(0), args.size() > 1 ? args.get(1) : ""};
    }

    /**
     * TClass::GetCheckSum of the pair&lt;K,V&gt; a map holds: the class name (with a
     * blank between two closing brackets, as ROOT writes them), then each
     * member's name and type, folded as id = id*3 + character (no bases,
     * which a pair is not allowed to count).
     */
    static long pairChecksum(String key, String value) {
        long id = 0;
        for (String s : new String[] {"pair<" + key + "," + value + (value.endsWith(">") ? " >" : ">"), "first", key, "second", value}) {
            for (int i = 0; i < s.length(); i++) id = (id * 3 + s.charAt(i)) & 0xffffffffL;
        }
        return id;
    }

    /** All the first members of the objects, then all the second ones, ...; what they are based on in the same way, but for what has a Streamer of its own. */
    private void writeMemberWise(WBuffer b, Streamers.Info info, List<RObject> objects) {
        for (Streamers.Element e : info.elements()) {
            if (e.isBase()) {
                final Streamers.Info base = streamers.find(e.name(), e.baseVersion(), e.baseChecksum());
                if (e.name().equals("TNamed") || ObjectReader.BY_HAND.contains(e.name())) {
                    for (RObject o : objects) writeBase(b, e, o);
                } else if (base != null) {
                    writeMemberWise(b, base, objects);
                } else {
                    throw new IllegalStateException("no description of " + e.name() + " to write it with");
                }
                continue;
            }
            final List<Object> values = new ArrayList<>(objects.size());
            for (RObject o : objects) values.add(o.get(e.name()));
            writeElements(b, e, values, objects);
        }
    }

    /* ---- the classes ROOT streams by hand ------------------------------------------- */

    /** TObject: version 1 (no byte count), fUniqueID, fBits without the in-memory bits (as ROOT 6.20 kept them). */
    public void writeTObject(WBuffer b, RObject o) {
        b.i16(1);
        b.u32(o == null ? 0 : o.number("fUniqueID"));
        b.u32(o == null ? 0x03000000L : bits(o.number("fBits")));
    }

    public void writeTNamed(WBuffer b, RObject o) {
        final int cntpos = b.reserveCount();
        b.i16(1);
        writeTObject(b, o);
        b.tstring(o.string("fName"));
        b.tstring(o.string("fTitle"));
        b.setCount(cntpos);
    }

    /** TMatrixTSym::Streamer: what every matrix has, then, outside the bytes that its header counts, the upper half of its elements row by row. */
    private void writeTMatrixTSym(WBuffer b, String className, RObject o) {
        final boolean single = className.contains("float") || className.equals("TMatrixFSym");
        final String baseName = single ? "TMatrixTBase<float>" : "TMatrixTBase<double>";
        final Streamers.Info base = streamers.find(baseName, o.version);
        if (base == null) throw new IllegalStateException("no description of " + baseName + " to write it with");
        final int cntpos = b.reserveCount();
        b.i16(o.version);
        writeMembers(b, base, o);
        b.setCount(cntpos);
        final int n = o.integer("fNrows");
        for (int i = 0; i < n; i++) {
            for (int j = i; j < n; j++) writeBasic(b, single ? Streamers.K_FLOAT : Streamers.K_DOUBLE, element(o.get("fElements"), i * n + j), "");
        }
    }

    /** TObjArray: header, TObject, name, the slots up to the last filled one, the lower bound, the objects. */
    private void writeTObjArray(WBuffer b, List<?> items) {
        final int cntpos = b.reserveCount();
        b.i16(3);
        writeCollectionHeader(b, items);
        int last = items.size() - 1;
        while (last >= 0 && items.get(last) == null) last--;
        b.i32(last + 1);
        b.i32(0);
        for (int i = 0; i <= last; i++) writeItem(b, items, i);
        b.setCount(cntpos);
    }

    /** An item of a list, a TObjString with the bits and the identifier that the list keeps of it. */
    private void writeItem(WBuffer b, List<?> items, int i) {
        final Object o = items.get(i);
        if (o instanceof String s && items instanceof RList r && (r.stringBits.containsKey(i) || r.stringIds.containsKey(i))) {
            writeObjectAny(b, new ObjString(s, r.stringBits.getOrDefault(i, RList.BITS), r.stringIds.getOrDefault(i, 0L)));
        } else {
            writeObjectAny(b, o);
        }
    }

    private void writeTList(WBuffer b, List<?> items) {
        final int cntpos = b.reserveCount();
        b.i16(5);
        writeCollectionHeader(b, items);
        b.i32(items.size());
        for (int i = 0; i < items.size(); i++) {
            writeItem(b, items, i);
            b.i8(0);
        }
        b.setCount(cntpos);
    }

    /**
     * TClonesArray: header, TObject, name, the class of its objects and its version, how many there are, the lower bound,
     * then the objects a member at a time, or one by one when the bits of the array say so.
     */
    private void writeTClonesArray(WBuffer b, List<?> items) {
        final RObject first = (RObject) items.stream().filter(java.util.Objects::nonNull).findFirst().orElse(null);
        final String of = items instanceof RList r && !r.of.isEmpty() ? r.of : first == null ? "" : first.className + ";" + first.version;
        if (of.isEmpty()) throw new IllegalArgumentException("a TClonesArray has to say the class of its objects, and there are none");
        final String className = of.indexOf(';') < 0 ? of : of.substring(0, of.indexOf(';'));
        final boolean apart = !(items instanceof RList r) || (r.bits & ObjectReader.BYPASS_STREAMER) != 0;
        final int cntpos = b.reserveCount();
        b.i16(4);
        writeCollectionHeader(b, items, items instanceof RList r ? r.bits : RList.BITS | ObjectReader.BYPASS_STREAMER);
        b.tstring(of);
        b.i32(items.size());
        b.i32(0);
        if (apart) {
            final List<RObject> objects = new ArrayList<>(items.size());
            for (Object o : items) {
                if (o == null) throw new IllegalArgumentException("a TClonesArray with an empty place has to be written one object at a time");
                objects.add((RObject) o);
            }
            final Streamers.Info info = streamers.find(className, first == null ? -1 : first.version);
            if (info == null) throw new IllegalStateException("no description of " + className + " to write it with");
            writeMemberWise(b, info, objects);
        } else {
            for (Object o : items) {
                b.i8(o == null ? 0 : 1);
                if (o != null) writeClass(b, className, o);
            }
        }
        b.setCount(cntpos);
    }

    /** TMap: header, TObject, name, how many pairs there are, then the key and the value of each. */
    private void writeTMap(WBuffer b, List<?> items) {
        final int cntpos = b.reserveCount();
        b.i16(3);
        writeCollectionHeader(b, items, items instanceof RList r ? r.bits : RList.BITS);
        b.i32(items.size());
        for (Object pair : items) {
            writeObjectAny(b, ((List<?>) pair).get(0));
            writeObjectAny(b, ((List<?>) pair).get(1));
        }
        b.setCount(cntpos);
    }

    /** TExMap: how many numbers it has, then the hash, the key and the value of each; their places too from version 3 on. */
    private void writeTExMap(WBuffer b, RObject o) {
        final int cntpos = b.reserveCount();
        b.i16(o.version);
        writeTObject(b, o);
        final int n = o.integer("fTally");
        final boolean placed = o.version > 2;
        if (placed) b.i32(o.integer("fSize"));
        b.i32(n);
        final int[] slots = placed ? (int[]) o.get("slots") : null;
        final long[] hashes = (long[]) o.get("hashes");
        final long[] keys = (long[]) o.get("keys");
        final long[] values = (long[]) o.get("values");
        for (int i = 0; i < n; i++) {
            if (placed) b.i32(slots[i]);
            b.i64(hashes[i]);
            b.i64(keys[i]);
            b.i64(values[i]);
        }
        b.setCount(cntpos);
    }

    /** TRef: its TObject, whose identifier is that of the object it refers to, then what tells which process gave it. */
    private void writeTRef(WBuffer b, RObject o) {
        writeTObject(b, o);
        if ((o.number("fBits") & ObjectReader.HAS_UUID) != 0) b.tstring(o.string("uuid"));
        else b.i16(o.integer("pid"));
    }

    /** TRefArray: a collection of such identifiers, all given by one process. */
    private void writeTRefArray(WBuffer b, RObject o) {
        final long[] ids = (long[]) o.get("fUIDs");
        final int cntpos = b.reserveCount();
        b.i16(o.version);
        writeTObject(b, o);
        b.tstring(o.string("fName"));
        b.i32(ids.length);
        b.i32(o.integer("fLowerBound"));
        b.i16(o.integer("pid"));
        for (long id : ids) b.u32(id);
        b.setCount(cntpos);
    }

    /** The collection's own TObject and name. */
    private void writeCollectionHeader(WBuffer b, List<?> items) {
        writeCollectionHeader(b, items, items instanceof RList r ? r.bits : RList.BITS);
    }

    private void writeCollectionHeader(WBuffer b, List<?> items, long bits) {
        b.i16(1);
        b.u32(0);
        b.u32(bits(bits));
        b.tstring(items instanceof RList r ? r.name : "");
    }

    private void writeTArray(WBuffer b, String className, Object array) {
        final int n = length(array);
        b.i32(n);
        final int type = switch (className) {
            case "TArrayC" -> Streamers.K_CHAR;
            case "TArrayS" -> Streamers.K_SHORT;
            case "TArrayI" -> Streamers.K_INT;
            case "TArrayL", "TArrayL64" -> Streamers.K_LONG64;
            case "TArrayF" -> Streamers.K_FLOAT;
            default -> Streamers.K_DOUBLE;
        };
        writeBasicArray(b, type, array, n, "");
    }

    /**
     * A basket still in memory, kept inside its branch (TBasket::Streamer with
     * its buffer): the key it would be, its fields, its entry offsets, and its
     * buffer (the key header it starts with, then the data).
     */
    private void writeTBasket(WBuffer b, RObject o) {
        b.i32(o.integer("fNbytes"));
        final int keyVersion = o.integer("fKeyVersion");
        b.i16(keyVersion);
        b.i32(o.integer("fObjlen"));
        b.u32(o.number("fDatime"));
        b.i16(o.integer("fKeylen"));
        b.i16(o.integer("fCycle"));
        if (keyVersion > 1000) {
            b.i64(o.number("fSeekKey"));
            b.i64(o.number("fSeekPdir"));
        } else {
            b.i32((int) o.number("fSeekKey"));
            b.i32((int) o.number("fSeekPdir"));
        }
        b.tstring("TBasket");
        b.tstring(o.string("fName"));
        b.tstring(o.string("fTitle"));
        b.i16(3);
        b.i32(o.integer("fBufferSize"));
        final int io = o.has("fIOBits") ? o.integer("fIOBits") : 0;
        b.i32(io == 0 ? o.integer("fNevBufSize") : -o.integer("fNevBufSize"));
        if (io != 0) b.i8(io);
        final int nevBuf = o.integer("fNevBuf");
        b.i32(nevBuf);
        b.i32(o.integer("fLast"));
        final int[] offsets = places(o, nevBuf);
        final boolean said = offsets != null && nevBuf > 0;
        // 10 for the buffer that follows, 80 when a reader has to make the places again
        b.i8(o.has("placesLeftOut") ? 91 : said ? 11 : 12);
        if (said) {
            b.i32(nevBuf);
            for (int i = 0; i < nevBuf; i++) b.i32(offsets[i]);
        }
        b.bytes((byte[]) o.get("header"));
        b.bytes((byte[]) o.get("data"));
    }

    /** Where the entries of a basket begin, counted from the start of its key: made so, or from what the reader gives. */
    private static int[] places(RObject basket, int entries) {
        final int[] made = (int[]) basket.get("fEntryOffset");
        final int[] read = (int[]) basket.get("offsets");
        if (made != null || read == null) return made;
        final int[] out = new int[entries];
        for (int i = 0; i < entries; i++) out[i] = read[i] + basket.integer("fKeylen");
        return out;
    }

    /* ---- class descriptions -------------------------------------------------------------- */

    private static int raw(RObject raw, String member, int otherwise) {
        return raw != null && raw.has(member) ? raw.integer(member) : otherwise;
    }

    private static long rawBits(RObject raw) {
        return raw != null && raw.has("fBits") ? raw.number("fBits") : RList.BITS;
    }

    /** A TNamed as a base: its header, its TObject, name and title. */
    private void writeNamed(WBuffer b, int version, long uniqueID, long bits, String name, String title) {
        final int cntpos = b.reserveCount();
        b.i16(version);
        b.i16(1);
        b.u32(uniqueID);
        b.u32(bits);
        b.tstring(name);
        b.tstring(title);
        b.setCount(cntpos);
    }

    /** A TObjString with bits and an identifier of its own. */
    private record ObjString(String value, long bits, long id) {
    }

    /** TObjString: its TObject and its string. */
    private void writeTObjString(WBuffer b, String s, long bits, long id) {
        final int cntpos = b.reserveCount();
        b.i16(1);
        b.i16(1);
        b.u32(id);
        b.u32(bits(bits));
        b.tstring(s);
        b.setCount(cntpos);
    }

    /** TStreamerInfo::Streamer: name and title, checksum, class version, the elements in a TObjArray. */
    private void writeStreamerInfo(WBuffer b, Streamers.Info info) {
        final RObject raw = info.raw();
        final int cntpos = b.reserveCount();
        b.i16(raw != null ? raw.version : 9);
        writeNamed(b, raw(raw, "namedVersion", 1), raw != null && raw.has("fUniqueID") ? raw.number("fUniqueID") : 0,
            rawBits(raw), info.name(), info.title());
        b.u32(info.checksum());
        b.i32(info.version());
        final RList elements = new RList();
        elements.bits = raw != null && raw.has("elementsBits") ? raw.number("elementsBits") : 0x02000000L;
        elements.name = raw != null && raw.has("elementsName") ? raw.string("elementsName") : "";
        elements.addAll(info.elements());
        writeObjectAny(b, elements);
        b.setCount(cntpos);
    }

    /**
     * A TStreamerElement of its kind (WriteClassBuffer of each): the element
     * part, then what the kind adds; a collection as kStreamer, the type ROOT
     * writes for it.
     */
    private void writeStreamerElement(WBuffer b, Streamers.Element e) {
        final RObject raw = e.raw();
        final String kind = e.kind();
        final int cntpos = b.reserveCount();
        b.i16(raw != null ? raw.version : defaultVersion(kind));
        if (kind.equals("TStreamerSTLstring")) {
            final int inner = b.reserveCount();
            b.i16(raw(raw, "stlVersion", 3));
            writeElementPart(b, e, raw);
            b.i32(e.stlType());
            b.i32(e.ctype());
            b.setCount(inner);
        } else {
            writeElementPart(b, e, raw);
            switch (kind) {
                case "TStreamerBase" -> {
                    if ((raw != null ? raw.version : 3) > 2) b.i32(e.baseVersion());
                }
                case "TStreamerBasicPointer", "TStreamerLoop" -> {
                    b.i32(raw(raw, "fCountVersion", 0));
                    b.tstring(e.countName());
                    b.tstring(e.countClass());
                }
                case "TStreamerSTL" -> {
                    b.i32(e.stlType());
                    b.i32(e.ctype());
                }
                default -> {
                }
            }
        }
        b.setCount(cntpos);
    }

    private void writeElementPart(WBuffer b, Streamers.Element e, RObject raw) {
        final int cntpos = b.reserveCount();
        final int version = raw(raw, "elementVersion", 4);
        b.i16(version);
        writeNamed(b, raw(raw, "namedVersion", 1), raw != null && raw.has("fUniqueID") ? raw.number("fUniqueID") : 0,
            rawBits(raw), e.name(), e.title());
        final int type = raw != null && raw.has("fType") ? raw.integer("fType")
            : e.kind().equals("TStreamerSTL") || e.kind().equals("TStreamerSTLstring") ? Streamers.K_STREAMER
            : e.type() == Streamers.K_BOOL && e.typeName().equals("bool") ? e.type() : e.type();
        b.i32(type);
        b.i32(e.size());
        b.i32(e.arrayLength());
        b.i32(e.arrayDim());
        final int[] maxIndex = e.maxIndex() == null ? new int[5] : e.maxIndex();
        if (version == 1) {
            b.i32(maxIndex.length);
            for (int v : maxIndex) b.i32(v);
        } else {
            for (int i = 0; i < 5; i++) b.i32(i < maxIndex.length ? maxIndex[i] : 0);
        }
        b.tstring(e.typeName());
        b.setCount(cntpos);
    }

    /** The versions ROOT 6.20 wrote the element classes with. */
    private static int defaultVersion(String kind) {
        return switch (kind) {
            case "TStreamerBase", "TStreamerSTL" -> 3;
            default -> 2;
        };
    }

    /** For callers building objects: an RObject of a class at a version, with its members. */
    public static RObject object(String className, int version, Map<String, Object> members) {
        final RObject o = new RObject(className, version);
        o.members.putAll(members);
        return o;
    }
}
