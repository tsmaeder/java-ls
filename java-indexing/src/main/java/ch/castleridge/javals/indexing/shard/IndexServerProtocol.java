/**
 * Copyright 2026 by Castle Ridge Software
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.shard;

/**
 * Opcode and framing constants for the index-server TCP protocol.
 *
 * <p>Each message is {@code [u32 big-endian body length][body…]}. Request
 * bodies start with a one-byte opcode; successful responses start with
 * status {@code 0}, errors with status {@code 1} followed by a UTF-8 message.
 */
public final class IndexServerProtocol {

    public static final byte STATUS_OK = 0;
    public static final byte STATUS_ERROR = 1;

    public static final byte OP_SET_FILTER = 1;
    public static final byte OP_ENSURE_INDEXED = 2;
    public static final byte OP_DROP_SOURCE = 3;
    public static final byte OP_GET_ALL = 4;
    public static final byte OP_CONTAINS = 5;
    public static final byte OP_HAS_PACKAGE = 6;
    public static final byte OP_LIST_PACKAGE = 7;
    public static final byte OP_SEARCH_PREFIX = 8;
    public static final byte OP_RESOURCES_CONTAINING = 9;
    public static final byte OP_RESOURCES_MATCHING = 10;
    public static final byte OP_SUPPORTS_MATCHING = 11;
    public static final byte OP_GET_ALL_MODULES = 12;
    public static final byte OP_ALL_MODULES = 13;
    public static final byte OP_MODULES_FOR_SOURCE = 14;
    public static final byte OP_PACKAGES_IN_ROOT = 15;
    public static final byte OP_PACKAGE_ROOT_DECLARES = 16;
    public static final byte OP_PACKAGE_ROOTS_DECLARING = 17;
    public static final byte OP_ALL = 18;
    public static final byte OP_SIZE = 19;
    public static final byte OP_ENTRY_COUNT = 20;
    public static final byte OP_MODULE_COUNT = 21;
    public static final byte OP_CLOSE = 22;

    public static final byte SOURCE_JAR = 1;
    public static final byte SOURCE_JRT = 2;

    private IndexServerProtocol() {}
}
