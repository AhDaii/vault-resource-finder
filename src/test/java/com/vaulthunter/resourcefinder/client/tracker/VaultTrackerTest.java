package com.vaulthunter.resourcefinder.client.tracker;

import com.vaulthunter.resourcefinder.client.tracker.ActiveVaultBridge.LevelContext;
import com.vaulthunter.resourcefinder.client.tracker.ActiveVaultBridge.LevelSource;
import com.vaulthunter.resourcefinder.client.tracker.VaultTrackerManager.DirectionCue;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class VaultTrackerTest {

    @Test
    void roomCellMathMatchesVaultRegionPos() {
        assertEquals(0, VaultTrackerManager.computeRoomCell(0, 47));
        assertEquals(0, VaultTrackerManager.computeRoomCell(46, 47));
        assertEquals(1, VaultTrackerManager.computeRoomCell(47, 47));
        assertEquals(-1, VaultTrackerManager.computeRoomCell(-1, 47));
        assertEquals(-1, VaultTrackerManager.computeRoomCell(-47, 47));
        assertEquals(-2, VaultTrackerManager.computeRoomCell(-48, 47));
    }

    @Test
    void relativeDirectionMatchesMinecraftYaw() {
        // Facing South (yaw = 0, look = (0, +1))
        assertEquals("↑", VaultTrackerManager.computeRelativeDirection(0, 20, 0f).arrow());
        assertEquals("↓", VaultTrackerManager.computeRelativeDirection(0, -20, 0f).arrow());
        // Looking South (+Z), West (-X) is to your RIGHT, East (+X) is to your LEFT
        assertEquals("→", VaultTrackerManager.computeRelativeDirection(-20, 0, 0f).arrow());
        assertEquals("←", VaultTrackerManager.computeRelativeDirection(20, 0, 0f).arrow());
        assertEquals("↗", VaultTrackerManager.computeRelativeDirection(-20, 20, 0f).arrow());
        assertEquals("↖", VaultTrackerManager.computeRelativeDirection(20, 20, 0f).arrow());

        // Facing North (yaw = 180, look = (0, -1)): East (+X) is RIGHT, West (-X) is LEFT
        assertEquals("↑", VaultTrackerManager.computeRelativeDirection(0, -20, 180f).arrow());
        assertEquals("→", VaultTrackerManager.computeRelativeDirection(20, 0, 180f).arrow());
        assertEquals("←", VaultTrackerManager.computeRelativeDirection(-20, 0, 180f).arrow());

        // Very close -> "●"
        DirectionCue here = VaultTrackerManager.computeRelativeDirection(0.4, 0.3, 45f);
        assertEquals("●", here.arrow());
    }

    @Test
    void blockAndChestResolutionWorks() {
        Set<String> diamondBlocks = VaultTrackerManager.resolveDirectAndDropBlockIds("minecraft:diamond");
        assertTrue(diamondBlocks.contains("minecraft:diamond_ore"));
        assertTrue(diamondBlocks.contains("minecraft:deepslate_diamond_ore"));

        Set<String> larimarBlocks = VaultTrackerManager.resolveDirectAndDropBlockIds("the_vault:gem_larimar");
        assertTrue(larimarBlocks.contains("the_vault:ore_larimar"));

        Set<String> glowBerries = VaultTrackerManager.resolveDirectAndDropBlockIds("minecraft:glow_berries");
        assertTrue(glowBerries.contains("minecraft:cave_vines"));

        Set<String> chests = VaultTrackerManager.resolveChestBlockIdsForLootTables(
                Set.of("the_vault:gilded_chest_lvl20", "the_vault:living_strongbox_lvl50", "the_vault:digsite_sand_lvl0"));
        assertTrue(chests.contains("the_vault:gilded_chest"));
        assertTrue(chests.contains("the_vault:living_strongbox"));
        assertTrue(chests.contains("the_vault:digsite_sand"));
    }

    @Test
    void trackerPersistenceAndCapacityWork() throws Exception {
        Path tmp = Files.createTempFile("vrf_tracked_test_", ".json");
        try {
            VaultTrackerManager mgr = VaultTrackerManager.getInstance();
            mgr.load(tmp);
            mgr.clearTracked();
            assertEquals(0, mgr.getTrackedCount());

            for (int i = 1; i <= 6; i++) {
                mgr.track("minecraft:item_" + i);
            }
            assertEquals(VaultTrackerManager.MAX_TRACKED, mgr.getTrackedCount());
            assertFalse(mgr.isTracked("minecraft:item_1"), "Oldest item should be evicted past MAX_TRACKED");
            assertTrue(mgr.isTracked("minecraft:item_6"));

            mgr.setSoundEnabled(false);
            mgr.setMarkerEnabled(true);

            // Reload from disk
            mgr.load(tmp);
            assertEquals(5, mgr.getTrackedCount());
            assertTrue(mgr.isTracked("minecraft:item_6"));
            assertFalse(mgr.isSoundEnabled());
            assertTrue(mgr.isMarkerEnabled());
            mgr.clearTracked();
            mgr.setSoundEnabled(true);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Test
    void moveTrackedReordersAndPersists() throws Exception {
        Path tmp = Files.createTempFile("vrf_tracked_order_", ".json");
        try {
            VaultTrackerManager mgr = VaultTrackerManager.getInstance();
            mgr.load(tmp);
            mgr.clearTracked();
            mgr.track("minecraft:diamond");
            mgr.track("minecraft:spore_blossom");
            mgr.track("the_vault:gem_larimar");

            assertFalse(mgr.moveTracked("minecraft:diamond", -1), "Top item cannot move further up");
            assertFalse(mgr.moveTracked("the_vault:gem_larimar", 1), "Bottom item cannot move further down");
            assertTrue(mgr.moveTracked("the_vault:gem_larimar", -1));
            assertEquals(List.of("minecraft:diamond", "the_vault:gem_larimar", "minecraft:spore_blossom"),
                    mgr.getTrackedItems());

            assertTrue(mgr.moveTracked("minecraft:diamond", 1));
            assertEquals(List.of("the_vault:gem_larimar", "minecraft:diamond", "minecraft:spore_blossom"),
                    mgr.getTrackedItems());

            // Verify persisted order
            mgr.load(tmp);
            assertEquals(List.of("the_vault:gem_larimar", "minecraft:diamond", "minecraft:spore_blossom"),
                    mgr.getTrackedItems());
            mgr.clearTracked();
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Test
    void levelContextFollowsVaultInsideAndPlayerOutside() {
        // Outside Vault: follows player Vault level
        LevelContext outside = ActiveVaultBridge.resolveLevelContext(false, 0, "", 37);
        assertEquals(37, outside.level());
        assertEquals(LevelSource.PLAYER, outside.source());
        assertEquals("", outside.activeThemeId());

        // Outside Vault at level 0 (brand new player)
        LevelContext newbie = ActiveVaultBridge.resolveLevelContext(false, 0, "", 0);
        assertEquals(0, newbie.level());
        assertEquals(LevelSource.PLAYER, newbie.source());

        // Inside Vault: follows active Vault level even when player level differs
        LevelContext inside = ActiveVaultBridge.resolveLevelContext(true, 28, "the_vault:classic_vault_living_cave", 42);
        assertEquals(28, inside.level());
        assertEquals(LevelSource.VAULT, inside.source());
        assertEquals("the_vault:classic_vault_living_cave", inside.activeThemeId());

        // Clamping out-of-range values
        LevelContext clamped = ActiveVaultBridge.resolveLevelContext(true, 150, "the_vault:classic_vault_honey", 120);
        assertEquals(100, clamped.level());
        assertEquals(LevelSource.VAULT, clamped.source());

        // Fallback when outside Vault and player level unavailable
        LevelContext fallback = ActiveVaultBridge.resolveLevelContext(false, -1, "", -1);
        assertEquals(25, fallback.level());
        assertEquals(LevelSource.DEFAULT, fallback.source());
    }
}
