package com.vaulthunter.resourcefinder.data;

import com.google.gson.*;
import com.vaulthunter.resourcefinder.data.VaultGenModels.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * Loads all Vault Hunters 3 gen/1.0 configuration registries, JSON assets, and .nbt structure summaries.
 * Supports fast parallel NBT scanning and optional on-disk cache keyed by directory fingerprint.
 */
public final class VaultGenRepository {

    public record PoolLeaf(
            String templateId,
            List<String> palettes,
            double weight,
            int minLevel,
            int maxLevel
    ) {}

    public record ThemeDefinition(
            ThemeMeta meta,
            String rawType,
            String startsPool,
            String tunnelsPool,
            String roomsPool,          // classic_vault
            String commonRoomsPool,    // diy_vault
            String challengeRoomsPool, // diy_vault
            String omegaRoomsPool      // diy_vault
    ) {}

    private final Path genDir;
    private final Map<String, ThemeMeta> themeMetas = new LinkedHashMap<>();
    private final Map<String, ThemeDefinition> themes = new LinkedHashMap<>();
    private final Map<String, TemplateMeta> templates = new HashMap<>();
    private final Map<String, RegistryEntry> templatePools = new HashMap<>();
    private final Map<String, JsonElement> parsedPools = new HashMap<>();
    private final Map<String, RegistryEntry> paletteEntries = new HashMap<>();
    private final Map<String, RegistryEntry> lootTableEntries = new HashMap<>();
    private final Map<String, RegistryEntry> lootPoolEntries = new HashMap<>();
    private final Map<String, Integer> roomLevelLocks = new HashMap<>();
    private final Map<String, StructureSummary> structureSummaries = new ConcurrentHashMap<>();

    private final PaletteSimulator paletteSimulator = new PaletteSimulator();
    private final LootTableResolver lootTableResolver = new LootTableResolver();
    private final java.util.concurrent.atomic.AtomicInteger failedStructureScans = new java.util.concurrent.atomic.AtomicInteger();

    public VaultGenRepository(Path genDir) {
        this.genDir = genDir;
    }

    public Path getGenDir() {
        return genDir;
    }

    public PaletteSimulator getPaletteSimulator() {
        return paletteSimulator;
    }

    public LootTableResolver getLootTableResolver() {
        return lootTableResolver;
    }

    public Map<String, ThemeDefinition> getThemes() {
        return Collections.unmodifiableMap(themes);
    }

    public Map<String, TemplateMeta> getTemplates() {
        return Collections.unmodifiableMap(templates);
    }

    public TemplateMeta getTemplate(String templateId) {
        return templates.get(templateId);
    }

    public StructureSummary getStructureSummary(String templateId) {
        return structureSummaries.get(templateId);
    }

    public int getLoadedStructureCount() {
        return structureSummaries.size();
    }

    public int getFailedStructureCount() {
        return failedStructureScans.get();
    }

    public int getRoomMinLevel(String templateId) {
        return roomLevelLocks.getOrDefault(templateId, 0);
    }

    /**
     * Loads all registries, palettes, loot tables, template pools, themes, and NBT structure summaries.
     */
    public void loadAll(Path cacheFile, Consumer<String> progressCallback) throws IOException {
        if (!Files.isDirectory(genDir)) {
            throw new IOException("Vault Hunters gen directory not found: " + genDir);
        }

        progress(progressCallback, "正在读取宝库目录...");
        Map<String, String[]> themeAugmentInfo = loadThemeAugmentLore(genDir.getParent());
        loadThemesRegistry(themeAugmentInfo);
        loadTemplatesRegistry();
        loadSimpleRegistry("template_pools.json", templatePools);
        loadSimpleRegistry("palettes.json", paletteEntries);
        loadSimpleRegistry("loot_tables.json", lootTableEntries);
        loadSimpleRegistry("loot_pools.json", lootPoolEntries);
        loadRoomLevelLocks();

        progress(progressCallback, "正在读取主题配色与替换规则 (" + paletteEntries.size() + ")...");
        for (RegistryEntry e : paletteEntries.values()) {
            paletteSimulator.loadPalette(e.id(), e.path());
        }

        progress(progressCallback, "正在读取箱子掉落表 (" + lootTableEntries.size() + ")...");
        for (RegistryEntry e : lootPoolEntries.values()) {
            lootTableResolver.loadLootPool(e.id(), e.path());
        }
        for (RegistryEntry e : lootTableEntries.values()) {
            lootTableResolver.loadLootTable(e.id(), e.path());
        }

        progress(progressCallback, "正在读取宝库房间列表 (" + templatePools.size() + ")...");
        for (RegistryEntry e : templatePools.values()) {
            if (e.path() != null && Files.exists(e.path())) {
                try (Reader r = Files.newBufferedReader(e.path(), StandardCharsets.UTF_8)) {
                    parsedPools.put(e.id(), JsonParser.parseReader(r));
                } catch (IOException | JsonParseException ignored) {
                }
            }
        }

        for (ThemeMeta tm : themeMetas.values()) {
            parseThemeDefinition(tm);
        }

        // Load or scan all structure NBTs
        String fingerprint = computeStructureFingerprint();
        boolean loadedFromCache = cacheFile != null && tryLoadStructureCache(cacheFile, fingerprint);
        if (!loadedFromCache) {
            scanAllStructuresParallel(progressCallback);
            if (cacheFile != null) {
                trySaveStructureCache(cacheFile, fingerprint);
            }
        } else {
            progress(progressCallback, "已从缓存快速加载 " + structureSummaries.size() + " 个结构模板");
        }
    }

    /**
     * Expands a template pool at the given vault level into leaf (template, paletteChain, weight) entries.
     * Respects pool nesting, references (string or dict with palettes/conditions), and room_level_lock.
     */
    public List<PoolLeaf> expandPool(String poolId, int vaultLevel, boolean enforceRoomLevelLocks) {
        Map<LeafKey, double[]> accum = new LinkedHashMap<>(); // (tpl, pals) -> [weight, minLvl, maxLvl]
        double[] emptyWeight = new double[]{0.0};
        expandPoolInternal(poolId, 1.0, Collections.emptyList(), 0, -1, vaultLevel,
                enforceRoomLevelLocks, new HashSet<>(), 0, accum, emptyWeight);
        // Normalize total weight including explicit the_vault:empty mass (so empty slots preserve true probability)
        double sum = emptyWeight[0];
        for (double[] v : accum.values()) sum += v[0];
        if (sum <= 0) return Collections.emptyList();
        List<PoolLeaf> out = new ArrayList<>(accum.size());
        for (Map.Entry<LeafKey, double[]> e : accum.entrySet()) {
            double[] v = e.getValue();
            out.add(new PoolLeaf(e.getKey().templateId(), e.getKey().palettes(), v[0] / sum, (int) v[1], (int) v[2]));
        }
        return out;
    }

    private record LeafKey(String templateId, List<String> palettes) {}

    private void expandPoolInternal(
            String poolId,
            double weightScale,
            List<String> inheritedPalettes,
            int inheritedMinLvl,
            int inheritedMaxLvl,
            int vaultLevel,
            boolean enforceRoomLevelLocks,
            Set<String> seenPools,
            int depth,
            Map<LeafKey, double[]> out,
            double[] emptyWeight
    ) {
        if (poolId == null || depth > 14 || !seenPools.add(poolId)) return;
        try {
            JsonElement root = parsedPools.get(poolId);
            if (root == null) return;
            JsonArray arr = root.isJsonArray()
                    ? root.getAsJsonArray()
                    : (root.isJsonObject() && root.getAsJsonObject().has("elements")
                        ? root.getAsJsonObject().getAsJsonArray("elements")
                        : null);
            if (arr == null || arr.isEmpty()) return;
            expandEntries(arr, weightScale, inheritedPalettes, inheritedMinLvl, inheritedMaxLvl,
                    vaultLevel, enforceRoomLevelLocks, seenPools, depth, out, emptyWeight);
        } finally {
            seenPools.remove(poolId);
        }
    }

    private void expandEntries(
            JsonArray entries,
            double weightScale,
            List<String> inheritedPalettes,
            int inheritedMinLvl,
            int inheritedMaxLvl,
            int vaultLevel,
            boolean enforceRoomLevelLocks,
            Set<String> seenPools,
            int depth,
            Map<LeafKey, double[]> out,
            double[] emptyWeight
    ) {
        // Compute active total weight after condition filtering at vaultLevel
        List<JsonObject> active = new ArrayList<>(entries.size());
        double totalWeight = 0.0;
        for (JsonElement el : entries) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            double w = obj.has("weight") ? obj.get("weight").getAsDouble() : 1.0;
            if (w <= 0) continue;
            if (!passesConditions(obj, vaultLevel)) continue;
            active.add(obj);
            totalWeight += w;
        }
        if (totalWeight <= 0) return;

        for (JsonObject obj : active) {
            double w = (obj.has("weight") ? obj.get("weight").getAsDouble() : 1.0) / totalWeight;
            double childScale = weightScale * w;

            if (obj.has("reference")) {
                JsonElement refEl = obj.get("reference");
                String refId = null;
                List<String> extraPalettes = Collections.emptyList();
                int minL = inheritedMinLvl;
                int maxL = inheritedMaxLvl;
                if (refEl.isJsonPrimitive()) {
                    refId = refEl.getAsString();
                } else if (refEl.isJsonObject()) {
                    JsonObject ro = refEl.getAsJsonObject();
                    if (!passesConditions(ro, vaultLevel)) continue;
                    int[] condRange = extractLevelCondition(ro);
                    if (condRange[0] > minL) minL = condRange[0];
                    if (condRange[1] >= 0 && (maxL < 0 || condRange[1] < maxL)) maxL = condRange[1];
                    refId = optString(ro, "id");
                    if (refId == null) refId = optString(ro, "reference");
                    extraPalettes = parseStringList(ro.get("palettes"));
                }
                if (refId != null && !refId.isEmpty()) {
                    List<String> mergedPals = mergePalettes(inheritedPalettes, extraPalettes);
                    expandPoolInternal(refId, childScale, mergedPals, minL, maxL,
                            vaultLevel, enforceRoomLevelLocks, seenPools, depth + 1, out, emptyWeight);
                }
            } else if (obj.has("pool") && obj.get("pool").isJsonArray()) {
                List<String> extraPalettes = parseStringList(obj.get("palettes"));
                List<String> mergedPals = mergePalettes(inheritedPalettes, extraPalettes);
                expandEntries(obj.getAsJsonArray("pool"), childScale, mergedPals, inheritedMinLvl, inheritedMaxLvl,
                        vaultLevel, enforceRoomLevelLocks, seenPools, depth + 1, out, emptyWeight);
            } else if (obj.has("value") && obj.get("value").isJsonObject()) {
                JsonObject val = obj.getAsJsonObject("value");
                String tpl = optString(val, "template");
                if (tpl == null || tpl.isEmpty() || "the_vault:empty".equals(tpl)) {
                    emptyWeight[0] += childScale;
                    continue;
                }
                int lockMin = roomLevelLocks.getOrDefault(tpl, 0);
                int effectiveMin = Math.max(inheritedMinLvl, lockMin);
                if (enforceRoomLevelLocks && effectiveMin > vaultLevel) continue;
                List<String> leafPals = parseStringList(val.get("palettes"));
                if (leafPals.isEmpty()) leafPals = parseStringList(obj.get("palettes"));
                // Leaf palettes run first, followed by inherited outer reference palettes
                List<String> mergedPals = mergePalettes(leafPals, inheritedPalettes);
                LeafKey lk = new LeafKey(tpl, mergedPals);
                double[] existing = out.get(lk);
                if (existing == null) {
                    out.put(lk, new double[]{childScale, effectiveMin, inheritedMaxLvl});
                } else {
                    existing[0] += childScale;
                    existing[1] = Math.min(existing[1], effectiveMin);
                }
            }
        }
    }

    private static boolean passesConditions(JsonObject obj, int vaultLevel) {
        int[] range = extractLevelCondition(obj);
        if (range[0] > 0 && vaultLevel < range[0]) return false;
        if (range[1] >= 0 && vaultLevel > range[1]) return false;
        return true;
    }

    private static int[] extractLevelCondition(JsonObject obj) {
        int min = 0;
        int max = -1;
        if (obj.has("conditions") && obj.get("conditions").isJsonArray()) {
            for (JsonElement ce : obj.getAsJsonArray("conditions")) {
                if (!ce.isJsonObject()) continue;
                JsonObject co = ce.getAsJsonObject();
                if ("level".equals(optString(co, "type"))) {
                    if (co.has("min")) min = Math.max(min, co.get("min").getAsInt());
                    if (co.has("max")) {
                        int m = co.get("max").getAsInt();
                        if (m >= 0) max = (max < 0) ? m : Math.min(max, m);
                    }
                }
            }
        }
        return new int[]{min, max};
    }

    private static List<String> mergePalettes(List<String> first, List<String> second) {
        if (first.isEmpty()) return second;
        if (second.isEmpty()) return first;
        List<String> merged = new ArrayList<>(first.size() + second.size());
        merged.addAll(first);
        merged.addAll(second);
        return Collections.unmodifiableList(merged);
    }

    private static List<String> parseStringList(JsonElement el) {
        if (el == null || !el.isJsonArray()) return Collections.emptyList();
        JsonArray arr = el.getAsJsonArray();
        if (arr.isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>(arr.size());
        for (JsonElement e : arr) {
            if (e.isJsonPrimitive()) out.add(e.getAsString());
        }
        return Collections.unmodifiableList(out);
    }

    private void scanAllStructuresParallel(Consumer<String> progressCallback) {
        List<TemplateMeta> toScan = new ArrayList<>();
        for (TemplateMeta tm : templates.values()) {
            if ("structure".equals(tm.type()) && tm.nbtPath() != null && Files.exists(tm.nbtPath())) {
                toScan.add(tm);
            }
        }
        progress(progressCallback, "正在扫描宝库房间建筑 (0 / " + toScan.size() + ")...");
        int threads = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors()));
        ExecutorService exec = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "VRF-NBT-Scanner");
            t.setDaemon(true);
            return t;
        });
        try {
            List<Future<?>> futures = new ArrayList<>(toScan.size());
            final int total = toScan.size();
            final java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger();
            for (TemplateMeta tm : toScan) {
                futures.add(exec.submit(() -> {
                    try {
                        StructureSummary summary = FastNbtReader.scanStructureSummary(tm.nbtPath());
                        structureSummaries.put(tm.id(), summary);
                    } catch (Exception ex) {
                        failedStructureScans.incrementAndGet();
                        System.err.println("[VRF] Failed scanning " + tm.id() + " (" + tm.nbtPath() + "): " + ex);
                    }
                    int d = done.incrementAndGet();
                    if (d % 150 == 0 || d == total) {
                        progress(progressCallback, "正在扫描宝库房间建筑 (" + d + " / " + total + ")...");
                    }
                }));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (ExecutionException ignored) {
                }
            }
        } finally {
            exec.shutdownNow();
        }
    }

    private void loadThemesRegistry(Map<String, String[]> augmentInfo) throws IOException {
        Path path = genDir.resolve("themes.json");
        if (!Files.exists(path)) return;
        try (Reader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            JsonObject obj = JsonParser.parseReader(r).getAsJsonObject();
            JsonArray keys = obj.getAsJsonArray("keys");
            if (keys == null) return;
            for (JsonElement el : keys) {
                if (!el.isJsonObject()) continue;
                JsonObject k = el.getAsJsonObject();
                String id = optString(k, "id");
                String name = optString(k, "name");
                int color = k.has("color") ? k.get("color").getAsInt() : 0x8899AA;
                String rel = optString(k, "1.0");
                if (id == null || rel == null) continue;
                Path jsonPath = resolveGenPath(rel);
                ThemeType type = classifyThemeType(id, rel);
                String[] extra = augmentInfo.getOrDefault(id, new String[]{"", ""});
                themeMetas.put(id, new ThemeMeta(id, name != null ? name : id, color, jsonPath, type, extra[0], extra[1]));
            }
        }
    }

    private void parseThemeDefinition(ThemeMeta tm) {
        if (tm.jsonPath() == null || !Files.exists(tm.jsonPath())) return;
        try (Reader r = Files.newBufferedReader(tm.jsonPath(), StandardCharsets.UTF_8)) {
            JsonObject obj = JsonParser.parseReader(r).getAsJsonObject();
            String rawType = optString(obj, "type");
            if (rawType == null) rawType = "classic_vault";
            themes.put(tm.id(), new ThemeDefinition(
                    tm,
                    rawType,
                    optString(obj, "starts"),
                    optString(obj, "tunnels"),
                    optString(obj, "rooms"),
                    optString(obj, "common_rooms"),
                    optString(obj, "challenge_rooms"),
                    optString(obj, "omega_rooms")
            ));
        } catch (IOException | JsonParseException ignored) {
        }
    }

    private void loadTemplatesRegistry() throws IOException {
        Path path = genDir.resolve("templates.json");
        if (!Files.exists(path)) return;
        try (Reader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            JsonObject obj = JsonParser.parseReader(r).getAsJsonObject();
            JsonArray keys = obj.getAsJsonArray("keys");
            if (keys == null) return;
            for (JsonElement el : keys) {
                if (!el.isJsonObject()) continue;
                JsonObject k = el.getAsJsonObject();
                String id = optString(k, "id");
                String name = optString(k, "name");
                JsonElement v = k.get("1.0");
                if (id == null || v == null || !v.isJsonObject()) continue;
                JsonObject vo = v.getAsJsonObject();
                String type = optString(vo, "type");
                String p = optString(vo, "path");
                Path nbtPath = p != null ? resolveGenPath(p) : null;
                templates.putIfAbsent(id, new TemplateMeta(id, name != null ? name : id, type != null ? type : "empty", nbtPath));
            }
        }
    }

    private void loadSimpleRegistry(String filename, Map<String, RegistryEntry> target) throws IOException {
        Path path = genDir.resolve(filename);
        if (!Files.exists(path)) return;
        try (Reader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            JsonObject obj = JsonParser.parseReader(r).getAsJsonObject();
            JsonArray keys = obj.getAsJsonArray("keys");
            if (keys == null) return;
            for (JsonElement el : keys) {
                if (!el.isJsonObject()) continue;
                JsonObject k = el.getAsJsonObject();
                String id = optString(k, "id");
                String name = optString(k, "name");
                String rel = optString(k, "1.0");
                if (id == null || rel == null) continue;
                target.put(id, new RegistryEntry(id, name != null ? name : id, resolveGenPath(rel)));
            }
        }
    }

    private void loadRoomLevelLocks() {
        Path path = genDir.resolve("room_level_lock.json");
        if (!Files.exists(path)) return;
        try (Reader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            JsonObject obj = JsonParser.parseReader(r).getAsJsonObject();
            JsonObject bl = obj.getAsJsonObject("levelBlacklist");
            if (bl == null) return;
            for (Map.Entry<String, JsonElement> e : bl.entrySet()) {
                int minLvl;
                try {
                    minLvl = Integer.parseInt(e.getKey());
                } catch (NumberFormatException ex) {
                    continue;
                }
                if (!e.getValue().isJsonArray()) continue;
                for (JsonElement roomEl : e.getValue().getAsJsonArray()) {
                    if (roomEl.isJsonPrimitive()) {
                        String tplId = roomEl.getAsString();
                        roomLevelLocks.merge(tplId, minLvl, Math::max);
                    }
                }
            }
        } catch (IOException | JsonParseException ignored) {
        }
    }

    /**
     * Reads optional augment.json + theme_augment_lore.json to enrich themes with series & perk notes.
     */
    private Map<String, String[]> loadThemeAugmentLore(Path vaultConfigDir) {
        Map<String, String[]> out = new HashMap<>();
        if (vaultConfigDir == null) return out;
        Path augmentPath = vaultConfigDir.resolve("augment.json");
        Path lorePath = vaultConfigDir.resolve("theme_augment_lore.json");
        if (!Files.exists(augmentPath) || !Files.exists(lorePath)) return out;
        try {
            Map<String, String> seriesPerk = new HashMap<>();
            try (Reader r = Files.newBufferedReader(lorePath, StandardCharsets.UTF_8)) {
                JsonObject obj = JsonParser.parseReader(r).getAsJsonObject();
                JsonObject seriesObj = obj.getAsJsonObject("series");
                if (seriesObj != null) {
                    for (Map.Entry<String, JsonElement> e : seriesObj.entrySet()) {
                        if (!e.getValue().isJsonObject()) continue;
                        JsonObject so = e.getValue().getAsJsonObject();
                        String perk = optString(so, "perk");
                        if (perk != null) seriesPerk.put(e.getKey(), perk);
                    }
                }
            }
            try (Reader r = Files.newBufferedReader(augmentPath, StandardCharsets.UTF_8)) {
                JsonObject obj = JsonParser.parseReader(r).getAsJsonObject();
                JsonObject drops = obj.getAsJsonObject("drops");
                if (drops != null) {
                    for (Map.Entry<String, JsonElement> e : drops.entrySet()) {
                        if (!e.getValue().isJsonObject()) continue;
                        for (String key : e.getValue().getAsJsonObject().keySet()) {
                            int idx = key.indexOf("series:\"");
                            if (idx >= 0) {
                                int end = key.indexOf('"', idx + 8);
                                if (end > idx + 8) {
                                    String series = key.substring(idx + 8, end);
                                    out.put(e.getKey(), new String[]{series, seriesPerk.getOrDefault(series, "")});
                                }
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private Path resolveGenPath(String registryRelPath) {
        String p = registryRelPath.replace('\\', '/');
        String prefix = "config/the_vault/gen/";
        if (p.startsWith(prefix)) {
            p = p.substring(prefix.length());
        }
        return genDir.resolve(p);
    }

    private static ThemeType classifyThemeType(String id, String rel) {
        String lower = id.toLowerCase(Locale.ROOT);
        if (lower.contains("diy_vault")) return ThemeType.DIY;
        if (lower.contains("raw_vault")) return ThemeType.RAW;
        if (lower.contains("raid_vault")) return ThemeType.RAID;
        if (lower.contains("greed") || (rel != null && rel.contains("/greed/"))) return ThemeType.GREED;
        if (lower.contains("herald") || lower.contains("intermediary")) return ThemeType.SPECIAL;
        return ThemeType.CLASSIC;
    }

    private String computeStructureFingerprint() {
        long count = 0;
        long totalSize = 0;
        long maxMtime = 0;
        for (TemplateMeta tm : templates.values()) {
            if ("structure".equals(tm.type()) && tm.nbtPath() != null) {
                try {
                    if (Files.exists(tm.nbtPath())) {
                        count++;
                        totalSize += Files.size(tm.nbtPath());
                        long mt = Files.getLastModifiedTime(tm.nbtPath()).toMillis();
                        if (mt > maxMtime) maxMtime = mt;
                    }
                } catch (IOException ignored) {
                }
            }
        }
        return "v1|" + count + "|" + totalSize + "|" + maxMtime;
    }

    private boolean tryLoadStructureCache(Path cacheFile, String expectedFingerprint) {
        if (!Files.exists(cacheFile)) return false;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(cacheFile), 65536))) {
            String fp = in.readUTF();
            if (!expectedFingerprint.equals(fp)) return false;
            int n = in.readInt();
            for (int i = 0; i < n; i++) {
                String id = in.readUTF();
                int sx = in.readInt();
                int sy = in.readInt();
                int sz = in.readInt();
                int solid = in.readInt();
                int bCount = in.readInt();
                Map<BlockKey, BlockCountStats> blocks = new HashMap<>(bCount * 2);
                for (int j = 0; j < bCount; j++) {
                    String blockId = in.readUTF();
                    String phType = readNullableUtf(in);
                    String stateTag = in.readUTF();
                    String lootTable = readNullableUtf(in);
                    int cnt = in.readInt();
                    int minY = in.readInt();
                    int maxY = in.readInt();
                    blocks.put(new BlockKey(blockId, phType, stateTag, lootTable), new BlockCountStats(cnt, minY, maxY));
                }
                int jCount = in.readInt();
                Map<String, Integer> jigsaws = new HashMap<>(jCount * 2);
                for (int j = 0; j < jCount; j++) {
                    jigsaws.put(in.readUTF(), in.readInt());
                }
                structureSummaries.put(id, new StructureSummary(sx, sy, sz, solid, blocks, jigsaws));
            }
            return !structureSummaries.isEmpty();
        } catch (IOException e) {
            structureSummaries.clear();
            return false;
        }
    }

    private void trySaveStructureCache(Path cacheFile, String fingerprint) {
        try {
            if (cacheFile.getParent() != null) {
                Files.createDirectories(cacheFile.getParent());
            }
            Path tmp = cacheFile.resolveSibling(cacheFile.getFileName() + ".tmp");
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp), 65536))) {
                out.writeUTF(fingerprint);
                out.writeInt(structureSummaries.size());
                for (Map.Entry<String, StructureSummary> e : structureSummaries.entrySet()) {
                    out.writeUTF(e.getKey());
                    StructureSummary s = e.getValue();
                    out.writeInt(s.sizeX());
                    out.writeInt(s.sizeY());
                    out.writeInt(s.sizeZ());
                    out.writeInt(s.solidBlocks());
                    out.writeInt(s.blocks().size());
                    for (Map.Entry<BlockKey, BlockCountStats> be : s.blocks().entrySet()) {
                        BlockKey k = be.getKey();
                        BlockCountStats v = be.getValue();
                        out.writeUTF(k.blockId());
                        writeNullableUtf(out, k.placeholderType());
                        out.writeUTF(k.blockStateTag() == null ? "" : k.blockStateTag());
                        writeNullableUtf(out, k.lootTable());
                        out.writeInt(v.count());
                        out.writeInt(v.minY());
                        out.writeInt(v.maxY());
                    }
                    out.writeInt(s.jigsawPools().size());
                    for (Map.Entry<String, Integer> je : s.jigsawPools().entrySet()) {
                        out.writeUTF(je.getKey());
                        out.writeInt(je.getValue());
                    }
                }
            }
            Files.move(tmp, cacheFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
        }
    }

    private static void writeNullableUtf(DataOutputStream out, String s) throws IOException {
        if (s == null) {
            out.writeBoolean(false);
        } else {
            out.writeBoolean(true);
            out.writeUTF(s);
        }
    }

    private static String readNullableUtf(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readUTF() : null;
    }

    private static String optString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : null;
    }

    private static void progress(Consumer<String> cb, String msg) {
        if (cb != null) cb.accept(msg);
    }
}
