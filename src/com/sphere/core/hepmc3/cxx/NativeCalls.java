package com.sphere.core.hepmc3.cxx;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;

/**
 * Where Sphere meets native code: the methods of java.lang.foreign that the JDK restricts, because a wrong
 * address or signature given to one can bring the program down. There is no unrestricted way to call a C
 * library, so Sphere calls them here only, once each, and the annotation says it knows: everywhere else in
 * Sphere, javac still warns of such a call.
 */
@SuppressWarnings("restricted")
public final class NativeCalls {

    private NativeCalls() {
    }

    /** The function at an address, called as its descriptor says. */
    public static MethodHandle function(MemorySegment address, FunctionDescriptor type, Linker.Option... options) {
        return Linker.nativeLinker().downcallHandle(address, type, options);
    }

    /** A library by the name the system knows it under. */
    public static SymbolLookup library(String name, Arena arena) {
        return SymbolLookup.libraryLookup(name, arena);
    }

    /** The library of a file. */
    public static SymbolLookup library(Path file, Arena arena) {
        return SymbolLookup.libraryLookup(file, arena);
    }

    /** The bytes at an address C gave, whose number only the caller knows. */
    public static MemorySegment bytes(MemorySegment address, long size) {
        return address.reinterpret(size);
    }
}
