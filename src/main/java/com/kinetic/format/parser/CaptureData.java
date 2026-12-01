package com.kinetic.format.parser;

import com.kinetic.buffer.ArrayBuffer;
import com.kinetic.buffer.UniBuffer;
import com.kinetic.format.vfs.VirtualFileSystem;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public interface CaptureData extends AutoCloseable {
    VirtualFileSystem asVirtualFileSystem();

    @Override
    void close();
}

final class CapturedSourceData implements CaptureData, VirtualFileSystem {
    private final Map<String, DirectoryEntries> directories = new HashMap<>();
    private final Set<String> sourceFiles = new HashSet<>();
    private final Map<String, byte[]> capturedFiles = new HashMap<>();
    private VirtualFileSystem source;
    private State state = State.CAPTURING;

    CapturedSourceData(VirtualFileSystem source) {
        this.source = Objects.requireNonNull(source, "source");
        snapshotDirectory("");
    }

    void freeze() {
        if (state != State.CAPTURING) {
            throw new IllegalStateException("Capture is not active");
        }
        source = null;
        state = State.FROZEN;
    }

    @Override
    public VirtualFileSystem asVirtualFileSystem() {
        checkOpen();
        return this;
    }

    @Override
    public @NotNull String[] listFiles(@Nullable String path) {
        checkOpen();
        var entries = directories.get(directoryPath(path));
        return entries == null ? new String[0] : entries.files.clone();
    }

    @Override
    public @NotNull String[] listDirectories(@Nullable String path) {
        checkOpen();
        var entries = directories.get(directoryPath(path));
        return entries == null ? new String[0] : entries.directories.clone();
    }

    @Override
    public boolean hasFile(String fileName) {
        checkOpen();
        return sourceFiles.contains(portablePath(fileName));
    }

    @Override
    public @Nullable UniBuffer getFile(String fileName) {
        checkOpen();
        var path = portablePath(fileName);
        if (!sourceFiles.contains(path)) {
            return null;
        }

        var captured = capturedFiles.get(path);
        if (captured == null) {
            if (state != State.CAPTURING) {
                throw new IllegalStateException("File was not read during capture: " + path);
            }
            var borrowed = Objects.requireNonNull(source, "source").getFile(path);
            if (borrowed == null) {
                throw new IllegalStateException("Listed file disappeared during capture: " + path);
            }
            var copy = borrowed.nio().duplicate();
            var bytes = new byte[copy.remaining()];
            copy.get(bytes);
            capturedFiles.put(path, bytes);
            captured = bytes;
        }
        return new ReadOnlyArrayBorrow(ArrayBuffer.borrow(captured));
    }

    @Override
    public void close() {
        if (state == State.CLOSED) {
            return;
        }
        state = State.CLOSED;
        source = null;

        capturedFiles.clear();
    }

    private void snapshotDirectory(String path) {
        var sourcePath = path.isEmpty() ? null : path;
        var files = snapshotEntries(source.listFiles(sourcePath), "file", path);
        var childDirectories = snapshotEntries(source.listDirectories(sourcePath), "directory", path);
        var fileNames = new HashSet<>(Arrays.asList(files));
        for (var child : childDirectories) {
            if (fileNames.contains(child)) {
                throw new IllegalArgumentException("File/directory collision: " + join(path, child));
            }
        }
        if (directories.put(path, new DirectoryEntries(files, childDirectories)) != null) {
            throw new IllegalArgumentException("Duplicate directory: " + path);
        }
        for (var file : files) {
            var fullPath = join(path, file);
            if (!sourceFiles.add(fullPath)) {
                throw new IllegalArgumentException("Duplicate file: " + fullPath);
            }
        }
        for (var child : childDirectories) {
            snapshotDirectory(join(path, child));
        }
    }

    private static String[] snapshotEntries(String[] entries, String kind, String parent) {
        var result = Objects.requireNonNull(entries, kind + " entries").clone();
        var unique = new HashSet<String>();
        for (var entry : result) {
            validateSegment(entry);
            if (!unique.add(entry)) {
                throw new IllegalArgumentException("Duplicate " + kind + ": " + join(parent, entry));
            }
        }
        Arrays.sort(result);
        return result;
    }

    private static String directoryPath(@Nullable String path) {
        return path == null || path.isEmpty() ? "" : portablePath(path);
    }

    private static String portablePath(String path) {
        Objects.requireNonNull(path, "path");
        if (path.isEmpty() || path.startsWith("/") || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0
                || isWindowsAbsolute(path)) {
            throw new IllegalArgumentException("Invalid portable path: " + path);
        }
        for (var segment : path.split("/", -1)) {
            validateSegment(segment);
        }
        return path;
    }

    private static void validateSegment(String segment) {
        if (segment == null || segment.isEmpty() || segment.equals(".") || segment.equals("..")
                || segment.indexOf('/') >= 0 || segment.indexOf('\\') >= 0 || segment.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid portable path segment: " + segment);
        }
        validateSurrogates(segment);
    }

    private static void validateSurrogates(String value) {
        for (var index = 0; index < value.length(); index++) {
            var current = value.charAt(index);
            if (Character.isHighSurrogate(current)) {
                if (++index >= value.length() || !Character.isLowSurrogate(value.charAt(index))) {
                    throw new IllegalArgumentException("Portable path contains invalid UTF-16");
                }
            } else if (Character.isLowSurrogate(current)) {
                throw new IllegalArgumentException("Portable path contains invalid UTF-16");
            }
        }
    }

    private static boolean isWindowsAbsolute(String path) {
        return path.length() >= 3 && Character.isLetter(path.charAt(0))
                && path.charAt(1) == ':' && path.charAt(2) == '/';
    }

    private static String join(String parent, String name) {
        return parent.isEmpty() ? name : parent + "/" + name;
    }

    private void checkOpen() {
        if (state == State.CLOSED) {
            throw new IllegalStateException("Capture data has been closed");
        }
    }

    private record DirectoryEntries(String[] files, String[] directories) {
    }

    /** Read-only borrowed heap view that remains recognizable by JNI buffer dispatch. */
    private static final class ReadOnlyArrayBorrow implements com.kinetic.buffer.ArrayBuffer {
        private final com.kinetic.buffer.ArrayBuffer underlying;

        private ReadOnlyArrayBorrow(com.kinetic.buffer.ArrayBuffer underlying) {
            this.underlying = underlying;
        }

        @Override
        public com.kinetic.buffer.ArrayBuffer slice(int offset, int size) {
            return new ReadOnlyArrayBorrow(underlying.slice(offset, size));
        }

        @Override
        public com.kinetic.buffer.ArrayBuffer acquire() {
            return underlying.copy();
        }

        @Override
        public com.kinetic.buffer.ArrayBuffer borrow() {
            return new ReadOnlyArrayBorrow(underlying.borrow());
        }

        @Override
        public com.kinetic.buffer.ArrayBuffer copy() {
            return underlying.copy();
        }

        @Override
        public byte[] array() {
            var bytes = new byte[size()];
            underlying.nio().get(bytes);
            return bytes;
        }

        @Override
        public int arrayOffset() {
            return 0;
        }

        @Override
        public com.kinetic.buffer.BufferType type() {
            return com.kinetic.buffer.BufferType.ARRAY;
        }

        @Override
        public com.kinetic.buffer.NativeBuffer acquireNative() {
            return underlying.acquireNative();
        }

        @Override
        public ByteBuffer nio() {
            return underlying.nio().asReadOnlyBuffer();
        }

        @Override
        public int size() {
            return underlying.size();
        }

        @Override
        public void close() {
        }
    }

    private enum State {
        CAPTURING,
        FROZEN,
        CLOSED
    }
}
