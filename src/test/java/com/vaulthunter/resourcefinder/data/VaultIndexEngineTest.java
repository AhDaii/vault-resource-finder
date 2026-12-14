package com.vaulthunter.resourcefinder.data;

import com.vaulthunter.resourcefinder.data.VaultGenModels.*;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class VaultIndexEngineTest {

    private static VaultGenRepository repo;
    private static VaultLevelIndex indexLvl0;
    private static VaultLevelIndex indexLvl25;
    private static VaultLevelIndex indexLvl50;

    @BeforeAll
    static void setUp() throws Exception {
        String prop = System.getProperty("vrf.test.genDir");
        Assumptions.assumeTrue(prop != null && !prop.isBlank() && Files.isDirectory(Path.of(prop)),
                "Skipping real Vault Hunters config integration test: set -Dvrf.test.genDir=/path/to/config/the_vault/gen");
        Path genDir = Path.of(prop);

        Path tempCache = Files.createTempFile("vrf_test_cache_", ".dat");
        Files.deleteIfExists(tempCache);

        long t0 = System.currentTimeMillis();
        repo = new VaultGenRepository(genDir);
        repo.loadAll(tempCache, msg -> {});
        long tLoad = System.currentTimeMillis() - t0;

        // Verify disk cache round-trip works and is super fast
        long tc0 = System.currentTimeMillis();
        VaultGenRepository cachedRepo = new VaultGenRepository(genDir);
        cachedRepo.loadAll(tempCache, msg -> {});
        long tCached = System.currentTimeMillis() - tc0;
        Files.deleteIfExists(tempCache);

        System.out.printf("Loaded %d themes, %d palettes, %d loot tables. Fresh scan: %d ms, Cache load: %d ms%n",
                repo.getThemes().size(),
                repo.getPaletteSimulator().paletteCount(),
                repo.getLootTableResolver().lootTableCount(),
                tLoad, tCached);

        assertEquals(0, repo.getFailedStructureCount(), "All structure .nbt files must parse with zero errors");
        assertTrue(repo.getLoadedStructureCount() >= 1400, "Expected >=1400 scanned structure NBTs, got " + repo.getLoadedStructureCount());
        assertEquals(repo.getLoadedStructureCount(), cachedRepo.getLoadedStructureCount(), "Disk cache must restore every structure");
        assertEquals(repo.getThemes().size(), cachedRepo.getThemes().size());

        long ti0 = System.currentTimeMillis();
        indexLvl0 = VaultLevelIndex.build(repo, 0);
        indexLvl25 = VaultLevelIndex.build(repo, 25);
        indexLvl50 = VaultLevelIndex.build(repo, 50);
        long tIdx = System.currentTimeMillis() - ti0;
        System.out.printf("Built 3 level indexes (Lv.0/25/50) in %d ms; Lv.0 has %d indexed items%n",
                tIdx, indexLvl0.getAllItems().size());
    }

    @Test
    void sporeBlossomMatchesReferenceAnalysis() {
        List<ThemeItemReport> reports = indexLvl25.getThemesForItem("minecraft:spore_blossom");
        assertFalse(reports.isEmpty(), "Spore blossom must be found");

        Set<SourceKind> roomOnly = EnumSet.of(SourceKind.ROOM_BLOCK);

        ThemeItemReport livingCave = findTheme(reports, "the_vault:classic_vault_living_cave");
        assertNotNull(livingCave, "classic_vault_living_cave must contain spore_blossom");
        double lcSlotProb = livingCave.slotHitProbFor(roomOnly);
        double lcExpPerSlot = livingCave.expectedPerSlotFor(roomOnly);
        System.out.printf("living_cave (ROOM_BLOCK): slotHit=%.2f%%, exp/slot=%.3f%n",
                lcSlotProb * 100, lcExpPerSlot);
        assertEquals(0.3873, lcSlotProb, 0.015, "living_cave single-slot hit rate should be ~38.73%");
        assertEquals(4.16, lcExpPerSlot, 0.25, "living_cave expected/slot should be ~4.16");

        RoomItemMatch dc = findRoom(livingCave.rooms(), "the_vault:vault/rooms/raw/diamond_cave1");
        assertNotNull(dc, "living_cave must include raw/diamond_cave1");
        assertEquals(21.0, dc.directRawCount(), 0.01);
        assertEquals(1.0, dc.directRetentionRate(), 0.01);
        assertEquals(21.0, dc.directExpectedCount(), 0.01);
        assertEquals(0.05, dc.roomWeight(), 0.01);

        RoomItemMatch lakes2 = findRoom(livingCave.rooms(), "the_vault:vault/rooms/common/lakes2");
        assertNotNull(lakes2, "living_cave must include common/lakes2");
        assertEquals(39.0, lakes2.directRawCount(), 0.01);
        assertEquals(1.0 / 3.0, lakes2.directRetentionRate(), 0.01);
        assertEquals(13.0, lakes2.directExpectedCount(), 0.05);
        assertTrue(lakes2.sources().contains(SourceKind.JIGSAW_DECOR), "lakes2 should also detect highlighter jigsaw spore blossoms");
        assertTrue(lakes2.jigsawExpectedCount() > 1.0, "lakes2 highlighter jigsaw should contribute > 1 expected spore blossom");

        ThemeItemReport fairyRing = findTheme(reports, "the_vault:classic_vault_fairy_ring");
        assertNotNull(fairyRing, "classic_vault_fairy_ring must contain spore_blossom");
        double frSlotProb = fairyRing.slotHitProbFor(roomOnly);
        double frExpPerSlot = fairyRing.expectedPerSlotFor(roomOnly);
        System.out.printf("fairy_ring (ROOM_BLOCK): slotHit=%.2f%%, exp/slot=%.3f%n",
                frSlotProb * 100, frExpPerSlot);
        assertEquals(0.3569, frSlotProb, 0.015, "fairy_ring single-slot hit rate should be ~35.69%");
        assertEquals(4.89, frExpPerSlot, 0.30, "fairy_ring expected/slot should be ~4.89");

        // In raw_vault_cave, universal_raw_cave clears spore blossoms from diamond_cave1
        ThemeItemReport rawCave = findTheme(reports, "the_vault:raw_vault_cave");
        if (rawCave != null) {
            assertEquals(0.0, rawCave.expectedPerSlotFor(roomOnly), 1e-6,
                    "raw_vault_cave should clear spore blossoms via palette");
        }
    }

    @Test
    void diamondOreAndDiamondDropMapping() {
        List<ThemeItemReport> oreReports = indexLvl25.getThemesForItem("minecraft:diamond_ore");
        assertFalse(oreReports.isEmpty(), "diamond_ore must be found");

        ThemeItemReport livingCave = findTheme(oreReports, "the_vault:classic_vault_living_cave");
        assertNotNull(livingCave);
        RoomItemMatch dc = findRoom(livingCave.rooms(), "the_vault:vault/rooms/raw/diamond_cave1");
        assertNotNull(dc, "diamond_cave1 must generate diamond_ore from ORE placeholders");
        assertEquals(1482.0, dc.directRawCount(), 1.0);
        assertEquals(0.10, dc.directRetentionRate(), 0.01);
        assertEquals(148.2, dc.directExpectedCount(), 1.0);
        assertTrue(dc.highlightPlaceholders().contains("ore"));

        // Searching for minecraft:diamond should also surface diamond_cave1 via BLOCK_DROP
        List<ThemeItemReport> gemReports = indexLvl25.getThemesForItem("minecraft:diamond");
        ThemeItemReport lcGem = findTheme(gemReports, "the_vault:classic_vault_living_cave");
        assertNotNull(lcGem);
        RoomItemMatch dcGem = findRoom(lcGem.rooms(), "the_vault:vault/rooms/raw/diamond_cave1");
        assertNotNull(dcGem);
        assertTrue(dcGem.sources().contains(SourceKind.BLOCK_DROP));
        assertTrue(dcGem.viaDropBlocks().contains("minecraft:diamond_ore"));
        assertEquals(148.2, dcGem.dropExpectedCount(), 1.0);
    }

    @Test
    void chestLootAndLevelLocksWork() {
        // Chest loot: Carbon Nugget & Vault Sweets drop from wooden/living/ornate/gilded chests
        List<ThemeItemReport> nuggetReports = indexLvl25.getThemesForItem("the_vault:carbon_nugget");
        assertFalse(nuggetReports.isEmpty(), "the_vault:carbon_nugget should appear via chest loot tables");
        boolean hasChestSource = nuggetReports.stream()
                .flatMap(t -> t.rooms().stream())
                .anyMatch(r -> r.sources().contains(SourceKind.CHEST_LOOT));
        assertTrue(hasChestSource, "the_vault:carbon_nugget must be tagged as CHEST_LOOT");

        // Room level locks: crystal_caves1 is locked below Lv.20
        List<ThemeItemReport> benitoiteLvl0 = indexLvl0.getThemesForItem("the_vault:ore_benitoite");
        List<ThemeItemReport> benitoiteLvl25 = indexLvl25.getThemesForItem("the_vault:ore_benitoite");
        ThemeItemReport cave0 = findTheme(benitoiteLvl0, "the_vault:classic_vault_cave");
        ThemeItemReport cave25 = findTheme(benitoiteLvl25, "the_vault:classic_vault_cave");
        if (cave0 != null) {
            assertNull(findRoom(cave0.rooms(), "the_vault:vault/rooms/challenge/crystal_caves1"),
                    "crystal_caves1 should be locked at Lv.0");
        }
        assertNotNull(cave25);
        assertNotNull(findRoom(cave25.rooms(), "the_vault:vault/rooms/challenge/crystal_caves1"),
                "crystal_caves1 should unlock at Lv.25");

        // Omega Warehouse unlocks at Lv.50
        boolean hasWarehouseLvl0 = indexLvl0.getThemesForItem("minecraft:barrel").stream()
                .flatMap(t -> t.rooms().stream())
                .anyMatch(r -> r.templateId().equals("the_vault:vault/rooms/omega/warehouse"));
        assertFalse(hasWarehouseLvl0, "omega/warehouse should not appear at Lv.0");
    }

    @Test
    void diamondCaveMinimapLayoutHighlights21SporeBlossoms() throws Exception {
        TemplateMeta tm = repo.getTemplate("the_vault:vault/rooms/raw/diamond_cave1");
        assertNotNull(tm);
        StructureLayout layout = FastNbtReader.readStructureLayout(
                tm.nbtPath(),
                Set.of("minecraft:spore_blossom"),
                Set.of(),
                Set.of()
        );
        assertEquals(47, layout.sizeX());
        assertEquals(47, layout.sizeY());
        assertEquals(47, layout.sizeZ());
        assertEquals(21, layout.hitPositions().size());
        assertEquals(8, layout.minHitY());
        assertEquals(44, layout.maxHitY());
    }

    @Test
    void asyncLevelSwitchingCoalescesAndNeverReturnsEmpty() throws Exception {
        VaultIndexManager mgr = VaultIndexManager.getInstance();
        mgr.seedForTest(repo, 25, indexLvl25);
        assertEquals(VaultIndexManager.State.READY, mgr.getState());
        assertNotNull(mgr.getCachedLevel(25));

        // Simulate rapid clicking across multiple levels: 30 -> 40 -> 50 -> 65 -> 80 -> 100
        long t0 = System.currentTimeMillis();
        for (int lvl : new int[]{30, 40, 50, 65, 80, 100}) {
            mgr.getOrRequestLevelAsync(lvl);
            assertNotNull(mgr.getBestAvailableIndex(lvl), "Fallback index must never be null while switching");
            Thread.sleep(15);
        }

        VaultLevelIndex lvl100 = null;
        long waitDeadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < waitDeadline) {
            lvl100 = mgr.getCachedLevel(100);
            if (lvl100 != null) break;
            Thread.sleep(50);
        }
        long dt = System.currentTimeMillis() - t0;
        System.out.printf("Coalesced 6 rapid level switches -> Lv.100 ready in %d ms with %d items%n",
                dt, lvl100 != null ? lvl100.getAllItems().size() : -1);
        assertNotNull(lvl100, "Final target Lv.100 must build promptly after rapid level clicks");
        assertTrue(lvl100.getAllItems().size() >= 2200, "Lv.100 must contain >=2200 searchable items");
        assertNull(mgr.getLastLevelError(), "No level build error should occur");
    }

    private static ThemeItemReport findTheme(List<ThemeItemReport> list, String themeId) {
        return list.stream().filter(r -> r.theme().id().equals(themeId)).findFirst().orElse(null);
    }

    private static RoomItemMatch findRoom(List<RoomItemMatch> list, String templateId) {
        return list.stream().filter(r -> r.templateId().equals(templateId)).findFirst().orElse(null);
    }
}
