package com.nexachat.core.media;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Removes location and other metadata boxes from ISO BMFF video containers (MP4/QuickTime)
 * without re-encoding and without moving any byte of the remaining file structure.
 *
 * <p>Camera and gallery apps commonly write GPS coordinates into {@code moov/udta/xyz} or
 * similar boxes. Those boxes are replaced in place by a {@code free} box of exactly the same
 * size with a zeroed payload. File length and every retained box's offset are unchanged, so
 * {@code stco}/{@code co64} chunk offsets and fragmented-MP4 offsets stay valid. That makes the
 * scrub safe to run on the normal fast-path copy and on the fallback copy after a failed
 * transcode, and it can also be applied defensively to transcoder output.
 */
public final class Mp4MetadataScrubber {

    private static final int MAX_DEPTH = 12;
    private static final int COPY_BUFFER_BYTES = 64 * 1024;
    private static final byte[] FREE_TYPE = {'f', 'r', 'e', 'e'};

    /**
     * Metadata containers and leaf boxes that can carry location / device / XMP data.
     * {@code udta} is replaced as a whole because its children (xyz, loci, day, model,
     * meta, ...) are all optional descriptive metadata for a chat video.
     */
    private static final Set<String> STRIP_TYPES = Set.of(
            "udta",
            "meta",
            "ilst",
            "xml ",
            "XMP_",
            "loci",
            "\u00A9xyz",
            "\u00A9loc",
            "uuid");

    /** Known ISO BMFF containers that may hold metadata boxes in their child lists. */
    private static final Set<String> CONTAINER_TYPES = Set.of(
            "moov", "trak", "mdia", "minf", "stbl", "edts", "dinf", "mvex", "moof", "traf",
            "mfra");

    private Mp4MetadataScrubber() {
    }

    /**
     * Replaces metadata boxes in {@code file} with equal-sized zeroed {@code free} boxes.
     *
     * @return {@code true} when at least one metadata box was removed
     * @throws IOException when the box structure is malformed or the rewrite cannot complete
     */
    public static boolean scrubInPlace(@NonNull File file) throws IOException {
        Objects.requireNonNull(file, "file");
        if (!file.isFile()) {
            throw new IOException("MP4 file is missing");
        }
        if (!hasMetadataBoxes(file)) {
            return false;
        }
        File parent = file.getAbsoluteFile().getParentFile();
        if (parent == null || !parent.isDirectory()) {
            throw new IOException("MP4 directory is missing");
        }
        File temp = new File(parent, file.getName() + "." + UUID.randomUUID() + ".scrub");
        boolean moved = false;
        try {
            try (RandomAccessFile input = new RandomAccessFile(file, "r");
                    BufferedOutputStream output = new BufferedOutputStream(
                            new FileOutputStream(temp))) {
                Rewriter rewriter = new Rewriter(input, output);
                rewriter.rewriteRange(0L, input.length(), 0);
            }
            try {
                Files.move(temp.toPath(), file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved && temp.exists() && !temp.delete()) {
                temp.deleteOnExit();
            }
        }
        return true;
    }

    /**
     * Read-only structural scan. Throws on malformed containers instead of assuming they are
     * clean, so callers fail closed rather than upload bytes that could still carry a geotag.
     */
    @VisibleForTesting
    public static boolean hasMetadataBoxes(@NonNull File file) throws IOException {
        Objects.requireNonNull(file, "file");
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            return scanRange(input, 0L, input.length(), 0);
        }
    }

    private static boolean scanRange(RandomAccessFile input, long start, long end, int depth)
            throws IOException {
        long position = start;
        boolean found = false;
        while (end - position >= 8L) {
            Box box = readBox(input, position, end);
            if (STRIP_TYPES.contains(box.type)) {
                found = true;
            } else if (CONTAINER_TYPES.contains(box.type)) {
                if (depth >= MAX_DEPTH) {
                    throw new IOException("MP4 box nesting is too deep");
                }
                found |= scanRange(input, position + box.headerSize, box.end, depth + 1);
            }
            position = box.end;
        }
        return found;
    }

    private static Box readBox(RandomAccessFile input, long position, long limit)
            throws IOException {
        if (limit - position < 8L) {
            throw new IOException("Truncated MP4 box header");
        }
        input.seek(position);
        byte[] header = new byte[16];
        input.readFully(header, 0, 8);
        long size = readU32(header, 0);
        String type = new String(header, 4, 4, StandardCharsets.ISO_8859_1);
        int headerSize = 8;
        if (size == 1L) {
            if (limit - position < 16L) {
                throw new IOException("Truncated MP4 largesize box header");
            }
            input.readFully(header, 8, 8);
            size = readU64(header, 8);
            headerSize = 16;
            if (size < 16L) {
                throw new IOException("Invalid MP4 box size for " + type + ": " + size);
            }
        } else if (size == 0L) {
            size = limit - position;
        } else if (size < 8L) {
            throw new IOException("Invalid MP4 box size for " + type + ": " + size);
        }
        if (size < 0L || size > limit - position) {
            throw new IOException("MP4 box " + type + " overruns its parent");
        }
        return new Box(type, position, position + size, headerSize);
    }

    private static long readU32(byte[] bytes, int offset) {
        return ((long) (bytes[offset] & 0xff) << 24)
                | ((long) (bytes[offset + 1] & 0xff) << 16)
                | ((long) (bytes[offset + 2] & 0xff) << 8)
                | (long) (bytes[offset + 3] & 0xff);
    }

    private static long readU64(byte[] bytes, int offset) {
        long high = readU32(bytes, offset);
        long low = readU32(bytes, offset + 4);
        return (high << 32) | low;
    }

    private record Box(String type, long start, long end, int headerSize) {
        long totalSize() {
            return end - start;
        }
    }

    private static final class Rewriter {
        private final RandomAccessFile input;
        private final BufferedOutputStream output;
        private final byte[] buffer = new byte[COPY_BUFFER_BYTES];

        private Rewriter(RandomAccessFile input, BufferedOutputStream output) {
            this.input = input;
            this.output = output;
        }

        private void rewriteRange(long start, long end, int depth) throws IOException {
            long position = start;
            while (end - position >= 8L) {
                Box box = readBox(input, position, end);
                if (STRIP_TYPES.contains(box.type)) {
                    writeFree(box.totalSize());
                } else if (CONTAINER_TYPES.contains(box.type)) {
                    if (depth >= MAX_DEPTH) {
                        throw new IOException("MP4 box nesting is too deep");
                    }
                    copyRange(position, position + box.headerSize);
                    rewriteRange(position + box.headerSize, box.end, depth + 1);
                } else {
                    copyRange(position, box.end);
                }
                position = box.end;
            }
            if (position < end) {
                copyRange(position, end);
            }
        }

        private void copyRange(long start, long end) throws IOException {
            input.seek(start);
            long remaining = end - start;
            while (remaining > 0L) {
                int chunk = (int) Math.min(buffer.length, remaining);
                input.readFully(buffer, 0, chunk);
                output.write(buffer, 0, chunk);
                remaining -= chunk;
            }
        }

        private void writeFree(long totalSize) throws IOException {
            long payload;
            if (totalSize <= 0xFFFFFFFFL) {
                writeU32(totalSize);
                output.write(FREE_TYPE, 0, FREE_TYPE.length);
                payload = totalSize - 8L;
            } else {
                writeU32(1L);
                output.write(FREE_TYPE, 0, FREE_TYPE.length);
                writeU64(totalSize);
                payload = totalSize - 16L;
            }
            while (payload > 0L) {
                int chunk = (int) Math.min(buffer.length, payload);
                Arrays.fill(buffer, 0, chunk, (byte) 0);
                output.write(buffer, 0, chunk);
                payload -= chunk;
            }
        }

        private void writeU32(long value) throws IOException {
            output.write((int) (value >>> 24) & 0xff);
            output.write((int) (value >>> 16) & 0xff);
            output.write((int) (value >>> 8) & 0xff);
            output.write((int) value & 0xff);
        }

        private void writeU64(long value) throws IOException {
            writeU32(value >>> 32);
            writeU32(value & 0xFFFFFFFFL);
        }
    }
}
