package com.vaulthunter.resourcefinder.client.tracker;

import com.vaulthunter.resourcefinder.client.VaultNameHelper;
import com.vaulthunter.resourcefinder.client.tracker.ActiveVaultBridge.ActiveVaultInfo;
import com.vaulthunter.resourcefinder.data.VaultGenModels.RoomItemMatch;
import com.vaulthunter.resourcefinder.data.VaultGenModels.SourceKind;
import com.vaulthunter.resourcefinder.data.VaultGenModels.ThemeItemReport;
import com.vaulthunter.resourcefinder.data.VaultIndexManager;
import com.vaulthunter.resourcefinder.data.VaultLevelIndex;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.*;

/**
 * Lightweight client-side Vault Room Radar.
 * Uses LevelChunkSection.maybeHas() palette pre-filtering to scan a 5-chunk radius (~current room
 * plus all adjacent rooms) in <0.5ms every 10 ticks, grouping matches by Vault room cells and
 * triggering one-time discovery alerts + Vault entry theme briefings.
 */
public final class VaultRoomRadar {

    private static final int SCAN_INTERVAL_TICKS = 10;
    private static final int CHUNK_RADIUS = 5;
    private static final int MAX_RENDER_POSITIONS = 32;
    private static final long TOAST_DURATION_MS = 4500L;

    private static final VaultRoomRadar INSTANCE = new VaultRoomRadar();

    public static VaultRoomRadar getInstance() {
        return INSTANCE;
    }

    public record ItemRadarStatus(
            String itemId,
            int currentRoomDirectCount,
            BlockPos nearestCurrentDirectPos,
            List<BlockPos> currentRoomDirectPositions,
            int currentRoomChestCount,
            BlockPos nearestCurrentChestPos,
            String nearestChestBlockId,
            List<BlockPos> currentRoomChestPositions,
            int adjacentDirectCount,
            BlockPos nearestAdjacentDirectPos,
            int adjacentChestCount,
            BlockPos nearestAdjacentChestPos,
            String themeHint,
            boolean themeCanDrop
    ) {}

    private int tickCounter = 0;
    private String lastVaultKey = "";
    private ActiveVaultInfo activeVault = ActiveVaultInfo.NONE;
    private boolean active = false;

    private final Set<String> alertedRoomKeys = new HashSet<>();
    private final Map<String, String> themeHintCache = new HashMap<>();
    private final Map<String, Boolean> themeCanDropCache = new HashMap<>();
    private final Map<String, Set<Block>> directBlockCache = new HashMap<>();
    private final Map<String, Set<Block>> chestBlockCache = new HashMap<>();

    private volatile List<ItemRadarStatus> latestStatuses = Collections.emptyList();
    private volatile String activeToastText = null;
    private volatile long activeToastUntilMs = 0L;

    private VaultRoomRadar() {}

    public boolean isActive() {
        return active;
    }

    public ActiveVaultInfo getActiveVault() {
        return activeVault;
    }

    public List<ItemRadarStatus> getLatestStatuses() {
        return latestStatuses;
    }

    public String getActiveToastText() {
        if (activeToastText != null && System.currentTimeMillis() < activeToastUntilMs) {
            return activeToastText;
        }
        return null;
    }

    public void invalidateBlockCaches() {
        directBlockCache.clear();
        chestBlockCache.clear();
        themeHintCache.clear();
        themeCanDropCache.clear();
    }

    public void onClientTick() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        VaultTrackerManager tracker = VaultTrackerManager.getInstance();

        if (level == null || player == null) {
            resetSession();
            return;
        }

        List<String> tracked = tracker.getTrackedItems();
        if (tracked.isEmpty()) {
            active = false;
            latestStatuses = Collections.emptyList();
            return;
        }

        ActiveVaultInfo info = ActiveVaultBridge.getActiveVault();
        boolean shouldRun = info.inVault() || tracker.isTestHudOutsideVault();
        if (!shouldRun) {
            resetSession();
            return;
        }

        active = true;
        activeVault = info;

        String vaultKey = info.inVault()
                ? (info.vaultId().isEmpty() ? level.dimension().location().toString() : info.vaultId())
                : "TEST_" + level.dimension().location();

        if (!vaultKey.equals(lastVaultKey)) {
            lastVaultKey = vaultKey;
            alertedRoomKeys.clear();
            themeHintCache.clear();
            themeCanDropCache.clear();
            if (info.inVault()) {
                sendVaultEntryBriefing(player, info, tracked);
            }
        }

        tickCounter++;
        if (tickCounter < SCAN_INTERVAL_TICKS) return;
        tickCounter = 0;

        runChunkScan(level, player, info, tracked, tracker);
    }

    private void resetSession() {
        active = false;
        activeVault = ActiveVaultInfo.NONE;
        if (!lastVaultKey.isEmpty()) {
            lastVaultKey = "";
            alertedRoomKeys.clear();
            themeHintCache.clear();
            themeCanDropCache.clear();
            latestStatuses = Collections.emptyList();
            activeToastText = null;
        }
    }

    private void sendVaultEntryBriefing(LocalPlayer player, ActiveVaultInfo info, List<String> tracked) {
        if (info.themeId().isEmpty()) return;
        VaultIndexManager mgr = VaultIndexManager.getInstance();
        VaultLevelIndex index = mgr.getCachedLevel(info.vaultLevel());
        if (index == null) {
            index = mgr.getBestAvailableIndex(info.vaultLevel());
        }
        if (index == null) return;

        List<String> goodSummaries = new ArrayList<>();
        List<String> absentNames = new ArrayList<>();

        for (String itemId : tracked) {
            String itemName = VaultNameHelper.getItemDisplayName(itemId);
            ThemeItemReport matchTheme = findThemeReport(index, itemId, info.themeId());
            if (matchTheme != null && matchTheme.allSourcesSlotHitProb() >= 0.01) {
                String roomsPreview = formatTopRoomNames(matchTheme.rooms(), 3);
                themeHintCache.put(itemId, I18n.get("vrf.hud.hint.watch_rooms", roomsPreview));
                themeCanDropCache.put(itemId, true);
                goodSummaries.add(I18n.get("vrf.brief.item_ok",
                        itemName,
                        VaultNameHelper.formatPercent(matchTheme.allSourcesSlotHitProb()),
                        roomsPreview));
            } else if (matchTheme != null) {
                String roomsPreview = formatTopRoomNames(matchTheme.rooms(), 2);
                themeHintCache.put(itemId, I18n.get("vrf.hud.hint.rare_only", roomsPreview));
                themeCanDropCache.put(itemId, true);
                absentNames.add(itemName + "(" + I18n.get("vrf.brief.only_rare", roomsPreview) + ")");
            } else {
                themeHintCache.put(itemId, I18n.get("vrf.hud.hint.not_in_theme"));
                themeCanDropCache.put(itemId, false);
                absentNames.add(itemName);
            }
        }

        String themeName = resolveThemeName(info.themeId());
        if (!goodSummaries.isEmpty()) {
            String msg = I18n.get("vrf.brief.found", themeName, info.vaultLevel(), String.join("；", goodSummaries));
            player.displayClientMessage(new TextComponent(msg).withStyle(ChatFormatting.GREEN), false);
            showToast(I18n.get("vrf.toast.vault_enter_ok", themeName, goodSummaries.size()));
        } else if (!absentNames.isEmpty()) {
            String msg = I18n.get("vrf.brief.none", themeName, String.join("、", absentNames));
            player.displayClientMessage(new TextComponent(msg).withStyle(ChatFormatting.GRAY), false);
        }
    }

    private void runChunkScan(
            ClientLevel level,
            LocalPlayer player,
            ActiveVaultInfo info,
            List<String> tracked,
            VaultTrackerManager tracker
    ) {
        int cellX = Math.max(16, info.cellSizeX());
        int cellZ = Math.max(16, info.cellSizeZ());
        BlockPos pPos = player.blockPosition();
        int playerCellX = VaultTrackerManager.computeRoomCell(pPos.getX(), cellX);
        int playerCellZ = VaultTrackerManager.computeRoomCell(pPos.getZ(), cellZ);

        // Build per-item target block sets + global union set for ultra-fast section palette filtering
        Set<Block> allWatchedBlocks = new HashSet<>();
        Map<Block, List<String>> blockToDirectItems = new HashMap<>();
        Map<Block, List<String>> blockToChestItems = new HashMap<>();

        for (String itemId : tracked) {
            Set<Block> dBlocks = directBlockCache.computeIfAbsent(itemId, VaultRoomRadar::resolveDirectBlocks);
            for (Block b : dBlocks) {
                allWatchedBlocks.add(b);
                blockToDirectItems.computeIfAbsent(b, k -> new ArrayList<>(1)).add(itemId);
            }
            // Only watch chests for items that can come from Vault chest loot tables
            Set<Block> cBlocks = chestBlockCache.computeIfAbsent(itemId, VaultRoomRadar::resolveChestBlocks);
            for (Block b : cBlocks) {
                allWatchedBlocks.add(b);
                blockToChestItems.computeIfAbsent(b, k -> new ArrayList<>(1)).add(itemId);
            }
        }

        Map<String, ItemScanAcc> accMap = new LinkedHashMap<>();
        for (String id : tracked) accMap.put(id, new ItemScanAcc());

        if (!allWatchedBlocks.isEmpty()) {
            ClientChunkCache chunkSource = level.getChunkSource();
            int baseChunkX = pPos.getX() >> 4;
            int baseChunkZ = pPos.getZ() >> 4;
            int minSectionY = level.getMinSection();

            for (int dx = -CHUNK_RADIUS; dx <= CHUNK_RADIUS; dx++) {
                for (int dz = -CHUNK_RADIUS; dz <= CHUNK_RADIUS; dz++) {
                    LevelChunk chunk = chunkSource.getChunk(baseChunkX + dx, baseChunkZ + dz, false);
                    if (chunk == null) continue;
                    LevelChunkSection[] sections = chunk.getSections();
                    int chunkWorldX = (baseChunkX + dx) << 4;
                    int chunkWorldZ = (baseChunkZ + dz) << 4;

                    for (int sIdx = 0; sIdx < sections.length; sIdx++) {
                        LevelChunkSection sec = sections[sIdx];
                        if (sec == null || sec.hasOnlyAir()) continue;
                        // Ultra-fast palette check (~50ns): skips 98%+ of sections without iterating blocks
                        if (!sec.maybeHas(state -> allWatchedBlocks.contains(state.getBlock()))) continue;

                        int secWorldY = (minSectionY + sIdx) << 4;
                        for (int ly = 0; ly < 16; ly++) {
                            int wy = secWorldY + ly;
                            for (int lz = 0; lz < 16; lz++) {
                                int wz = chunkWorldZ + lz;
                                int rz = VaultTrackerManager.computeRoomCell(wz, cellZ);
                                for (int lx = 0; lx < 16; lx++) {
                                    BlockState state = sec.getBlockState(lx, ly, lz);
                                    Block blk = state.getBlock();
                                    if (!allWatchedBlocks.contains(blk)) continue;

                                    int wx = chunkWorldX + lx;
                                    int rx = VaultTrackerManager.computeRoomCell(wx, cellX);
                                    boolean inCurrentRoom = info.inVault()
                                            ? (rx == playerCellX && rz == playerCellZ)
                                            : (pPos.distSqr(new BlockPos(wx, wy, wz)) <= 32.0 * 32.0);
                                    double distSq = pPos.distSqr(new BlockPos(wx, wy, wz));
                                    BlockPos pos = new BlockPos(wx, wy, wz);

                                    List<String> dItems = blockToDirectItems.get(blk);
                                    if (dItems != null) {
                                        for (String itemId : dItems) {
                                            accMap.get(itemId).addDirect(pos, distSq, inCurrentRoom);
                                        }
                                    }
                                    List<String> cItems = blockToChestItems.get(blk);
                                    if (cItems != null) {
                                        ResourceLocation brl = ForgeRegistries.BLOCKS.getKey(blk);
                                        String chestId = brl != null ? brl.toString() : "";
                                        for (String itemId : cItems) {
                                            accMap.get(itemId).addChest(pos, chestId, distSq, inCurrentRoom);
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Build final statuses & fire one-time room discovery alerts
        List<ItemRadarStatus> out = new ArrayList<>(tracked.size());
        boolean playedSoundThisTick = false;

        for (String itemId : tracked) {
            ItemScanAcc acc = accMap.get(itemId);
            String hint = themeHintCache.getOrDefault(itemId, computeLazyHint(info, itemId));
            boolean canDrop = themeCanDropCache.getOrDefault(itemId, true);

            ItemRadarStatus status = acc.build(itemId, hint, canDrop);
            out.add(status);

            // Notify player once per (item, roomCell) when entering a room containing the tracked item
            boolean foundDirectHere = status.currentRoomDirectCount() > 0;
            boolean foundChestOnlyHere = !foundDirectHere
                    && status.currentRoomChestCount() > 0
                    && directBlockCache.getOrDefault(itemId, Set.of()).isEmpty();
            if (foundDirectHere || foundChestOnlyHere) {
                String roomKey = itemId + "@" + playerCellX + "," + playerCellZ;
                if (alertedRoomKeys.add(roomKey)) {
                    String itemName = VaultNameHelper.getItemDisplayName(itemId);
                    if (foundDirectHere) {
                        showToast(I18n.get("vrf.toast.found_direct", itemName, status.currentRoomDirectCount()));
                    } else {
                        String chestName = VaultNameHelper.getItemDisplayName(status.nearestChestBlockId());
                        showToast(I18n.get("vrf.toast.found_chest", status.currentRoomChestCount(), chestName, itemName));
                    }
                    if (tracker.isSoundEnabled() && !playedSoundThisTick) {
                        player.playSound(SoundEvents.NOTE_BLOCK_CHIME, 0.75F, 1.35F);
                        playedSoundThisTick = true;
                    }
                }
            }
        }

        this.latestStatuses = Collections.unmodifiableList(out);
    }

    private String computeLazyHint(ActiveVaultInfo info, String itemId) {
        if (!info.inVault() || info.themeId().isEmpty()) {
            return I18n.get("vrf.hud.hint.scanning");
        }
        VaultLevelIndex index = VaultIndexManager.getInstance().getBestAvailableIndex(info.vaultLevel());
        if (index == null) return I18n.get("vrf.hud.hint.scanning");
        ThemeItemReport matchTheme = findThemeReport(index, itemId, info.themeId());
        String hint;
        boolean canDrop;
        if (matchTheme != null && matchTheme.allSourcesSlotHitProb() >= 0.01) {
            hint = I18n.get("vrf.hud.hint.watch_rooms", formatTopRoomNames(matchTheme.rooms(), 3));
            canDrop = true;
        } else if (matchTheme != null) {
            hint = I18n.get("vrf.hud.hint.rare_only", formatTopRoomNames(matchTheme.rooms(), 2));
            canDrop = true;
        } else {
            hint = I18n.get("vrf.hud.hint.not_in_theme");
            canDrop = false;
        }
        themeHintCache.put(itemId, hint);
        themeCanDropCache.put(itemId, canDrop);
        return hint;
    }

    private void showToast(String text) {
        this.activeToastText = text;
        this.activeToastUntilMs = System.currentTimeMillis() + TOAST_DURATION_MS;
    }

    private static Set<Block> resolveDirectBlocks(String itemId) {
        Set<String> ids = VaultTrackerManager.resolveDirectAndDropBlockIds(itemId);
        Set<Block> blocks = new HashSet<>();
        for (String bid : ids) {
            ResourceLocation rl = ResourceLocation.tryParse(bid);
            if (rl == null) continue;
            Block b = ForgeRegistries.BLOCKS.getValue(rl);
            if (b != null && b != Blocks.AIR && b != Blocks.CAVE_AIR && b != Blocks.VOID_AIR) {
                blocks.add(b);
            }
        }
        return blocks;
    }

    private static Set<Block> resolveChestBlocks(String itemId) {
        Set<String> ids = VaultTrackerManager.resolveChestBlockIds(itemId);
        Set<Block> blocks = new HashSet<>();
        for (String bid : ids) {
            ResourceLocation rl = ResourceLocation.tryParse(bid);
            if (rl == null) continue;
            Block b = ForgeRegistries.BLOCKS.getValue(rl);
            if (b != null && b != Blocks.AIR) {
                blocks.add(b);
            }
        }
        return blocks;
    }

    private static ThemeItemReport findThemeReport(VaultLevelIndex index, String itemId, String themeId) {
        for (ThemeItemReport r : index.getThemesForItem(itemId)) {
            if (themeId.equals(r.theme().id())) return r;
        }
        return null;
    }

    private static String resolveThemeName(String themeId) {
        String shortPath = VaultNameHelper.stripNamespace(themeId);
        String key = "vrf.theme." + shortPath;
        return I18n.exists(key) ? I18n.get(key) : shortPath;
    }

    private static String formatTopRoomNames(List<RoomItemMatch> rooms, int limit) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (RoomItemMatch r : rooms) {
            String full = VaultNameHelper.getRoomDisplayName(r.templateId(), r.templateName());
            // Collapse numbered variants like "湖泊房 2" -> "湖泊房" for crisp briefing
            String family = full.replaceAll("\\s+\\d+$", "");
            names.add(family);
            if (names.size() >= limit) break;
        }
        return String.join(" / ", names);
    }

    private static final class ItemScanAcc {
        int curDirectCount = 0;
        double curDirectBestDist = Double.MAX_VALUE;
        BlockPos curDirectNearest = null;
        final List<PosDist> curDirectPositions = new ArrayList<>();

        int curChestCount = 0;
        double curChestBestDist = Double.MAX_VALUE;
        BlockPos curChestNearest = null;
        String curChestNearestId = "";
        final List<PosDist> curChestPositions = new ArrayList<>();

        int adjDirectCount = 0;
        double adjDirectBestDist = Double.MAX_VALUE;
        BlockPos adjDirectNearest = null;

        int adjChestCount = 0;
        double adjChestBestDist = Double.MAX_VALUE;
        BlockPos adjChestNearest = null;

        record PosDist(BlockPos pos, double distSq) {}

        void addDirect(BlockPos pos, double distSq, boolean inCurrentRoom) {
            if (inCurrentRoom) {
                curDirectCount++;
                if (distSq < curDirectBestDist) {
                    curDirectBestDist = distSq;
                    curDirectNearest = pos;
                }
                if (distSq <= 42.0 * 42.0) {
                    curDirectPositions.add(new PosDist(pos, distSq));
                }
            } else {
                adjDirectCount++;
                if (distSq < adjDirectBestDist) {
                    adjDirectBestDist = distSq;
                    adjDirectNearest = pos;
                }
            }
        }

        void addChest(BlockPos pos, String chestId, double distSq, boolean inCurrentRoom) {
            if (inCurrentRoom) {
                curChestCount++;
                if (distSq < curChestBestDist) {
                    curChestBestDist = distSq;
                    curChestNearest = pos;
                    curChestNearestId = chestId;
                }
                if (distSq <= 36.0 * 36.0) {
                    curChestPositions.add(new PosDist(pos, distSq));
                }
            } else {
                adjChestCount++;
                if (distSq < adjChestBestDist) {
                    adjChestBestDist = distSq;
                    adjChestNearest = pos;
                }
            }
        }

        ItemRadarStatus build(String itemId, String hint, boolean canDrop) {
            List<BlockPos> directOut = topClosest(curDirectPositions);
            List<BlockPos> chestOut = topClosest(curChestPositions);
            return new ItemRadarStatus(
                    itemId,
                    curDirectCount,
                    curDirectNearest,
                    directOut,
                    curChestCount,
                    curChestNearest,
                    curChestNearestId,
                    chestOut,
                    adjDirectCount,
                    adjDirectNearest,
                    adjChestCount,
                    adjChestNearest,
                    hint,
                    canDrop
            );
        }

        private static List<BlockPos> topClosest(List<PosDist> list) {
            if (list.isEmpty()) return List.of();
            list.sort(Comparator.comparingDouble(PosDist::distSq));
            int cap = Math.min(MAX_RENDER_POSITIONS, list.size());
            List<BlockPos> out = new ArrayList<>(cap);
            for (int i = 0; i < cap; i++) out.add(list.get(i).pos());
            return Collections.unmodifiableList(out);
        }
    }
}
