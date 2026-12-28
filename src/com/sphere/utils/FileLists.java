package com.sphere.utils;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** The files that a drag or the clipboard carries: java.awt gives them as an Object, which is a list of files. */
public final class FileLists {

    private FileLists() {
    }

    /** The files of what was given for DataFlavor.javaFileListFlavor. */
    public static List<File> of(Object given) {
        final List<File> files = new ArrayList<>();
        for (Object one : (Collection<?>) given) {
            files.add((File) one);
        }
        return files;
    }
}
