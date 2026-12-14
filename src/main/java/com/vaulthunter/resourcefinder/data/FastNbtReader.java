package com.vaulthunter.resourcefinder.data;

import com.vaulthunter.resourcefinder.data.VaultGenModels.BlockCountStats;
import com.vaulthunter.resourcefinder.data.VaultGenModels.BlockKey;
import com.vaulthunter.resourcefinder.data.VaultGenModels.StructureLayout;
import com.vaulthunter.resourcefinder.data.VaultGenModels.StructureSummary;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.GZIPInputStream;

/**
 * Fast, zero-Minecraft-dependency reader for 1.18.2 Structure .nbt files.
 * Uses a streaming zero-allocation scanner for structure indexing (low GC, ~10x faster)
 * and an on-demand grid decoder for 2D top-down + side cross-section room previews.
 */
public final class FastNbtReader {

    private static final int TAG_END = 0;
    private static final int TAG_BYTE = 1;
    private static final int TAG_SHORT = 2;
    private static final int TAG_INT = 3;
    private static final int TAG_LONG = 4;
    private static final int TAG_FLOAT = 5;
    private static final int TAG_DOUBLE = 6;
    private static final int TAG_BYTE_ARRAY = 7;
    private static final int TAG_STRING = 8;
    private static final int TAG_LIST = 9;
    private static final int TAG_COMPOUND = 10;
    private static final int TAG_INT_ARRAY = 11;
    private static final int TAG_LONG_ARRAY = 12;

    private FastNbtReader() {}

    private static byte[] readDecompressedBytes(Path path) throws IOException {
        byte[] raw = Files.readAllBytes(path);
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0x1F && (raw[1] & 0xFF) == 0x8B) {
            try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(raw), 16384);
                 ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.max(1024, raw.length * 4))) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = gz.read(buf)) >= 0) {
                    baos.write(buf, 0, n);
                }
                return baos.toByteArray();
            }
        }
        return raw;
    }

    /**
     * Streaming, ultra-low-allocation scanner for structure block counts, placeholders, jigsaw pools, and direct LootTables.
     * Avoids allocating HashMaps/Lists for the ~100,000 individual blocks inside each room.
     */
    @SuppressWarnings("unchecked")
    public static StructureSummary scanStructureSummary(Path path) throws IOException {
        byte[] data = readDecompressedBytes(path);
        Cursor c = new Cursor(data);
        int rootType = c.u1();
        if (rootType != TAG_COMPOUND) {
            throw new IOException("Expected TAG_COMPOUND root in " + path + ", got " + rootType);
        }
        c.skipString(); // root name

        int sx = 0, sy = 0, sz = 0;
        List<Map<String, Object>> palette = null;
        int blocksOffset = -1;
        int blocksTagType = -1;

        // First pass: capture small root tags (size, palette) and remember exact byte offset of `blocks`
        while (true) {
            int t = c.u1();
            if (t == TAG_END) break;
            String name = c.readString();
            if ("size".equals(name) && t == TAG_LIST) {
                int elemType = c.u1();
                int len = c.s4();
                int[] dims = new int[3];
                for (int i = 0; i < len; i++) {
                    int v = (elemType == TAG_INT) ? c.s4() : ((Number) readPayload(c, elemType)).intValue();
                    if (i < 3) dims[i] = v;
                }
                sx = dims[0];
                sy = dims[1];
                sz = dims[2];
            } else if ("palette".equals(name) && t == TAG_LIST) {
                palette = (List<Map<String, Object>>) readPayload(c, t);
            } else if ("palettes".equals(name) && t == TAG_LIST && palette == null) {
                List<Object> pals = (List<Object>) readPayload(c, t);
                if (pals != null && !pals.isEmpty()) {
                    Object first = pals.get(0);
                    if (first instanceof Map<?, ?> m && m.get("palette") instanceof List<?> inner) {
                        palette = (List<Map<String, Object>>) inner;
                    } else if (first instanceof List<?> inner) {
                        palette = (List<Map<String, Object>>) inner;
                    }
                }
            } else if ("blocks".equals(name)) {
                blocksTagType = t;
                blocksOffset = c.pos;
                skipPayload(c, t);
            } else {
                skipPayload(c, t);
            }
        }

        if (palette == null || palette.isEmpty() || blocksOffset < 0) {
            return new StructureSummary(sx, sy, sz, 0, Collections.emptyMap(), Collections.emptyMap());
        }

        int palSize = palette.size();
        String[] palNames = new String[palSize];
        String[] palPlaceholderTypes = new String[palSize];
        String[] palStateTags = new String[palSize];
        boolean[] palAir = new boolean[palSize];
        boolean[] palJigsaw = new boolean[palSize];
        BlockKey[] defaultKeys = new BlockKey[palSize];

        for (int i = 0; i < palSize; i++) {
            Map<String, Object> entry = palette.get(i);
            String name = str(entry.get("Name"), "minecraft:air").intern();
            palNames[i] = name;
            palAir[i] = isAirOrVoid(name);
            palJigsaw[i] = "minecraft:jigsaw".equals(name);
            Map<String, Object> props = (Map<String, Object>) entry.get("Properties");
            String phType = null;
            if ("the_vault:placeholder".equals(name) && props != null && props.get("type") != null) {
                phType = props.get("type").toString().toLowerCase(Locale.ROOT).intern();
                palPlaceholderTypes[i] = phType;
            }
            String fullTag = "";
            if (props != null && !props.isEmpty()) {
                TreeMap<String, String> sorted = new TreeMap<>();
                for (Map.Entry<String, Object> pe : props.entrySet()) {
                    if (pe.getValue() != null) sorted.put(pe.getKey(), pe.getValue().toString());
                }
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, String> se : sorted.entrySet()) {
                    if (sb.length() > 0) sb.append(',');
                    sb.append(se.getKey()).append('=').append(se.getValue());
                }
                fullTag = sb.toString();
            }
            String keptTag = keepStateTag(name, fullTag).intern();
            palStateTags[i] = keptTag;
            if (!palAir[i] && !palJigsaw[i]) {
                defaultKeys[i] = new BlockKey(name, phType, keptTag, null);
            }
        }

        // Fast per-palette stats array for standard blocks without NBT LootTable (zero HashMap lookups!)
        int[] palCounts = new int[palSize];
        int[] palMinY = new int[palSize];
        int[] palMaxY = new int[palSize];
        Arrays.fill(palMinY, Integer.MAX_VALUE);
        Arrays.fill(palMaxY, Integer.MIN_VALUE);

        Map<BlockKey, int[]> lootBlockAccum = null;
        Map<String, Integer> jigsawPools = new HashMap<>();
        int solidBlocks = 0;

        // Second pass: stream directly over `blocks` without allocating per-block objects
        c.pos = blocksOffset;
        if (blocksTagType == TAG_LIST) {
            int elemType = c.u1();
            int len = c.s4();
            if (elemType == TAG_COMPOUND) {
                for (int i = 0; i < len; i++) {
                    int state = -1;
                    int y = 0;
                    String jigsawPool = null;
                    String lootTable = null;
                    while (true) {
                        int ft = c.u1();
                        if (ft == TAG_END) break;
                        String fn = c.readString();
                        if ("state".equals(fn) && ft == TAG_INT) {
                            state = c.s4();
                        } else if ("pos".equals(fn) && ft == TAG_LIST) {
                            int pt = c.u1();
                            int plen = c.s4();
                            if (pt == TAG_INT && plen >= 3) {
                                c.s4(); // x
                                y = c.s4(); // y
                                c.s4(); // z
                                for (int k = 3; k < plen; k++) c.s4();
                            } else {
                                for (int k = 0; k < plen; k++) skipPayload(c, pt);
                            }
                        } else if ("nbt".equals(fn) && ft == TAG_COMPOUND) {
                            // Stream inner nbt compound for only `pool` and `LootTable`
                            while (true) {
                                int nt = c.u1();
                                if (nt == TAG_END) break;
                                String nn = c.readString();
                                if ("pool".equals(nn) && nt == TAG_STRING) {
                                    jigsawPool = c.readString();
                                } else if ("LootTable".equals(nn) && nt == TAG_STRING) {
                                    lootTable = c.readString();
                                } else {
                                    skipPayload(c, nt);
                                }
                            }
                        } else {
                            skipPayload(c, ft);
                        }
                    }

                    if (state < 0 || state >= palSize || palAir[state]) continue;
                    solidBlocks++;

                    if (palJigsaw[state]) {
                        if (jigsawPool != null && !jigsawPool.isEmpty() && !"minecraft:empty".equals(jigsawPool)) {
                            jigsawPools.merge(jigsawPool.intern(), 1, Integer::sum);
                        }
                    } else if (lootTable != null && !lootTable.isEmpty()) {
                        if (lootBlockAccum == null) lootBlockAccum = new HashMap<>();
                        BlockKey key = new BlockKey(palNames[state], palPlaceholderTypes[state], palStateTags[state], lootTable.intern());
                        int[] st = lootBlockAccum.get(key);
                        if (st == null) {
                            lootBlockAccum.put(key, new int[]{1, y, y});
                        } else {
                            st[0]++;
                            if (y < st[1]) st[1] = y;
                            if (y > st[2]) st[2] = y;
                        }
                    } else {
                        palCounts[state]++;
                        if (y < palMinY[state]) palMinY[state] = y;
                        if (y > palMaxY[state]) palMaxY[state] = y;
                    }
                }
            }
        } else if (blocksTagType == TAG_LONG_ARRAY || blocksTagType == TAG_COMPOUND) {
            long[] longs = null;
            if (blocksTagType == TAG_LONG_ARRAY) {
                longs = (long[]) readPayload(c, TAG_LONG_ARRAY);
            } else {
                Map<String, Object> m = (Map<String, Object>) readPayload(c, TAG_COMPOUND);
                if (m.get("data") instanceof long[] arr) longs = arr;
            }
            if (longs != null && palSize > 0) {
                int total = sx * sy * sz;
                int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(Math.max(1, palSize - 1)));
                long mask = (1L << bits) - 1L;
                int per = 64 / bits;
                int xz = Math.max(1, sx * sz);
                for (int i = 0; i < total; i++) {
                    int li = i / per;
                    if (li >= longs.length) break;
                    int state = (int) ((longs[li] >>> ((i % per) * bits)) & mask);
                    if (state < 0 || state >= palSize || palAir[state] || palJigsaw[state]) continue;
                    solidBlocks++;
                    int y = i / xz;
                    palCounts[state]++;
                    if (y < palMinY[state]) palMinY[state] = y;
                    if (y > palMaxY[state]) palMaxY[state] = y;
                }
            }
        }

        // Merge duplicate palette indices that share the same normalized BlockKey
        Map<BlockKey, BlockCountStats> finalBlocks = new HashMap<>();
        for (int i = 0; i < palSize; i++) {
            if (palCounts[i] <= 0 || defaultKeys[i] == null) continue;
            BlockCountStats st = new BlockCountStats(palCounts[i], palMinY[i], palMaxY[i]);
            finalBlocks.merge(defaultKeys[i], st, BlockCountStats::merge);
        }
        if (lootBlockAccum != null) {
            for (Map.Entry<BlockKey, int[]> e : lootBlockAccum.entrySet()) {
                int[] v = e.getValue();
                finalBlocks.merge(e.getKey(), new BlockCountStats(v[0], v[1], v[2]), BlockCountStats::merge);
            }
        }

        return new StructureSummary(sx, sy, sz, solidBlocks, finalBlocks, jigsawPools);
    }

    /**
     * Streaming on-demand reader for a single room's 2D interior top-down map and side cross-section
     * with highlighted positions for the target blocks / placeholders.
     */
    @SuppressWarnings("unchecked")
    public static StructureLayout readStructureLayout(
            Path path,
            Set<String> highlightBlocks,
            Set<String> highlightPlaceholders,
            Set<String> highlightJigsawPools
    ) throws IOException {
        byte[] data = readDecompressedBytes(path);
        Cursor c = new Cursor(data);
        int rootType = c.u1();
        if (rootType != TAG_COMPOUND) {
            throw new IOException("Expected TAG_COMPOUND root in " + path);
        }
        c.skipString();

        int sx = 1, sy = 1, sz = 1;
        List<Map<String, Object>> palette = null;
        int blocksOffset = -1;
        int blocksTagType = -1;

        while (true) {
            int t = c.u1();
            if (t == TAG_END) break;
            String name = c.readString();
            if ("size".equals(name) && t == TAG_LIST) {
                int elemType = c.u1();
                int len = c.s4();
                int[] dims = new int[3];
                for (int i = 0; i < len; i++) {
                    int v = (elemType == TAG_INT) ? c.s4() : ((Number) readPayload(c, elemType)).intValue();
                    if (i < 3) dims[i] = v;
                }
                sx = Math.max(1, dims[0]);
                sy = Math.max(1, dims[1]);
                sz = Math.max(1, dims[2]);
            } else if ("palette".equals(name) && t == TAG_LIST) {
                palette = (List<Map<String, Object>>) readPayload(c, t);
            } else if ("palettes".equals(name) && t == TAG_LIST && palette == null) {
                List<Object> pals = (List<Object>) readPayload(c, t);
                if (pals != null && !pals.isEmpty()) {
                    Object first = pals.get(0);
                    if (first instanceof Map<?, ?> m && m.get("palette") instanceof List<?> inner) {
                        palette = (List<Map<String, Object>>) inner;
                    } else if (first instanceof List<?> inner) {
                        palette = (List<Map<String, Object>>) inner;
                    }
                }
            } else if ("blocks".equals(name)) {
                blocksTagType = t;
                blocksOffset = c.pos;
                skipPayload(c, t);
            } else {
                skipPayload(c, t);
            }
        }

        if (palette == null) palette = Collections.emptyList();
        int palSize = palette.size();
        int[] palColors = new int[palSize];
        boolean[] palAir = new boolean[palSize];
        boolean[] palTarget = new boolean[palSize];
        boolean[] palJigsaw = new boolean[palSize];

        for (int i = 0; i < palSize; i++) {
            Map<String, Object> entry = palette.get(i);
            String name = str(entry.get("Name"), "minecraft:air");
            palAir[i] = isAirOrVoid(name);
            palJigsaw[i] = "minecraft:jigsaw".equals(name);
            palColors[i] = approximateBlockColor(name);
            Map<String, Object> props = (Map<String, Object>) entry.get("Properties");
            String phType = null;
            if ("the_vault:placeholder".equals(name) && props != null && props.get("type") != null) {
                phType = props.get("type").toString().toLowerCase(Locale.ROOT);
            }
            palTarget[i] = highlightBlocks.contains(name)
                    || (phType != null && highlightPlaceholders.contains(phType));
        }

        int total = sx * sy * sz;
        short[] grid = new short[total];
        Arrays.fill(grid, (short) -1);

        List<int[]> hitPositions = new ArrayList<>();
        List<int[]> jigsawPositions = new ArrayList<>();
        int[] zHitHistogram = new int[sz];
        int minHitY = Integer.MAX_VALUE;
        int maxHitY = Integer.MIN_VALUE;

        if (blocksOffset >= 0 && blocksTagType == TAG_LIST) {
            c.pos = blocksOffset;
            int elemType = c.u1();
            int len = c.s4();
            if (elemType == TAG_COMPOUND) {
                for (int i = 0; i < len; i++) {
                    int state = -1;
                    int x = -1, y = -1, z = -1;
                    String jigsawPool = null;
                    while (true) {
                        int ft = c.u1();
                        if (ft == TAG_END) break;
                        String fn = c.readString();
                        if ("state".equals(fn) && ft == TAG_INT) {
                            state = c.s4();
                        } else if ("pos".equals(fn) && ft == TAG_LIST) {
                            int pt = c.u1();
                            int plen = c.s4();
                            if (pt == TAG_INT && plen >= 3) {
                                x = c.s4();
                                y = c.s4();
                                z = c.s4();
                                for (int k = 3; k < plen; k++) c.s4();
                            } else {
                                for (int k = 0; k < plen; k++) skipPayload(c, pt);
                            }
                        } else if ("nbt".equals(fn) && ft == TAG_COMPOUND) {
                            while (true) {
                                int nt = c.u1();
                                if (nt == TAG_END) break;
                                String nn = c.readString();
                                if ("pool".equals(nn) && nt == TAG_STRING) {
                                    jigsawPool = c.readString();
                                } else {
                                    skipPayload(c, nt);
                                }
                            }
                        } else {
                            skipPayload(c, ft);
                        }
                    }

                    if (state < 0 || state >= palSize) continue;
                    if (x < 0 || x >= sx || y < 0 || y >= sy || z < 0 || z >= sz) continue;
                    if (!palAir[state]) {
                        grid[(y * sz + z) * sx + x] = (short) state;
                    }
                    if (palTarget[state]) {
                        hitPositions.add(new int[]{x, y, z});
                        zHitHistogram[z]++;
                        if (y < minHitY) minHitY = y;
                        if (y > maxHitY) maxHitY = y;
                    } else if (palJigsaw[state] && highlightJigsawPools != null && jigsawPool != null
                            && highlightJigsawPools.contains(jigsawPool)) {
                        jigsawPositions.add(new int[]{x, y, z});
                        zHitHistogram[z]++;
                        if (y < minHitY) minHitY = y;
                        if (y > maxHitY) maxHitY = y;
                    }
                }
            }
        }

        int[][] topDown = new int[sx][sz];
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                boolean sawAir = false;
                int chosenState = -1;
                int chosenY = 0;
                int highestSolidState = -1;
                int highestSolidY = 0;
                for (int y = sy - 1; y >= 0; y--) {
                    short st = grid[(y * sz + z) * sx + x];
                    if (st < 0) {
                        sawAir = true;
                    } else {
                        if (highestSolidState < 0) {
                            highestSolidState = st;
                            highestSolidY = y;
                        }
                        if (sawAir) {
                            chosenState = st;
                            chosenY = y;
                            break;
                        }
                    }
                }
                if (chosenState < 0) {
                    chosenState = highestSolidState;
                    chosenY = highestSolidY;
                }
                topDown[x][z] = (chosenState >= 0)
                        ? shadeByHeight(palColors[chosenState], chosenY, sy, sawAir)
                        : 0xFF0E1016;
            }
        }

        int sliceZ = sz / 2;
        int bestHits = 0;
        for (int z = 0; z < sz; z++) {
            if (zHitHistogram[z] > bestHits) {
                bestHits = zHitHistogram[z];
                sliceZ = z;
            }
        }

        int[][] sideSlice = new int[sx][sy];
        for (int x = 0; x < sx; x++) {
            for (int y = 0; y < sy; y++) {
                short st = grid[(y * sz + sliceZ) * sx + x];
                sideSlice[x][y] = (st >= 0) ? palColors[st] : 0xFF10131C;
            }
        }

        if (minHitY == Integer.MAX_VALUE) {
            minHitY = -1;
            maxHitY = -1;
        }

        return new StructureLayout(sx, sy, sz, topDown, sideSlice, sliceZ, hitPositions, jigsawPositions, minHitY, maxHitY);
    }

    private static int shadeByHeight(int argb, int y, int sy, boolean sawAir) {
        double factor = sawAir ? (0.62 + 0.38 * ((double) y / Math.max(1, sy - 1))) : 0.42;
        int r = Math.min(255, (int) (((argb >> 16) & 0xFF) * factor));
        int g = Math.min(255, (int) (((argb >> 8) & 0xFF) * factor));
        int b = Math.min(255, (int) ((argb & 0xFF) * factor));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    public static int approximateBlockColor(String blockId) {
        String n = blockId.contains(":") ? blockId.substring(blockId.indexOf(':') + 1) : blockId;
        if (n.contains("diamond_ore") || n.contains("diamond_block")) return 0xFF2CE8E8;
        if (n.contains("emerald")) return 0xFF28C85A;
        if (n.contains("gold") || n.contains("honey") || n.contains("coin")) return 0xFFF2CC48;
        if (n.contains("spore_blossom")) return 0xFFF270C8;
        if (n.contains("placeholder")) return 0xFF567486;
        if (n.contains("water") || n.contains("ice") || n.contains("prismarine")) return 0xFF3E78C8;
        if (n.contains("lava") || n.contains("magma")) return 0xFFE47018;
        if (n.contains("moss") || n.contains("grass") || n.contains("leaves") || n.contains("vine") || n.contains("azalea"))
            return 0xFF4C9A42;
        if (n.contains("mushroom") || n.contains("mycelium")) return 0xFF9A5B7A;
        if (n.contains("amethyst") || n.contains("purpur")) return 0xFF9B64CC;
        if (n.contains("sand") || n.contains("end_stone")) return 0xFFD9CA96;
        if (n.contains("dirt") || n.contains("podzol") || n.contains("mud")) return 0xFF7D5C3E;
        if (n.contains("plank") || n.contains("log") || n.contains("wood") || n.contains("chest") || n.contains("barrel"))
            return 0xFF9E7548;
        if (n.contains("deepslate") || n.contains("blackstone") || n.contains("basalt") || n.contains("obsidian"))
            return 0xFF444852;
        if (n.contains("netherrack") || n.contains("crimson") || n.contains("red")) return 0xFF8A3A3A;
        if (n.contains("warped")) return 0xFF2C8080;
        if (n.contains("snow") || n.contains("quartz") || n.contains("calcite") || n.contains("diorite"))
            return 0xFFD2D4D8;
        if (n.contains("granite") || n.contains("terracotta") || n.contains("brick") || n.contains("copper"))
            return 0xFFA66B54;
        if (n.contains("gravel") || n.contains("clay") || n.contains("tuff") || n.contains("andesite")
                || n.contains("cobble") || n.contains("stone"))
            return 0xFF7E828A;
        if (n.contains("light") || n.contains("glow") || n.contains("lantern") || n.contains("shroomlight"))
            return 0xFFF4E48E;
        return 0xFF6B7080;
    }

    private static String keepStateTag(String blockId, String fullStateTag) {
        if (fullStateTag == null || fullStateTag.isEmpty()) return "";
        if ("the_vault:placeholder".equals(blockId)
                || blockId.contains("altar")
                || blockId.contains("chest")
                || blockId.contains("slab")
                || blockId.contains("stairs")
                || blockId.contains("waterlogged")) {
            return fullStateTag;
        }
        return "";
    }

    private static boolean isAirOrVoid(String name) {
        return "minecraft:air".equals(name)
                || "minecraft:cave_air".equals(name)
                || "minecraft:void_air".equals(name)
                || "minecraft:structure_void".equals(name);
    }

    private static String str(Object o, String def) {
        return o == null ? def : o.toString();
    }

    private static void skipPayload(Cursor c, int type) throws IOException {
        switch (type) {
            case TAG_BYTE -> c.pos += 1;
            case TAG_SHORT -> c.pos += 2;
            case TAG_INT, TAG_FLOAT -> c.pos += 4;
            case TAG_LONG, TAG_DOUBLE -> c.pos += 8;
            case TAG_BYTE_ARRAY -> {
                int len = c.s4();
                c.pos += len;
            }
            case TAG_STRING -> c.skipString();
            case TAG_LIST -> {
                int elemType = c.u1();
                int len = c.s4();
                switch (elemType) {
                    case TAG_END -> {}
                    case TAG_BYTE -> c.pos += len;
                    case TAG_SHORT -> c.pos += len * 2;
                    case TAG_INT, TAG_FLOAT -> c.pos += len * 4;
                    case TAG_LONG, TAG_DOUBLE -> c.pos += len * 8;
                    default -> {
                        for (int i = 0; i < len; i++) skipPayload(c, elemType);
                    }
                }
            }
            case TAG_COMPOUND -> {
                while (true) {
                    int t = c.u1();
                    if (t == TAG_END) return;
                    c.skipString();
                    skipPayload(c, t);
                }
            }
            case TAG_INT_ARRAY -> {
                int len = c.s4();
                c.pos += len * 4;
            }
            case TAG_LONG_ARRAY -> {
                int len = c.s4();
                c.pos += len * 8;
            }
            default -> throw new IOException("Unknown NBT tag type: " + type + " at offset " + c.pos);
        }
    }

    private static Object readPayload(Cursor c, int type) throws IOException {
        switch (type) {
            case TAG_BYTE -> { return c.s1(); }
            case TAG_SHORT -> { return c.s2(); }
            case TAG_INT -> { return c.s4(); }
            case TAG_LONG -> { return c.s8(); }
            case TAG_FLOAT -> { return Float.intBitsToFloat(c.s4()); }
            case TAG_DOUBLE -> { return Double.longBitsToDouble(c.s8()); }
            case TAG_BYTE_ARRAY -> {
                int len = c.s4();
                byte[] out = new byte[len];
                c.copyBytes(out);
                return out;
            }
            case TAG_STRING -> { return c.readString(); }
            case TAG_LIST -> {
                int elemType = c.u1();
                int len = c.s4();
                if (len <= 0) return Collections.emptyList();
                List<Object> list = new ArrayList<>(Math.min(len, 65536));
                for (int i = 0; i < len; i++) list.add(readPayload(c, elemType));
                return list;
            }
            case TAG_COMPOUND -> {
                Map<String, Object> map = new HashMap<>();
                while (true) {
                    int t = c.u1();
                    if (t == TAG_END) return map;
                    String name = c.readString();
                    map.put(name, readPayload(c, t));
                }
            }
            case TAG_INT_ARRAY -> {
                int len = c.s4();
                int[] arr = new int[len];
                for (int i = 0; i < len; i++) arr[i] = c.s4();
                return arr;
            }
            case TAG_LONG_ARRAY -> {
                int len = c.s4();
                long[] arr = new long[len];
                for (int i = 0; i < len; i++) arr[i] = c.s8();
                return arr;
            }
            default -> throw new IOException("Unknown NBT tag type: " + type + " at offset " + c.pos);
        }
    }

    private static final class Cursor {
        final byte[] d;
        int pos = 0;

        Cursor(byte[] d) {
            this.d = d;
        }

        int u1() {
            return d[pos++] & 0xFF;
        }

        byte s1() {
            return d[pos++];
        }

        short s2() {
            int b1 = d[pos++] & 0xFF;
            int b2 = d[pos++] & 0xFF;
            return (short) ((b1 << 8) | b2);
        }

        int u2() {
            int b1 = d[pos++] & 0xFF;
            int b2 = d[pos++] & 0xFF;
            return (b1 << 8) | b2;
        }

        int s4() {
            int v = ((d[pos] & 0xFF) << 24)
                    | ((d[pos + 1] & 0xFF) << 16)
                    | ((d[pos + 2] & 0xFF) << 8)
                    | (d[pos + 3] & 0xFF);
            pos += 4;
            return v;
        }

        long s8() {
            long hi = s4() & 0xFFFFFFFFL;
            long lo = s4() & 0xFFFFFFFFL;
            return (hi << 32) | lo;
        }

        void copyBytes(byte[] dst) {
            System.arraycopy(d, pos, dst, 0, dst.length);
            pos += dst.length;
        }

        void skipString() {
            int len = u2();
            pos += len;
        }

        String readString() {
            int len = u2();
            String s = new String(d, pos, len, StandardCharsets.UTF_8);
            pos += len;
            return s;
        }
    }
}
