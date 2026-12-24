package com.nexachat.admin.support;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/**
 * Minimal, bounded CBOR decoder for WebAuthn payloads (attestation objects and
 * COSE public keys). Supports only definite-length unsigned/negative integers,
 * byte strings, UTF-8 text strings, arrays, maps, booleans and null. Tags,
 * indefinite lengths, floats and simple values other than false/true/null are
 * rejected; duplicate map keys, trailing data, oversized inputs, excessive
 * nesting and item floods fail closed.
 */
public final class WebAuthnCbor {

    public static final int DEFAULT_MAX_DEPTH = 8;
    public static final int DEFAULT_MAX_ITEMS = 256;

    private WebAuthnCbor() {
    }

    /** Malformed or unsupported CBOR. The message never echoes payload bytes. */
    public static final class DecodeException extends Exception {
        public DecodeException(String message) {
            super(message);
        }
    }

    /** One decoded CBOR item and how many input bytes it consumed. */
    public record Decoded(Object value, int consumed) {
    }

    /** Decodes exactly one item that must consume the whole input. */
    public static Object decodeExact(byte[] data, int maxBytes) throws DecodeException {
        if (data == null || data.length == 0) {
            throw new DecodeException("Missing CBOR data");
        }
        if (data.length > maxBytes) {
            throw new DecodeException("CBOR payload exceeds size limit");
        }
        Decoded decoded = decode(data, 0, data.length, maxBytes, DEFAULT_MAX_DEPTH, DEFAULT_MAX_ITEMS);
        if (decoded.consumed() != data.length) {
            throw new DecodeException("Trailing bytes after CBOR item");
        }
        return decoded.value();
    }

    /** Decodes one item starting at {@code offset}; trailing bytes stay unconsumed. */
    public static Decoded decodePrefix(byte[] data, int offset, int length, int maxBytes)
            throws DecodeException {
        if (data == null || offset < 0 || length <= 0 || offset > data.length - length) {
            throw new DecodeException("Invalid CBOR slice");
        }
        if (length > maxBytes) {
            throw new DecodeException("CBOR payload exceeds size limit");
        }
        return decode(data, offset, length, maxBytes, DEFAULT_MAX_DEPTH, DEFAULT_MAX_ITEMS);
    }

    private static Decoded decode(byte[] data, int offset, int length, int maxBytes,
                                  int maxDepth, int maxItems) throws DecodeException {
        Reader reader = new Reader(data, offset, offset + length, maxDepth, maxItems);
        Object value = reader.readItem(0);
        return new Decoded(value, reader.pos - offset);
    }

    private static final class Reader {
        private final byte[] data;
        private final int end;
        private final int maxDepth;
        private final int maxItems;
        private int pos;
        private int items;

        private Reader(byte[] data, int start, int end, int maxDepth, int maxItems) {
            this.data = data;
            this.pos = start;
            this.end = end;
            this.maxDepth = maxDepth;
            this.maxItems = maxItems;
        }

        private Object readItem(int depth) throws DecodeException {
            if (depth > maxDepth) {
                throw new DecodeException("CBOR nesting exceeds limit");
            }
            if (++items > maxItems) {
                throw new DecodeException("CBOR item count exceeds limit");
            }
            if (pos >= end) {
                throw new DecodeException("Truncated CBOR");
            }
            int initial = data[pos++] & 0xFF;
            int major = initial >>> 5;
            int additional = initial & 0x1F;
            if (major == 7) {
                return readSimple(additional);
            }
            long argument = readArgument(additional);
            return switch (major) {
                case 0 -> argument;
                case 1 -> -1L - argument;
                case 2 -> readBytes(argument);
                case 3 -> readText(argument);
                case 4 -> readArray(argument, depth);
                case 5 -> readMap(argument, depth);
                case 6 -> throw new DecodeException("CBOR tags are not supported");
                default -> throw new DecodeException("Unsupported CBOR major type");
            };
        }

        private Object readSimple(int additional) throws DecodeException {
            return switch (additional) {
                case 20 -> Boolean.FALSE;
                case 21 -> Boolean.TRUE;
                case 22 -> null;
                default -> throw new DecodeException("Unsupported CBOR simple value");
            };
        }

        private long readArgument(int additional) throws DecodeException {
            if (additional < 24) {
                return additional;
            }
            int bytes = switch (additional) {
                case 24 -> 1;
                case 25 -> 2;
                case 26 -> 4;
                case 27 -> 8;
                case 28, 29, 30 -> throw new DecodeException("Reserved CBOR additional info");
                case 31 -> throw new DecodeException("Indefinite-length CBOR is not supported");
                default -> throw new DecodeException("Invalid CBOR additional info");
            };
            if (end - pos < bytes) {
                throw new DecodeException("Truncated CBOR argument");
            }
            long value = 0L;
            for (int i = 0; i < bytes; i++) {
                value = (value << 8) | (data[pos++] & 0xFFL);
            }
            if (value < 0L) {
                throw new DecodeException("CBOR integer out of range");
            }
            return value;
        }

        private byte[] readBytes(long length) throws DecodeException {
            int size = checkedLength(length);
            if (end - pos < size) {
                throw new DecodeException("Truncated CBOR byte string");
            }
            byte[] result = Arrays.copyOfRange(data, pos, pos + size);
            pos += size;
            return result;
        }

        private String readText(long length) throws DecodeException {
            int size = checkedLength(length);
            if (end - pos < size) {
                throw new DecodeException("Truncated CBOR text string");
            }
            try {
                String value = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(data, pos, size))
                        .toString();
                pos += size;
                return value;
            } catch (CharacterCodingException invalid) {
                throw new DecodeException("Invalid UTF-8 in CBOR text string");
            }
        }

        private List<Object> readArray(long length, int depth) throws DecodeException {
            int size = checkedLength(length);
            if (size > end - pos) {
                throw new DecodeException("CBOR array length exceeds input");
            }
            List<Object> values = new ArrayList<>(Math.min(size, 32));
            for (int i = 0; i < size; i++) {
                values.add(readItem(depth + 1));
            }
            return values;
        }

        private Map<Object, Object> readMap(long length, int depth) throws DecodeException {
            int size = checkedLength(length);
            if (size > (end - pos) / 2) {
                throw new DecodeException("CBOR map length exceeds input");
            }
            Map<Object, Object> values = new LinkedHashMap<>();
            for (int i = 0; i < size; i++) {
                Object key = readItem(depth + 1);
                Object value = readItem(depth + 1);
                if (values.containsKey(key)) {
                    throw new DecodeException("Duplicate CBOR map key");
                }
                values.put(key, value);
            }
            return values;
        }

        private static int checkedLength(long length) throws DecodeException {
            if (length < 0 || length > Integer.MAX_VALUE) {
                throw new DecodeException("CBOR length out of range");
            }
            return (int) length;
        }
    }
}
