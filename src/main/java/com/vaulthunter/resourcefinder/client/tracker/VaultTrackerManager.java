package com.vaulthunter.resourcefinder.client.tracker;

import com.google.gson.*;
import com.vaulthunter.resourcefinder.data.BlockDropMapper;
import com.vaulthunter.resourcefinder.data.LootTableResolver;
import com.vaulthunter.resourcefinder.data.VaultGenRepository;
import com.vaulthunter.resourcefinder.data.VaultIndexManager;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Manages the player's tracked Vault items (up to 5, persisted to JSON config),
 * HUD/sound/3D-marker toggles, and pure spatial math helpers for room grid cells & relative arrows.
 */
public final class VaultTrackerManager {

    public static final int MAX_TRACKED = 5;

    private static final VaultTrackerManager INSTANCE = new VaultTrackerManager();

    public static VaultTrackerManager getInstance() {
        return INSTANCE;
    }

    public record DirectionCue(String arrow, String labelKey) {}

    private final List<String> trackedItems = new ArrayList<>();
    private boolean hudEnabled = true;
    private boolean soundEnabled = true;
    private boolean markerEnabled = true;
    private boolean testHudOutsideVault = false;

    private Path configFile;

    private VaultTrackerManager() {}

    public synchronized void load(Path file) {
        this.configFile = file;
        trackedItems.clear();
        if (file == null || !Files.exists(file)) return;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(r);
            if (parsed == null || !parsed.isJsonObject()) return;
            JsonObject obj = parsed.getAsJsonObject();
            if (obj.has("hudEnabled")) hudEnabled = obj.get("hudEnabled").getAsBoolean();
            if (obj.has("soundEnabled")) soundEnabled = obj.get("soundEnabled").getAsBoolean();
            if (obj.has("markerEnabled")) markerEnabled = obj.get("markerEnabled").getAsBoolean();
            if (obj.has("trackedItems") && obj.get("trackedItems").isJsonArray()) {
                for (JsonElement el : obj.getAsJsonArray("trackedItems")) {
                    if (el.isJsonPrimitive()) {
                        String id = el.getAsString();
                        if (!id.isEmpty() && !trackedItems.contains(id) && trackedItems.size() < MAX_TRACKED) {
                            trackedItems.add(id);
                        }
                    }
                }
            }
        } catch (IOException | JsonParseException | IllegalStateException ignored) {
        }
    }

    public synchronized void save() {
        if (configFile == null) return;
        try {
            if (configFile.getParent() != null) {
                Files.createDirectories(configFile.getParent());
            }
            JsonObject obj = new JsonObject();
            obj.addProperty("hudEnabled", hudEnabled);
            obj.addProperty("soundEnabled", soundEnabled);
            obj.addProperty("markerEnabled", markerEnabled);
            JsonArray arr = new JsonArray();
            for (String id : trackedItems) arr.add(id);
            obj.add("trackedItems", arr);
            try (Writer w = Files.newBufferedWriter(configFile, StandardCharsets.UTF_8)) {
                new GsonBuilder().setPrettyPrinting().create().toJson(obj, w);
            }
        } catch (IOException ignored) {
        }
    }

    public synchronized List<String> getTrackedItems() {
        return List.copyOf(trackedItems);
    }

    public synchronized boolean isTracked(String itemId) {
        return itemId != null && trackedItems.contains(itemId);
    }

    public synchronized int getTrackedCount() {
        return trackedItems.size();
    }

    /**
     * Toggles tracking for {@code itemId}. Returns true if now tracked, false if untracked.
     * When already at MAX_TRACKED, evicts the oldest tracked item cleanly.
     */
    public synchronized boolean toggleTrack(String itemId) {
        if (itemId == null || itemId.isEmpty()) return false;
        if (trackedItems.remove(itemId)) {
            save();
            return false;
        }
        if (trackedItems.size() >= MAX_TRACKED) {
            trackedItems.remove(0);
        }
        trackedItems.add(itemId);
        save();
        return true;
    }

    public synchronized void track(String itemId) {
        if (itemId == null || itemId.isEmpty() || trackedItems.contains(itemId)) return;
        if (trackedItems.size() >= MAX_TRACKED) {
            trackedItems.remove(0);
        }
        trackedItems.add(itemId);
        save();
    }

    public synchronized void untrack(String itemId) {
        if (trackedItems.remove(itemId)) {
            save();
        }
    }

    public synchronized void clearTracked() {
        if (!trackedItems.isEmpty()) {
            trackedItems.clear();
            save();
        }
    }

    /**
     * Moves a tracked item up (delta &lt; 0) or down (delta &gt; 0) in priority order.
     */
    public synchronized boolean moveTracked(String itemId, int delta) {
        if (itemId == null || delta == 0) return false;
        int idx = trackedItems.indexOf(itemId);
        if (idx < 0) return false;
        int target = Math.max(0, Math.min(trackedItems.size() - 1, idx + delta));
        if (target == idx) return false;
        trackedItems.remove(idx);
        trackedItems.add(target, itemId);
        save();
        return true;
    }

    public boolean isHudEnabled() { return hudEnabled; }
    public void setHudEnabled(boolean v) { hudEnabled = v; save(); }
    public boolean toggleHud() { hudEnabled = !hudEnabled; save(); return hudEnabled; }

    public boolean isSoundEnabled() { return soundEnabled; }
    public void setSoundEnabled(boolean v) { soundEnabled = v; save(); }
    public boolean toggleSound() { soundEnabled = !soundEnabled; save(); return soundEnabled; }

    public boolean isMarkerEnabled() { return markerEnabled; }
    public void setMarkerEnabled(boolean v) { markerEnabled = v; save(); }
    public boolean toggleMarker() { markerEnabled = !markerEnabled; save(); return markerEnabled; }

    public boolean isTestHudOutsideVault() { return testHudOutsideVault; }
    public void setTestHudOutsideVault(boolean v) { testHudOutsideVault = v; }

    /**
     * Resolves all world block IDs that directly yield or drop {@code itemId} when mined/harvested.
     */
    public static Set<String> resolveDirectAndDropBlockIds(String itemId) {
        return BlockDropMapper.getTargetWorldBlockIds(itemId);
    }

    /**
     * Resolves Vault chest/container block IDs whose loot tables can drop {@code itemId}.
     */
    public static Set<String> resolveChestBlockIds(String itemId) {
        VaultGenRepository repo = VaultIndexManager.getInstance().getRepository();
        if (repo == null) return Collections.emptySet();
        LootTableResolver resolver = repo.getLootTableResolver();
        return resolveChestBlockIdsForLootTables(resolver.getTablesForItem(itemId).keySet());
    }

    public static Set<String> resolveChestBlockIdsForLootTables(Set<String> lootTableIds) {
        if (lootTableIds == null || lootTableIds.isEmpty()) return Collections.emptySet();
        Set<String> blocks = new LinkedHashSet<>();
        for (String lt : lootTableIds) {
            String p = lt.contains(":") ? lt.substring(lt.indexOf(':') + 1) : lt;
            p = p.toLowerCase(Locale.ROOT);
            if (p.startsWith("wooden_chest")) {
                blocks.add("the_vault:wooden_chest");
            } else if (p.startsWith("living_chest") || p.startsWith("living_dungeon_barrel")) {
                blocks.add("the_vault:living_chest");
            } else if (p.startsWith("living_strongbox")) {
                blocks.add("the_vault:living_strongbox");
                blocks.add("the_vault:living_chest");
            } else if (p.startsWith("gilded_chest") || p.startsWith("gilded_dungeon_barrel")) {
                blocks.add("the_vault:gilded_chest");
            } else if (p.startsWith("gilded_strongbox")) {
                blocks.add("the_vault:gilded_strongbox");
                blocks.add("the_vault:gilded_chest");
            } else if (p.startsWith("ornate_chest") || p.startsWith("ornate_dungeon_barrel")) {
                blocks.add("the_vault:ornate_chest");
            } else if (p.startsWith("ornate_strongbox")) {
                blocks.add("the_vault:ornate_strongbox");
                blocks.add("the_vault:ornate_chest");
            } else if (p.startsWith("hardened_chest")) {
                blocks.add("the_vault:hardened_chest");
            } else if (p.startsWith("enigma_chest")) {
                blocks.add("the_vault:enigma_chest");
            } else if (p.startsWith("flesh_chest")) {
                blocks.add("the_vault:flesh_chest");
            } else if (p.startsWith("treasure_chest")) {
                blocks.add("the_vault:treasure_chest");
            } else if (p.startsWith("coin_pile")) {
                blocks.add("the_vault:coin_pile");
            } else if (p.startsWith("digsite_sand")) {
                blocks.add("the_vault:digsite_sand");
            } else if (p.startsWith("treasure_sand")) {
                blocks.add("the_vault:treasure_sand");
            } else if (p.startsWith("cardboard_box")) {
                blocks.add("the_vault:cardboard_box");
            }
        }
        return blocks;
    }

    /**
     * Exact Vault Hunters room cell index matching {@code RegionPos.ofBlockPos}.
     */
    public static int computeRoomCell(int blockCoord, int cellSize) {
        return Math.floorDiv(blockCoord, Math.max(1, cellSize));
    }

    /**
     * Computes an intuitive 8-way direction arrow relative to the Minecraft player's facing yaw.
     * In Minecraft: yaw=0 faces South (+Z), yaw=90 faces West (-X), yaw=180 faces North (-Z), yaw=270/-90 faces East (+X).
     */
    public static DirectionCue computeRelativeDirection(double dx, double dz, float playerYawDeg) {
        if (Math.hypot(dx, dz) < 1.5) {
            return new DirectionCue("●", "vrf.dir.here");
        }
        // Minecraft look vector = (-sin(yaw), +cos(yaw))
        double targetYawDeg = Math.toDegrees(Math.atan2(-dx, dz));
        double rel = ((targetYawDeg - playerYawDeg) % 360.0 + 540.0) % 360.0 - 180.0;
        // rel = 0 -> straight ahead; +90 -> right; -90 -> left; +-180 -> behind
        if (rel >= -22.5 && rel < 22.5) return new DirectionCue("↑", "vrf.dir.front");
        if (rel >= 22.5 && rel < 67.5) return new DirectionCue("↗", "vrf.dir.front_right");
        if (rel >= 67.5 && rel < 112.5) return new DirectionCue("→", "vrf.dir.right");
        if (rel >= 112.5 && rel < 157.5) return new DirectionCue("↘", "vrf.dir.back_right");
        if (rel >= 157.5 || rel < -157.5) return new DirectionCue("↓", "vrf.dir.back");
        if (rel >= -157.5 && rel < -112.5) return new DirectionCue("↙", "vrf.dir.back_left");
        if (rel >= -112.5 && rel < -67.5) return new DirectionCue("←", "vrf.dir.left");
        return new DirectionCue("↖", "vrf.dir.front_left");
    }
}
