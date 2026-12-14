package com.vaulthunter.resourcefinder.data;

import com.vaulthunter.resourcefinder.data.BlockDropMapper.DropMapping;
import com.vaulthunter.resourcefinder.data.LootTableResolver.LootDropStat;
import com.vaulthunter.resourcefinder.data.PaletteSimulator.BlockToken;
import com.vaulthunter.resourcefinder.data.PaletteSimulator.SimOutcome;
import com.vaulthunter.resourcefinder.data.VaultGenModels.*;
import com.vaulthunter.resourcefinder.data.VaultGenRepository.PoolLeaf;
import com.vaulthunter.resourcefinder.data.VaultGenRepository.ThemeDefinition;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/**
 * Ultra-fast, low-memory Vault item-to-theme-to-room index for a specific Vault level.
 * Stores direct/jigsaw/drop evaluations AND normalized chest LootTable references (~5 per room
 * instead of expanding 300+ loot items per room), resolving chest loot on demand in <1ms.
 */
public final class VaultLevelIndex {

    private static final int QUERY_CACHE_LIMIT = 64;

    private final int vaultLevel;
    private final LootTableResolver lootTableResolver;
    private final Map<String, Integer> itemIdToDense;
    private final List<ThemeSlotTable> themeTables;
    private final List<EvaluatedRoom> evalRooms; // indexed by evalRoomId
    private final Map<String, int[]> directItemToEvalRoomIds;
    private final Map<String, int[]> lootTableToEvalRoomIds;
    private final List<IndexedItemSummary> allItems;
    private final Map<String, List<ThemeItemReport>> queryCache = new ConcurrentHashMap<>();

    private record RoomEvalKey(String templateId, List<String> palettes) {}
    private record JigsawEvalKey(String poolId, List<String> roomPalettes) {}

    private record ThemeSlot(
            int evalRoomId,
            String templateId,
            String templateName,
            RoomCategory category,
            double weight,
            int minLevel,
            List<String> palettes
    ) {}

    private record ThemeSlotTable(
            ThemeMeta theme,
            int totalPoolEntries,
            List<ThemeSlot> slots,
            BitSet presentEvalRoomIds
    ) {}

    /**
     * Interned/deduplicated metadata shared across thousands of rooms.
     * When highlightBlocks only contains self (itemId), bit 4 (0x10) of sourceMask is set instead.
     */
    private record BlockMeta(
            List<String> ruleNotes,
            List<String> extraHighlightBlocks,
            List<String> highlightPlaceholders,
            List<String> viaDropBlocks
    ) {}

    /**
     * Compact Struct-of-Arrays (SoA) room evaluation (~6x smaller RAM and ~90% fewer heap objects
     * than HashMap&lt;String, BlockEval&gt;). {@code itemIds} is sorted ascending for O(log N) binary search.
     */
    private static final class EvaluatedRoom {
        static final EvaluatedRoom EMPTY = new EvaluatedRoom(
                new int[0], null, null, null, null, null, null, null, null, null, null, null,
                new String[0], null, null);

        final int[] itemIds;
        final float[] directRaw;
        final float[] directExp;
        final float[] directProb;
        final float[] jigsawExp;   // nullable if room has no jigsaw items
        final float[] jigsawProb;  // nullable if room has no jigsaw items
        final float[] dropExp;     // nullable if room has no drop items
        final float[] dropProb;    // nullable if room has no drop items
        final short[] minY;
        final short[] maxY;
        final byte[] sourceMask;   // bit 0=ROOM_BLOCK, 1=JIGSAW, 3=DROP, 4=HIGHLIGHT_SELF
        final BlockMeta[] metas;   // nullable per-entry (shared interned references)

        final String[] chestTableIds;
        final float[] chestExp;
        final float[] chestProb;

        EvaluatedRoom(
                int[] itemIds,
                float[] directRaw, float[] directExp, float[] directProb,
                float[] jigsawExp, float[] jigsawProb,
                float[] dropExp, float[] dropProb,
                short[] minY, short[] maxY,
                byte[] sourceMask, BlockMeta[] metas,
                String[] chestTableIds, float[] chestExp, float[] chestProb
        ) {
            this.itemIds = itemIds;
            this.directRaw = directRaw;
            this.directExp = directExp;
            this.directProb = directProb;
            this.jigsawExp = jigsawExp;
            this.jigsawProb = jigsawProb;
            this.dropExp = dropExp;
            this.dropProb = dropProb;
            this.minY = minY;
            this.maxY = maxY;
            this.sourceMask = sourceMask;
            this.metas = metas;
            this.chestTableIds = chestTableIds;
            this.chestExp = chestExp;
            this.chestProb = chestProb;
        }

        boolean isEmpty() {
            return itemIds.length == 0 && chestTableIds.length == 0;
        }

        int findItemSlot(int denseItemId) {
            if (denseItemId < 0 || itemIds.length == 0) return -1;
            int idx = Arrays.binarySearch(itemIds, denseItemId);
            return idx >= 0 ? idx : -1;
        }
    }

    /** Thread-safe dense item dictionary used during parallel room evaluation. */
    private static final class ItemDict {
        private final ConcurrentHashMap<String, Integer> map = new ConcurrentHashMap<>(4096);
        private final List<String> list = new ArrayList<>(4096);

        int getOrAssign(String itemId) {
            Integer existing = map.get(itemId);
            if (existing != null) return existing;
            synchronized (this) {
                Integer again = map.get(itemId);
                if (again != null) return again;
                int id = list.size();
                String interned = itemId.intern();
                list.add(interned);
                map.put(interned, id);
                return id;
            }
        }

        synchronized String[] snapshotIdToItem() {
            return list.toArray(String[]::new);
        }

        Map<String, Integer> unmodifiableMap() {
            return Collections.unmodifiableMap(new HashMap<>(map));
        }
    }

    /**
     * Memoized per-single-jigsaw-slot summary for (jPoolId, roomPalettes) at vaultLevel.
     * Stores normalized lootTableIds instead of expanded loot items -> ~100x smaller & faster!
     */
    private record JigsawPoolSlotSummary(
            Map<String, float[]> blockPerSlot,      // itemId -> [expPerSlot, probHitPerSlot]
            Map<String, float[]> dropPerSlot,
            Map<String, String[]> dropViaBlocks,
            Map<String, float[]> chestTablePerSlot  // lootTableId -> [expContainersPerSlot, probHitContainerPerSlot]
    ) {
        static final JigsawPoolSlotSummary EMPTY = new JigsawPoolSlotSummary(
                Map.of(), Map.of(), Map.of(), Map.of());
    }

    private VaultLevelIndex(
            int vaultLevel,
            LootTableResolver lootTableResolver,
            Map<String, Integer> itemIdToDense,
            List<ThemeSlotTable> themeTables,
            List<EvaluatedRoom> evalRooms,
            Map<String, int[]> directItemToEvalRoomIds,
            Map<String, int[]> lootTableToEvalRoomIds,
            List<IndexedItemSummary> allItems
    ) {
        this.vaultLevel = vaultLevel;
        this.lootTableResolver = lootTableResolver;
        this.itemIdToDense = itemIdToDense;
        this.themeTables = themeTables;
        this.evalRooms = evalRooms;
        this.directItemToEvalRoomIds = directItemToEvalRoomIds;
        this.lootTableToEvalRoomIds = lootTableToEvalRoomIds;
        this.allItems = allItems;
    }

    public int getVaultLevel() {
        return vaultLevel;
    }

    public List<IndexedItemSummary> getAllItems() {
        return allItems;
    }

    public boolean hasItem(String itemId) {
        if (itemId == null) return false;
        if (directItemToEvalRoomIds.containsKey(itemId)) return true;
        Map<String, LootDropStat> tables = lootTableResolver.getTablesForItem(itemId);
        for (String lt : tables.keySet()) {
            if (lootTableToEvalRoomIds.containsKey(lt)) return true;
        }
        return false;
    }

    /**
     * Resolves full per-theme & per-room breakdown for any item (direct blocks + jigsaw + drops + chest loot) in <1ms.
     */
    public List<ThemeItemReport> getThemesForItem(String itemId) {
        if (itemId == null) return Collections.emptyList();
        List<ThemeItemReport> cached = queryCache.get(itemId);
        if (cached != null) return cached;

        int[] directIds = directItemToEvalRoomIds.get(itemId);
        Map<String, LootDropStat> itemLootTables = lootTableResolver.getTablesForItem(itemId);

        BitSet matchBits = new BitSet();
        if (directIds != null) {
            for (int id : directIds) matchBits.set(id);
        }
        if (!itemLootTables.isEmpty()) {
            for (String lt : itemLootTables.keySet()) {
                int[] ltRooms = lootTableToEvalRoomIds.get(lt);
                if (ltRooms != null) {
                    for (int id : ltRooms) matchBits.set(id);
                }
            }
        }
        if (matchBits.isEmpty()) return Collections.emptyList();

        int denseItemId = itemIdToDense.getOrDefault(itemId, -1);
        List<ThemeItemReport> reports = new ArrayList<>();
        Set<SourceKind> allKinds = EnumSet.allOf(SourceKind.class);

        for (ThemeSlotTable tt : themeTables) {
            if (!tt.presentEvalRoomIds().intersects(matchBits)) continue;
            List<RoomItemMatch> rawMatches = new ArrayList<>();
            double slotHitSum = 0.0;
            double expSlotSum = 0.0;

            for (ThemeSlot slot : tt.slots()) {
                if (!matchBits.get(slot.evalRoomId())) continue;
                EvaluatedRoom room = evalRooms.get(slot.evalRoomId());
                RoomItemMatch match = materializeRoomMatch(slot, room, itemId, denseItemId, itemLootTables);
                if (match == null) continue;
                rawMatches.add(match);
                slotHitSum += slot.weight() * match.presentProbFor(allKinds);
                expSlotSum += slot.weight() * match.expectedCountFor(allKinds);
            }
            if (rawMatches.isEmpty()) continue;

            List<RoomItemMatch> merged = mergeDuplicateRoomTemplates(rawMatches);
            merged.sort((a, b) -> {
                double ea = a.roomWeight() * a.expectedCountFor(allKinds);
                double eb = b.roomWeight() * b.expectedCountFor(allKinds);
                int cmp = Double.compare(eb, ea);
                if (cmp != 0) return cmp;
                return Double.compare(b.directExpectedCount(), a.directExpectedCount());
            });
            reports.add(new ThemeItemReport(
                    tt.theme(),
                    tt.totalPoolEntries(),
                    Collections.unmodifiableList(merged),
                    Math.min(1.0, slotHitSum),
                    expSlotSum
            ));
        }

        reports.sort((a, b) -> {
            int cmp = Double.compare(b.allSourcesExpectedPerSlot(), a.allSourcesExpectedPerSlot());
            if (cmp != 0) return cmp;
            return Double.compare(b.allSourcesSlotHitProb(), a.allSourcesSlotHitProb());
        });

        List<ThemeItemReport> result = Collections.unmodifiableList(reports);
        if (queryCache.size() >= QUERY_CACHE_LIMIT) {
            queryCache.clear();
        }
        queryCache.put(itemId, result);
        return result;
    }

    private static RoomItemMatch materializeRoomMatch(
            ThemeSlot slot,
            EvaluatedRoom room,
            String itemId,
            int denseItemId,
            Map<String, LootDropStat> itemLootTables
    ) {
        int bIdx = room.findItemSlot(denseItemId);

        double chestExp = 0.0;
        double chestMiss = 1.0;
        String firstChestNote = null;
        if (!itemLootTables.isEmpty() && room.chestTableIds.length > 0) {
            for (int ci = 0; ci < room.chestTableIds.length; ci++) {
                String ltId = room.chestTableIds[ci];
                LootDropStat ds = itemLootTables.get(ltId);
                if (ds == null) continue;
                double expCont = room.chestExp[ci];
                double probCont = room.chestProb[ci];
                double exp = expCont * ds.expectedPerContainer();
                double pHit = chestHitProb(expCont, probCont, ds.probAtLeastOnePerContainer());
                if (exp > 1e-6 || pHit > 1e-6) {
                    chestExp += exp;
                    chestMiss *= Math.max(0.0, 1.0 - pHit);
                    if (firstChestNote == null) {
                        firstChestNote = "chest|" + shortId(ltId);
                    }
                }
            }
        }
        double chestProb = Math.max(0.0, Math.min(1.0, 1.0 - chestMiss));

        if (bIdx < 0 && chestExp <= 1e-6 && chestProb <= 1e-6) {
            return null;
        }

        if (bIdx < 0) {
            return new RoomItemMatch(
                    slot.templateId(),
                    slot.templateName(),
                    slot.category(),
                    slot.weight(),
                    0, 0, 0, 0,
                    0, 0,
                    chestExp, chestProb,
                    0, 0,
                    -1, -1,
                    slot.minLevel(),
                    Set.of(SourceKind.CHEST_LOOT),
                    firstChestNote == null ? List.of() : List.of(firstChestNote),
                    Set.of(), Set.of(), Set.of(),
                    slot.palettes()
            );
        }

        byte mask = room.sourceMask[bIdx];
        EnumSet<SourceKind> sources = EnumSet.noneOf(SourceKind.class);
        if ((mask & 1) != 0) sources.add(SourceKind.ROOM_BLOCK);
        if ((mask & 2) != 0) sources.add(SourceKind.JIGSAW_DECOR);
        if (chestExp > 1e-6 || chestProb > 1e-6) sources.add(SourceKind.CHEST_LOOT);
        if ((mask & 8) != 0) sources.add(SourceKind.BLOCK_DROP);

        BlockMeta meta = room.metas != null ? room.metas[bIdx] : null;
        List<String> metaNotes = meta != null ? meta.ruleNotes() : List.of();
        List<String> notes;
        if (metaNotes.isEmpty() && firstChestNote == null) {
            notes = List.of();
        } else if (firstChestNote == null) {
            notes = metaNotes;
        } else if (metaNotes.isEmpty()) {
            notes = List.of(firstChestNote);
        } else {
            List<String> combined = new ArrayList<>(metaNotes.size() + 1);
            combined.addAll(metaNotes);
            if (combined.size() < 4) combined.add(firstChestNote);
            notes = Collections.unmodifiableList(combined);
        }

        Set<String> hlBlocks;
        boolean hlSelf = (mask & 16) != 0;
        List<String> extraHl = meta != null ? meta.extraHighlightBlocks() : List.of();
        if (hlSelf && extraHl.isEmpty()) {
            hlBlocks = Set.of(itemId);
        } else if (!hlSelf && extraHl.isEmpty()) {
            hlBlocks = Set.of();
        } else if (!hlSelf) {
            hlBlocks = new LinkedHashSet<>(extraHl);
        } else {
            LinkedHashSet<String> tmp = new LinkedHashSet<>(extraHl.size() + 1);
            tmp.add(itemId);
            tmp.addAll(extraHl);
            hlBlocks = Collections.unmodifiableSet(tmp);
        }

        Set<String> hlPh = (meta == null || meta.highlightPlaceholders().isEmpty())
                ? Set.of() : Set.copyOf(meta.highlightPlaceholders());
        Set<String> viaDrops = (meta == null || meta.viaDropBlocks().isEmpty())
                ? Set.of() : Set.copyOf(meta.viaDropBlocks());

        float dRaw = room.directRaw[bIdx];
        float dExp = room.directExp[bIdx];
        float dProb = room.directProb[bIdx];
        float jExp = room.jigsawExp != null ? room.jigsawExp[bIdx] : 0.0f;
        float jProb = room.jigsawProb != null ? room.jigsawProb[bIdx] : 0.0f;
        float drExp = room.dropExp != null ? room.dropExp[bIdx] : 0.0f;
        float drProb = room.dropProb != null ? room.dropProb[bIdx] : 0.0f;

        double retention = dRaw > 0 ? Math.min(1.0, dExp / dRaw) : 0.0;
        return new RoomItemMatch(
                slot.templateId(),
                slot.templateName(),
                slot.category(),
                slot.weight(),
                dRaw,
                retention,
                dExp,
                dProb,
                jExp,
                jProb,
                chestExp,
                chestProb,
                drExp,
                drProb,
                room.minY[bIdx],
                room.maxY[bIdx],
                slot.minLevel(),
                Collections.unmodifiableSet(sources),
                notes,
                hlBlocks,
                hlPh,
                viaDrops,
                slot.palettes()
        );
    }

    private static double chestHitProb(double expectedContainers, double probAnyContainer, double probItemPerContainer) {
        if (expectedContainers <= 0 || probAnyContainer <= 0 || probItemPerContainer <= 0) return 0.0;
        double condCount = Math.max(1.0, expectedContainers / Math.max(1e-9, probAnyContainer));
        double pGivenContainer = 1.0 - Math.pow(Math.max(0.0, 1.0 - probItemPerContainer), condCount);
        return Math.max(0.0, Math.min(1.0, probAnyContainer * pGivenContainer));
    }

    private record ExpandedTheme(ThemeDefinition td, List<WeightedRoomSlot> rawSlots) {}

    public static VaultLevelIndex build(VaultGenRepository repo, int vaultLevel) {
        return build(repo, vaultLevel, () -> false);
    }

    /**
     * Builds the full item-to-theme-to-room index for {@code vaultLevel}, evaluating unique rooms in parallel.
     * Returns {@code null} promptly if {@code shouldCancel} becomes true (e.g. player switched to another level).
     */
    public static VaultLevelIndex build(VaultGenRepository repo, int vaultLevel, BooleanSupplier shouldCancel) {
        BooleanSupplier cancelled = shouldCancel != null ? shouldCancel : () -> false;
        LootTableResolver lootRes = repo.getLootTableResolver();

        // Phase 1: Expand all theme pools & collect unique (templateId, palettes) room keys
        List<ExpandedTheme> expandedThemes = new ArrayList<>();
        Map<RoomEvalKey, Integer> evalKeyToId = new HashMap<>();
        List<RoomEvalKey> uniqueKeys = new ArrayList<>();

        for (ThemeDefinition td : repo.getThemes().values()) {
            if (cancelled.getAsBoolean()) return null;
            List<WeightedRoomSlot> rawSlots = expandThemeRooms(repo, td, vaultLevel);
            if (rawSlots.isEmpty()) continue;
            expandedThemes.add(new ExpandedTheme(td, rawSlots));
            for (WeightedRoomSlot rs : rawSlots) {
                RoomEvalKey key = new RoomEvalKey(rs.templateId(), rs.palettes());
                if (!evalKeyToId.containsKey(key)) {
                    evalKeyToId.put(key, uniqueKeys.size());
                    uniqueKeys.add(key);
                }
            }
        }

        // Phase 2: Evaluate unique rooms in parallel into compact SoA structures
        int totalUnique = uniqueKeys.size();
        EvaluatedRoom[] evalArr = new EvaluatedRoom[totalUnique];
        ConcurrentHashMap<JigsawEvalKey, JigsawPoolSlotSummary> jigsawCache = new ConcurrentHashMap<>();
        ItemDict itemDict = new ItemDict();
        ConcurrentHashMap<BlockMeta, BlockMeta> metaPool = new ConcurrentHashMap<>(512);

        try {
            int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));
            if (threads <= 1 || totalUnique < 32) {
                for (int i = 0; i < totalUnique; i++) {
                    if (cancelled.getAsBoolean()) return null;
                    RoomEvalKey k = uniqueKeys.get(i);
                    evalArr[i] = evaluateRoom(repo, k.templateId(), k.palettes(), vaultLevel, jigsawCache, itemDict, metaPool);
                }
            } else {
                AtomicInteger cursor = new AtomicInteger(0);
                ExecutorService pool = Executors.newFixedThreadPool(threads, r -> {
                    Thread t = new Thread(r, "VRF-Level-Worker");
                    t.setDaemon(true);
                    return t;
                });
                try {
                    List<Future<?>> futures = new ArrayList<>(threads);
                    for (int t = 0; t < threads; t++) {
                        futures.add(pool.submit(() -> {
                            while (!cancelled.getAsBoolean()) {
                                int idx = cursor.getAndIncrement();
                                if (idx >= totalUnique) break;
                                RoomEvalKey k = uniqueKeys.get(idx);
                                evalArr[idx] = evaluateRoom(repo, k.templateId(), k.palettes(), vaultLevel, jigsawCache, itemDict, metaPool);
                            }
                        }));
                    }
                    for (Future<?> f : futures) {
                        try {
                            f.get();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return null;
                        } catch (ExecutionException e) {
                            Throwable cause = e.getCause();
                            if (cause instanceof RuntimeException re) throw re;
                            throw new RuntimeException(cause);
                        }
                    }
                } finally {
                    pool.shutdownNow();
                }
                if (cancelled.getAsBoolean()) return null;
            }
        } finally {
            // Release transient caches immediately after building or cancelling
            repo.getPaletteSimulator().clearCache();
            jigsawCache.clear();
            metaPool.clear();
        }

        String[] idToItem = itemDict.snapshotIdToItem();
        List<EvaluatedRoom> evalRooms = new ArrayList<>(totalUnique);
        for (int i = 0; i < totalUnique; i++) {
            evalRooms.add(evalArr[i] != null ? evalArr[i] : EvaluatedRoom.EMPTY);
        }

        // Phase 3: Assemble theme tables & global item summaries
        List<ThemeSlotTable> themeTables = new ArrayList<>(expandedThemes.size());
        Map<String, ItemGlobalAcc> globalAcc = new HashMap<>();

        for (ExpandedTheme et : expandedThemes) {
            if (cancelled.getAsBoolean()) return null;
            ThemeDefinition td = et.td();
            List<WeightedRoomSlot> rawSlots = et.rawSlots();

            List<ThemeSlot> slots = new ArrayList<>(rawSlots.size());
            BitSet presentIds = new BitSet();
            Map<String, double[]> themeItemTotals = new HashMap<>();
            Map<String, double[]> themeLootTableTotals = new HashMap<>(); // ltId -> [weightedExpContainers, weightedProb]
            Map<String, Set<String>> themeLootTableTemplates = new HashMap<>();

            for (WeightedRoomSlot rs : rawSlots) {
                RoomEvalKey key = new RoomEvalKey(rs.templateId(), rs.palettes());
                int evalId = evalKeyToId.get(key);
                EvaluatedRoom evalRoom = evalRooms.get(evalId);

                TemplateMeta tm = repo.getTemplate(rs.templateId());
                String tplName = tm != null ? tm.name() : rs.templateId();
                RoomCategory cat = rs.categoryOverride() != null
                        ? rs.categoryOverride()
                        : RoomCategory.fromTemplateId(rs.templateId());
                int minLvl = Math.max(rs.minLevel(), repo.getRoomMinLevel(rs.templateId()));

                slots.add(new ThemeSlot(evalId, rs.templateId(), tplName, cat, rs.weight(), minLvl, rs.palettes()));
                if (!evalRoom.isEmpty()) {
                    presentIds.set(evalId);
                    for (int bi = 0; bi < evalRoom.itemIds.length; bi++) {
                        String itemId = idToItem[evalRoom.itemIds[bi]];
                        float dProb = evalRoom.directProb[bi];
                        float jProb = evalRoom.jigsawProb != null ? evalRoom.jigsawProb[bi] : 0.0f;
                        float drProb = evalRoom.dropProb != null ? evalRoom.dropProb[bi] : 0.0f;
                        float dExp = evalRoom.directExp[bi];
                        float jExp = evalRoom.jigsawExp != null ? evalRoom.jigsawExp[bi] : 0.0f;
                        float drExp = evalRoom.dropExp != null ? evalRoom.dropExp[bi] : 0.0f;

                        double pAll = 1.0 - (1.0 - dProb) * (1.0 - jProb) * (1.0 - drProb);
                        double eAll = dExp + jExp + drExp;
                        double[] tot = themeItemTotals.computeIfAbsent(itemId, k -> new double[2]);
                        tot[0] += rs.weight() * pAll;
                        tot[1] += rs.weight() * eAll;

                        ItemGlobalAcc ga = globalAcc.computeIfAbsent(itemId, k -> new ItemGlobalAcc());
                        ga.sourceMask |= (byte) (evalRoom.sourceMask[bi] & 0x0F);
                        ga.distinctTemplates.add(rs.templateId());
                    }
                    for (int ci = 0; ci < evalRoom.chestTableIds.length; ci++) {
                        String ltId = evalRoom.chestTableIds[ci];
                        double[] tot = themeLootTableTotals.computeIfAbsent(ltId, k -> new double[2]);
                        tot[0] += rs.weight() * evalRoom.chestExp[ci];
                        tot[1] += rs.weight() * evalRoom.chestProb[ci];
                        themeLootTableTemplates.computeIfAbsent(ltId, k -> new HashSet<>()).add(rs.templateId());
                    }
                }
            }

            // Roll up theme's chest loot tables (~5-12 per theme!) into themeItemTotals once per theme
            for (Map.Entry<String, double[]> lte : themeLootTableTotals.entrySet()) {
                String ltId = lte.getKey();
                double wExpCont = lte.getValue()[0];
                double wProbCont = Math.min(1.0, lte.getValue()[1]);
                Set<String> tpls = themeLootTableTemplates.getOrDefault(ltId, Collections.emptySet());
                Map<String, LootDropStat> drops = lootRes.getLootTable(ltId);
                for (LootDropStat ds : drops.values()) {
                    String itemId = ds.itemId();
                    double[] tot = themeItemTotals.computeIfAbsent(itemId, k -> new double[2]);
                    tot[0] += wProbCont * ds.probAtLeastOnePerContainer();
                    tot[1] += wExpCont * ds.expectedPerContainer();
                    ItemGlobalAcc ga = globalAcc.computeIfAbsent(itemId, k -> new ItemGlobalAcc());
                    ga.sourceMask |= 4;
                    ga.distinctTemplates.addAll(tpls);
                }
            }

            for (Map.Entry<String, double[]> te : themeItemTotals.entrySet()) {
                ItemGlobalAcc ga = globalAcc.get(te.getKey());
                if (ga != null) {
                    ga.themeCount++;
                    double hit = Math.min(1.0, te.getValue()[0]);
                    double exp = te.getValue()[1];
                    if (hit > ga.bestHit) ga.bestHit = hit;
                    if (exp > ga.bestExp) ga.bestExp = exp;
                }
            }

            themeTables.add(new ThemeSlotTable(td.meta(), rawSlots.size(), Collections.unmodifiableList(slots), presentIds));
        }

        // Build compact int[] inverted indices (direct items + loot tables)
        Map<String, List<Integer>> tmpDirect = new HashMap<>(globalAcc.size() * 2);
        Map<String, List<Integer>> tmpLoot = new HashMap<>(64);
        for (int id = 0; id < evalRooms.size(); id++) {
            EvaluatedRoom er = evalRooms.get(id);
            for (int denseId : er.itemIds) {
                tmpDirect.computeIfAbsent(idToItem[denseId], k -> new ArrayList<>()).add(id);
            }
            for (String ltId : er.chestTableIds) {
                tmpLoot.computeIfAbsent(ltId, k -> new ArrayList<>()).add(id);
            }
        }

        Map<String, int[]> directInv = toIntArrayMap(tmpDirect);
        Map<String, int[]> lootInv = toIntArrayMap(tmpLoot);

        List<IndexedItemSummary> summaries = new ArrayList<>(globalAcc.size());
        for (Map.Entry<String, ItemGlobalAcc> e : globalAcc.entrySet()) {
            ItemGlobalAcc ga = e.getValue();
            EnumSet<SourceKind> srcs = EnumSet.noneOf(SourceKind.class);
            if ((ga.sourceMask & 1) != 0) srcs.add(SourceKind.ROOM_BLOCK);
            if ((ga.sourceMask & 2) != 0) srcs.add(SourceKind.JIGSAW_DECOR);
            if ((ga.sourceMask & 4) != 0) srcs.add(SourceKind.CHEST_LOOT);
            if ((ga.sourceMask & 8) != 0) srcs.add(SourceKind.BLOCK_DROP);
            summaries.add(new IndexedItemSummary(
                    e.getKey(),
                    ga.themeCount,
                    ga.distinctTemplates.size(),
                    ga.bestHit,
                    ga.bestExp,
                    Collections.unmodifiableSet(srcs)
            ));
        }

        summaries.sort((a, b) -> {
            boolean aBlock = a.sources().contains(SourceKind.ROOM_BLOCK) || a.sources().contains(SourceKind.JIGSAW_DECOR);
            boolean bBlock = b.sources().contains(SourceKind.ROOM_BLOCK) || b.sources().contains(SourceKind.JIGSAW_DECOR);
            if (aBlock != bBlock) return aBlock ? -1 : 1;
            int cmp = Integer.compare(b.distinctRoomCount(), a.distinctRoomCount());
            if (cmp != 0) return cmp;
            return a.itemId().compareTo(b.itemId());
        });

        return new VaultLevelIndex(
                vaultLevel,
                lootRes,
                itemDict.unmodifiableMap(),
                Collections.unmodifiableList(themeTables),
                Collections.unmodifiableList(evalRooms),
                directInv,
                lootInv,
                Collections.unmodifiableList(summaries)
        );
    }

    private static Map<String, int[]> toIntArrayMap(Map<String, List<Integer>> src) {
        Map<String, int[]> out = new HashMap<>(src.size() * 2);
        for (Map.Entry<String, List<Integer>> e : src.entrySet()) {
            List<Integer> list = e.getValue();
            int[] arr = new int[list.size()];
            for (int i = 0; i < list.size(); i++) arr[i] = list.get(i);
            out.put(e.getKey(), arr);
        }
        return Collections.unmodifiableMap(out);
    }

    private static final class ItemGlobalAcc {
        int themeCount;
        double bestHit;
        double bestExp;
        byte sourceMask;
        final Set<String> distinctTemplates = new HashSet<>();
    }

    private record WeightedRoomSlot(
            String templateId,
            List<String> palettes,
            double weight,
            int minLevel,
            RoomCategory categoryOverride
    ) {}

    private static List<WeightedRoomSlot> expandThemeRooms(VaultGenRepository repo, ThemeDefinition td, int vaultLevel) {
        List<WeightedRoomSlot> slots = new ArrayList<>();
        if ("diy_vault".equals(td.rawType())) {
            addPoolSlots(repo, td.commonRoomsPool(), 0.85, vaultLevel, RoomCategory.COMMON, slots);
            addPoolSlots(repo, td.challengeRoomsPool(), 0.10, vaultLevel, RoomCategory.CHALLENGE, slots);
            addPoolSlots(repo, td.omegaRoomsPool(), 0.05, vaultLevel, RoomCategory.OMEGA, slots);
        } else if (td.roomsPool() != null && !td.roomsPool().isEmpty()) {
            addPoolSlots(repo, td.roomsPool(), 1.0, vaultLevel, null, slots);
        }

        if (slots.isEmpty() && td.startsPool() != null && !td.startsPool().isEmpty()) {
            addPoolSlots(repo, td.startsPool(), 1.0, vaultLevel, RoomCategory.START, slots);
        }
        return slots;
    }

    private static void addPoolSlots(
            VaultGenRepository repo,
            String poolId,
            double scale,
            int vaultLevel,
            RoomCategory categoryOverride,
            List<WeightedRoomSlot> out
    ) {
        if (poolId == null || poolId.isEmpty()) return;
        List<PoolLeaf> leaves = repo.expandPool(poolId, vaultLevel, true);
        for (PoolLeaf leaf : leaves) {
            if (leaf.weight() <= 0) continue;
            out.add(new WeightedRoomSlot(
                    leaf.templateId(),
                    leaf.palettes(),
                    leaf.weight() * scale,
                    leaf.minLevel(),
                    categoryOverride
            ));
        }
    }

    private static List<RoomItemMatch> mergeDuplicateRoomTemplates(List<RoomItemMatch> list) {
        if (list.size() <= 1) return list;
        Map<String, List<RoomItemMatch>> grouped = new LinkedHashMap<>();
        for (RoomItemMatch m : list) {
            grouped.computeIfAbsent(m.templateId(), k -> new ArrayList<>()).add(m);
        }
        if (grouped.size() == list.size()) return list;

        List<RoomItemMatch> merged = new ArrayList<>(grouped.size());
        for (List<RoomItemMatch> group : grouped.values()) {
            if (group.size() == 1) {
                merged.add(group.get(0));
                continue;
            }
            double totalWeight = 0.0;
            for (RoomItemMatch m : group) totalWeight += m.roomWeight();
            if (totalWeight <= 0) totalWeight = 1.0;

            double rawSum = 0, retSum = 0, dirExpSum = 0, dirProbSum = 0;
            double jigExpSum = 0, jigProbSum = 0, chExpSum = 0, chProbSum = 0;
            double drpExpSum = 0, drpProbSum = 0;
            int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
            int minLvl = Integer.MAX_VALUE;
            EnumSet<SourceKind> sources = EnumSet.noneOf(SourceKind.class);
            LinkedHashSet<String> notes = new LinkedHashSet<>();
            LinkedHashSet<String> hlBlocks = new LinkedHashSet<>();
            LinkedHashSet<String> hlPh = new LinkedHashSet<>();
            LinkedHashSet<String> viaDrops = new LinkedHashSet<>();
            RoomItemMatch bestVariant = group.get(0);

            for (RoomItemMatch m : group) {
                double rel = m.roomWeight() / totalWeight;
                rawSum += rel * m.directRawCount();
                retSum += rel * m.directRetentionRate();
                dirExpSum += rel * m.directExpectedCount();
                dirProbSum += rel * m.directPresentProb();
                jigExpSum += rel * m.jigsawExpectedCount();
                jigProbSum += rel * m.jigsawPresentProb();
                chExpSum += rel * m.chestExpectedCount();
                chProbSum += rel * m.chestPresentProb();
                drpExpSum += rel * m.dropExpectedCount();
                drpProbSum += rel * m.dropPresentProb();
                if (m.minY() >= 0 && m.minY() < minY) minY = m.minY();
                if (m.maxY() >= 0 && m.maxY() > maxY) maxY = m.maxY();
                if (m.minLevelRequired() < minLvl) minLvl = m.minLevelRequired();
                sources.addAll(m.sources());
                for (String n : m.ruleNotes()) {
                    if (notes.size() < 4) notes.add(n);
                }
                hlBlocks.addAll(m.highlightBlocks());
                hlPh.addAll(m.highlightPlaceholders());
                viaDrops.addAll(m.viaDropBlocks());
                if (m.directExpectedCount() > bestVariant.directExpectedCount()) {
                    bestVariant = m;
                }
            }
            if (minY == Integer.MAX_VALUE) { minY = -1; maxY = -1; }

            merged.add(new RoomItemMatch(
                    bestVariant.templateId(),
                    bestVariant.templateName(),
                    bestVariant.category(),
                    totalWeight,
                    rawSum,
                    retSum,
                    dirExpSum,
                    Math.min(1.0, dirProbSum),
                    jigExpSum,
                    Math.min(1.0, jigProbSum),
                    chExpSum,
                    Math.min(1.0, chProbSum),
                    drpExpSum,
                    Math.min(1.0, drpProbSum),
                    minY,
                    maxY,
                    minLvl == Integer.MAX_VALUE ? 0 : minLvl,
                    Collections.unmodifiableSet(sources),
                    List.copyOf(notes),
                    Collections.unmodifiableSet(hlBlocks),
                    Collections.unmodifiableSet(hlPh),
                    Collections.unmodifiableSet(viaDrops),
                    bestVariant.paletteChain()
            ));
        }
        return merged;
    }

    private static JigsawPoolSlotSummary evaluateJigsawPool(
            VaultGenRepository repo,
            String jPoolId,
            List<String> roomPalettes,
            int vaultLevel
    ) {
        List<PoolLeaf> subLeaves = repo.expandPool(jPoolId, vaultLevel, false);
        if (subLeaves.isEmpty()) return JigsawPoolSlotSummary.EMPTY;

        PaletteSimulator palSim = repo.getPaletteSimulator();
        Map<String, float[]> slotBlock = new HashMap<>();
        Map<String, float[]> slotDrop = new HashMap<>();
        Map<String, LinkedHashSet<String>> dropVia = new HashMap<>();
        Map<String, float[]> slotChestTable = new HashMap<>();

        for (PoolLeaf subLeaf : subLeaves) {
            StructureSummary subSum = repo.getStructureSummary(subLeaf.templateId());
            if (subSum == null) continue;
            double wSub = subLeaf.weight();
            if (wSub <= 0) continue;

            List<String> effPals = combinePalettes(subLeaf.palettes(), roomPalettes);
            Map<String, double[]> leafBlockHits = new HashMap<>();
            Map<String, double[]> leafDropHits = new HashMap<>();
            Map<String, double[]> leafChestTables = new HashMap<>();

            for (Map.Entry<BlockKey, BlockCountStats> be : subSum.blocks().entrySet()) {
                BlockKey bKey = be.getKey();
                int c = be.getValue().count();
                if (c <= 0) continue;
                SimOutcome outcome = palSim.simulate(BlockToken.fromBlockKey(bKey), effPals, vaultLevel);
                if (outcome.distribution().isEmpty()) continue;

                for (Map.Entry<BlockToken, Double> oe : outcome.distribution().entrySet()) {
                    BlockToken outTok = oe.getKey();
                    double prob = oe.getValue();
                    if (prob <= 1e-9 || outTok.isAir()) continue;
                    double exp = c * prob;
                    double pHit = (prob >= 0.999999) ? 1.0 : (1.0 - Math.pow(1.0 - prob, c));

                    String itemId = BlockDropMapper.normalizeBlockToItemId(outTok.blockId());
                    if (itemId != null) {
                        double[] a = leafBlockHits.computeIfAbsent(itemId, k -> new double[]{0.0, 1.0});
                        a[0] += exp;
                        a[1] *= (1.0 - pHit);
                    }

                    for (DropMapping dm : BlockDropMapper.getExtraDrops(outTok.blockId())) {
                        if (dm.itemId().equals(itemId)) continue;
                        double[] a = leafDropHits.computeIfAbsent(dm.itemId(), k -> new double[]{0.0, 1.0});
                        a[0] += exp * dm.avgYield();
                        a[1] *= (1.0 - pHit);
                        dropVia.computeIfAbsent(dm.itemId(), k -> new LinkedHashSet<>()).add(outTok.blockId().intern());
                    }

                    if (outTok.lootTable() != null) {
                        String ltId = outTok.lootTable().intern();
                        double[] a = leafChestTables.computeIfAbsent(ltId, k -> new double[]{0.0, 1.0});
                        a[0] += exp;
                        a[1] *= (1.0 - pHit);
                    }
                }
            }

            for (Map.Entry<String, double[]> le : leafBlockHits.entrySet()) {
                float[] s = slotBlock.computeIfAbsent(le.getKey().intern(), k -> new float[2]);
                s[0] += (float) (wSub * le.getValue()[0]);
                s[1] += (float) (wSub * (1.0 - le.getValue()[1]));
            }
            for (Map.Entry<String, double[]> le : leafDropHits.entrySet()) {
                float[] s = slotDrop.computeIfAbsent(le.getKey().intern(), k -> new float[2]);
                s[0] += (float) (wSub * le.getValue()[0]);
                s[1] += (float) (wSub * (1.0 - le.getValue()[1]));
            }
            for (Map.Entry<String, double[]> le : leafChestTables.entrySet()) {
                float[] s = slotChestTable.computeIfAbsent(le.getKey().intern(), k -> new float[2]);
                s[0] += (float) (wSub * le.getValue()[0]);
                s[1] += (float) (wSub * (1.0 - le.getValue()[1]));
            }
        }

        Map<String, String[]> viaArrays = dropVia.isEmpty() ? Map.of() : new HashMap<>(dropVia.size() * 2);
        for (Map.Entry<String, LinkedHashSet<String>> e : dropVia.entrySet()) {
            viaArrays.put(e.getKey().intern(), e.getValue().toArray(String[]::new));
        }

        return new JigsawPoolSlotSummary(slotBlock, slotDrop, viaArrays, slotChestTable);
    }

    private static EvaluatedRoom evaluateRoom(
            VaultGenRepository repo,
            String templateId,
            List<String> roomPalettes,
            int vaultLevel,
            Map<JigsawEvalKey, JigsawPoolSlotSummary> jigsawCache,
            ItemDict itemDict,
            ConcurrentHashMap<BlockMeta, BlockMeta> metaPool
    ) {
        StructureSummary summary = repo.getStructureSummary(templateId);
        if (summary == null) return EvaluatedRoom.EMPTY;

        PaletteSimulator palSim = repo.getPaletteSimulator();
        Map<String, BlockAcc> items = new HashMap<>();
        Map<String, double[]> chestTables = new HashMap<>(); // ltId -> [expContainers, missProb]

        // 1. Direct room body blocks & placeholders
        for (Map.Entry<BlockKey, BlockCountStats> entry : summary.blocks().entrySet()) {
            BlockKey bKey = entry.getKey();
            BlockCountStats stats = entry.getValue();
            int count = stats.count();
            if (count <= 0) continue;

            SimOutcome outcome = palSim.simulate(BlockToken.fromBlockKey(bKey), roomPalettes, vaultLevel);
            if (outcome.distribution().isEmpty()) continue;

            for (Map.Entry<BlockToken, Double> oe : outcome.distribution().entrySet()) {
                BlockToken outTok = oe.getKey();
                double prob = oe.getValue();
                if (prob <= 1e-9 || outTok.isAir()) continue;

                double expected = count * prob;
                double pAtLeastOne = (prob >= 0.999999) ? 1.0 : (1.0 - Math.pow(1.0 - prob, count));

                String itemId = BlockDropMapper.normalizeBlockToItemId(outTok.blockId());
                if (itemId != null) {
                    BlockAcc ev = items.computeIfAbsent(itemId, k -> new BlockAcc());
                    ev.addDirect(count, expected, pAtLeastOne, stats.minY(), stats.maxY(), bKey, outcome.ruleNotes());
                }

                for (DropMapping dm : BlockDropMapper.getExtraDrops(outTok.blockId())) {
                    if (dm.itemId().equals(itemId)) continue;
                    BlockAcc ev = items.computeIfAbsent(dm.itemId(), k -> new BlockAcc());
                    ev.addDrop(expected * dm.avgYield(), pAtLeastOne, outTok.blockId(),
                            stats.minY(), stats.maxY(), bKey, outcome.ruleNotes());
                }

                if (outTok.lootTable() != null) {
                    String ltId = outTok.lootTable().intern();
                    double[] ct = chestTables.computeIfAbsent(ltId, k -> new double[]{0.0, 1.0});
                    ct[0] += expected;
                    ct[1] *= Math.max(0.0, 1.0 - pAtLeastOne);
                }
            }
        }

        // 2. Memoized Jigsaw sub-structures
        for (Map.Entry<String, Integer> je : summary.jigsawPools().entrySet()) {
            String jPoolId = je.getKey();
            int jCount = je.getValue();
            if (jCount <= 0) continue;

            JigsawEvalKey jKey = new JigsawEvalKey(jPoolId, roomPalettes);
            JigsawPoolSlotSummary jSum = jigsawCache.computeIfAbsent(
                    jKey, k -> evaluateJigsawPool(repo, k.poolId(), k.roomPalettes(), vaultLevel));
            if (jSum == JigsawPoolSlotSummary.EMPTY) continue;

            String shortPool = shortId(jPoolId);
            String decorNote = ("jigsaw|" + shortPool).intern();
            for (Map.Entry<String, float[]> se : jSum.blockPerSlot().entrySet()) {
                double expTotal = jCount * (double) se.getValue()[0];
                double pSlot = Math.min(1.0, se.getValue()[1]);
                double pAny = 1.0 - Math.pow(Math.max(0.0, 1.0 - pSlot), jCount);
                if (expTotal > 1e-6 || pAny > 1e-6) {
                    items.computeIfAbsent(se.getKey(), k -> new BlockAcc())
                            .addJigsaw(expTotal, pAny, decorNote);
                }
            }
            if (!jSum.dropPerSlot().isEmpty()) {
                String dropNote = ("jigsaw_drop|" + shortPool).intern();
                for (Map.Entry<String, float[]> se : jSum.dropPerSlot().entrySet()) {
                    double expTotal = jCount * (double) se.getValue()[0];
                    double pSlot = Math.min(1.0, se.getValue()[1]);
                    double pAny = 1.0 - Math.pow(Math.max(0.0, 1.0 - pSlot), jCount);
                    if (expTotal > 1e-6 || pAny > 1e-6) {
                        String[] via = jSum.dropViaBlocks().get(se.getKey());
                        items.computeIfAbsent(se.getKey(), k -> new BlockAcc())
                                .addJigsawDrop(expTotal, pAny, via, dropNote);
                    }
                }
            }
            for (Map.Entry<String, float[]> se : jSum.chestTablePerSlot().entrySet()) {
                double expCont = jCount * (double) se.getValue()[0];
                double pSlot = Math.min(1.0, se.getValue()[1]);
                double pAny = 1.0 - Math.pow(Math.max(0.0, 1.0 - pSlot), jCount);
                if (expCont > 1e-6 || pAny > 1e-6) {
                    double[] ct = chestTables.computeIfAbsent(se.getKey(), k -> new double[]{0.0, 1.0});
                    ct[0] += expCont;
                    ct[1] *= Math.max(0.0, 1.0 - pAny);
                }
            }
        }

        if (items.isEmpty() && chestTables.isEmpty()) return EvaluatedRoom.EMPTY;

        int n = items.size();
        int[] itemIds = new int[n];
        float[] directRaw = n > 0 ? new float[n] : null;
        float[] directExp = n > 0 ? new float[n] : null;
        float[] directProb = n > 0 ? new float[n] : null;
        short[] minY = n > 0 ? new short[n] : null;
        short[] maxY = n > 0 ? new short[n] : null;
        byte[] sourceMask = n > 0 ? new byte[n] : null;
        float[] jigsawExp = null;
        float[] jigsawProb = null;
        float[] dropExp = null;
        float[] dropProb = null;
        BlockMeta[] metas = null;

        if (n > 0) {
            // Sort by dense itemId ascending so binary search works in O(log N)
            record TempPair(int denseId, String itemId, BlockAcc acc) {}
            TempPair[] pairs = new TempPair[n];
            int p = 0;
            boolean anyJigsaw = false;
            boolean anyDrop = false;
            for (Map.Entry<String, BlockAcc> e : items.entrySet()) {
                BlockAcc acc = e.getValue();
                if ((acc.sourceMask & 2) != 0) anyJigsaw = true;
                if ((acc.sourceMask & 8) != 0) anyDrop = true;
                pairs[p++] = new TempPair(itemDict.getOrAssign(e.getKey()), e.getKey(), acc);
            }
            Arrays.sort(pairs, Comparator.comparingInt(TempPair::denseId));
            if (anyJigsaw) {
                jigsawExp = new float[n];
                jigsawProb = new float[n];
            }
            if (anyDrop) {
                dropExp = new float[n];
                dropProb = new float[n];
            }
            for (int i = 0; i < n; i++) {
                TempPair tp = pairs[i];
                BlockAcc acc = tp.acc();
                itemIds[i] = tp.denseId();
                directRaw[i] = (float) acc.directRawCount;
                directExp[i] = (float) acc.directExpectedCount;
                directProb[i] = (float) Math.max(0.0, Math.min(1.0, 1.0 - acc.directMissProb));
                if (anyJigsaw) {
                    jigsawExp[i] = (float) acc.jigsawExpectedCount;
                    jigsawProb[i] = (float) Math.max(0.0, Math.min(1.0, 1.0 - acc.jigsawMissProb));
                }
                if (anyDrop) {
                    dropExp[i] = (float) acc.dropExpectedCount;
                    dropProb[i] = (float) Math.max(0.0, Math.min(1.0, 1.0 - acc.dropMissProb));
                }
                minY[i] = (acc.minY == Integer.MAX_VALUE) ? (short) -1 : (short) acc.minY;
                maxY[i] = (acc.maxY == Integer.MIN_VALUE) ? (short) -1 : (short) acc.maxY;

                byte m = acc.sourceMask;
                List<String> extraHl = List.of();
                if (acc.hlBlocks != null && !acc.hlBlocks.isEmpty()) {
                    if (acc.hlBlocks.contains(tp.itemId())) {
                        m |= 16; // HIGHLIGHT_SELF
                        if (acc.hlBlocks.size() > 1) {
                            List<String> rest = new ArrayList<>(acc.hlBlocks.size() - 1);
                            for (String b : acc.hlBlocks) {
                                if (!b.equals(tp.itemId())) rest.add(b);
                            }
                            extraHl = List.copyOf(rest);
                        }
                    } else {
                        extraHl = List.copyOf(acc.hlBlocks);
                    }
                }
                sourceMask[i] = m;

                List<String> notesList = (acc.notes == null || acc.notes.isEmpty()) ? List.of() : List.copyOf(acc.notes);
                List<String> phList = (acc.hlPlaceholders == null || acc.hlPlaceholders.isEmpty()) ? List.of() : List.copyOf(acc.hlPlaceholders);
                List<String> viaList = (acc.viaDrops == null || acc.viaDrops.isEmpty()) ? List.of() : List.copyOf(acc.viaDrops);
                if (!notesList.isEmpty() || !extraHl.isEmpty() || !phList.isEmpty() || !viaList.isEmpty()) {
                    if (metas == null) metas = new BlockMeta[n];
                    BlockMeta candidate = new BlockMeta(notesList, extraHl, phList, viaList);
                    metas[i] = metaPool.computeIfAbsent(candidate, k -> k);
                }
            }
        }

        int cn = chestTables.size();
        String[] chestIds = cn > 0 ? new String[cn] : new String[0];
        float[] chestExpArr = cn > 0 ? new float[cn] : null;
        float[] chestProbArr = cn > 0 ? new float[cn] : null;
        int ci = 0;
        for (Map.Entry<String, double[]> e : chestTables.entrySet()) {
            chestIds[ci] = e.getKey();
            chestExpArr[ci] = (float) e.getValue()[0];
            chestProbArr[ci] = (float) Math.max(0.0, Math.min(1.0, 1.0 - e.getValue()[1]));
            ci++;
        }

        return new EvaluatedRoom(
                itemIds, directRaw, directExp, directProb,
                jigsawExp, jigsawProb, dropExp, dropProb,
                minY, maxY, sourceMask, metas,
                chestIds, chestExpArr, chestProbArr
        );
    }

    private static List<String> combinePalettes(List<String> subPals, List<String> parentPals) {
        if (subPals.isEmpty()) return parentPals;
        if (parentPals.isEmpty()) return subPals;
        List<String> out = new ArrayList<>(subPals.size() + parentPals.size());
        out.addAll(subPals);
        out.addAll(parentPals);
        return Collections.unmodifiableList(out);
    }

    private static String shortId(String id) {
        if (id == null) return "";
        int colon = id.indexOf(':');
        String s = colon >= 0 ? id.substring(colon + 1) : id;
        if (s.startsWith("vault/decor/")) return s.substring("vault/decor/".length());
        return s;
    }

    private static final class BlockAcc {
        double directRawCount, directExpectedCount, directMissProb = 1.0;
        double jigsawExpectedCount, jigsawMissProb = 1.0;
        double dropExpectedCount, dropMissProb = 1.0;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        byte sourceMask = 0;
        LinkedHashSet<String> notes;
        LinkedHashSet<String> hlBlocks;
        LinkedHashSet<String> hlPlaceholders;
        LinkedHashSet<String> viaDrops;

        void addDirect(int rawCount, double expected, double pHit, int loY, int hiY, BlockKey srcKey, List<String> simNotes) {
            sourceMask |= 1;
            directRawCount += rawCount;
            directExpectedCount += expected;
            directMissProb *= Math.max(0.0, 1.0 - pHit);
            updateY(loY, hiY);
            addHighlight(srcKey);
            addNotes(simNotes);
        }

        void addJigsaw(double expected, double pHit, String note) {
            sourceMask |= 2;
            jigsawExpectedCount += expected;
            jigsawMissProb *= Math.max(0.0, 1.0 - pHit);
            addNote(note);
        }

        void addDrop(double expected, double pHit, String viaBlock, int loY, int hiY, BlockKey srcKey, List<String> simNotes) {
            sourceMask |= 8;
            dropExpectedCount += expected;
            dropMissProb *= Math.max(0.0, 1.0 - pHit);
            if (viaDrops == null) viaDrops = new LinkedHashSet<>(2);
            viaDrops.add(viaBlock.intern());
            updateY(loY, hiY);
            addHighlight(srcKey);
            addNotes(simNotes);
        }

        void addJigsawDrop(double expected, double pHit, String[] viaBlocks, String note) {
            sourceMask |= 8;
            dropExpectedCount += expected;
            dropMissProb *= Math.max(0.0, 1.0 - pHit);
            if (viaBlocks != null && viaBlocks.length > 0) {
                if (viaDrops == null) viaDrops = new LinkedHashSet<>(2);
                for (String b : viaBlocks) viaDrops.add(b);
            }
            addNote(note);
        }

        private void updateY(int lo, int hi) {
            if (lo < minY) minY = lo;
            if (hi > maxY) maxY = hi;
        }

        private void addHighlight(BlockKey key) {
            if (key.isPlaceholder()) {
                if (hlPlaceholders == null) hlPlaceholders = new LinkedHashSet<>(2);
                hlPlaceholders.add(key.placeholderType().intern());
            } else {
                if (hlBlocks == null) hlBlocks = new LinkedHashSet<>(2);
                hlBlocks.add(key.blockId().intern());
            }
        }

        private void addNote(String s) {
            if (s == null) return;
            if (notes == null) notes = new LinkedHashSet<>(3);
            if (notes.size() < 3) notes.add(s.intern());
        }

        private void addNotes(List<String> list) {
            if (list == null || list.isEmpty()) return;
            for (String s : list) addNote(s);
        }
    }
}
