package com.vaulthunter.resourcefinder.data;

import java.nio.file.Path;
import java.util.*;

/**
 * Immutable data models for Vault Hunters 3 gen/1.0 indexing and query results.
 */
public final class VaultGenModels {

    private VaultGenModels() {}

    public enum ThemeType {
        CLASSIC,
        RAW,
        DIY,
        RAID,
        GREED,
        SPECIAL
    }

    public enum RoomCategory {
        COMMON,
        CHALLENGE,
        OMEGA,
        RAW,
        EPIC,
        SPECIAL,
        START,
        TUNNEL,
        DUNGEON,
        OTHER;

        public static RoomCategory fromTemplateId(String templateId) {
            if (templateId == null) return OTHER;
            String p = templateId.contains(":") ? templateId.substring(templateId.indexOf(':') + 1) : templateId;
            if (p.contains("/rooms/common/")) return COMMON;
            if (p.contains("/rooms/challenge/")) return CHALLENGE;
            if (p.contains("/rooms/omega/")) return OMEGA;
            if (p.contains("/rooms/raw/")) return RAW;
            if (p.contains("/rooms/epic/")) return EPIC;
            if (p.contains("/rooms/special/")) return SPECIAL;
            if (p.contains("/starts/")) return START;
            if (p.contains("/tunnels/")) return TUNNEL;
            if (p.contains("/dungeon_rooms/")) return DUNGEON;
            return OTHER;
        }
    }

    public enum SourceKind {
        ROOM_BLOCK,
        JIGSAW_DECOR,
        CHEST_LOOT,
        BLOCK_DROP
    }

    public record ThemeMeta(
            String id,
            String name,
            int color,
            Path jsonPath,
            ThemeType themeType,
            String series,
            String perk
    ) {}

    public record TemplateMeta(
            String id,
            String name,
            String type,
            Path nbtPath
    ) {}

    public record RegistryEntry(
            String id,
            String name,
            Path path
    ) {}

    /**
     * Normalized placed block key inside a structure NBT.
     */
    public record BlockKey(
            String blockId,
            String placeholderType,   // non-null only when blockId == "the_vault:placeholder"
            String blockStateTag,     // optional compact prop signature like "type=objective"
            String lootTable          // optional direct NBT LootTable
    ) {
        public boolean isPlaceholder() {
            return placeholderType != null && !placeholderType.isEmpty();
        }
    }

    public record BlockCountStats(
            int count,
            int minY,
            int maxY
    ) {
        public BlockCountStats merge(BlockCountStats other) {
            return new BlockCountStats(
                    this.count + other.count,
                    Math.min(this.minY, other.minY),
                    Math.max(this.maxY, other.maxY)
            );
        }
    }

    /**
     * Compact summary extracted from a single .nbt structure file.
     */
    public record StructureSummary(
            int sizeX,
            int sizeY,
            int sizeZ,
            int solidBlocks,
            Map<BlockKey, BlockCountStats> blocks,
            Map<String, Integer> jigsawPools
    ) {}

    /**
     * On-demand 2D top-down + side cross-section layout of a structure NBT for the UI minimap.
     */
    public record StructureLayout(
            int sizeX,
            int sizeY,
            int sizeZ,
            int[][] topDownColors,        // [x][z] ARGB
            int[][] sideSliceColors,      // [x][y] ARGB (y=0 bottom)
            int sliceZ,
            List<int[]> hitPositions,     // list of {x, y, z} of highlighted target blocks
            List<int[]> jigsawPositions,  // list of {x, y, z} of relevant jigsaw anchors
            int minHitY,
            int maxHitY
    ) {}

    /**
     * One room's match inside a specific Vault theme for a queried item.
     */
    public record RoomItemMatch(
            String templateId,
            String templateName,
            RoomCategory category,
            double roomWeight,
            double directRawCount,
            double directRetentionRate,
            double directExpectedCount,
            double directPresentProb,
            double jigsawExpectedCount,
            double jigsawPresentProb,
            double chestExpectedCount,
            double chestPresentProb,
            double dropExpectedCount,
            double dropPresentProb,
            int minY,
            int maxY,
            int minLevelRequired,
            Set<SourceKind> sources,
            List<String> ruleNotes,
            Set<String> highlightBlocks,
            Set<String> highlightPlaceholders,
            Set<String> viaDropBlocks,
            List<String> paletteChain
    ) {
        public double expectedCountFor(Set<SourceKind> allowed) {
            double total = 0.0;
            if (allowed.contains(SourceKind.ROOM_BLOCK)) total += directExpectedCount;
            if (allowed.contains(SourceKind.JIGSAW_DECOR)) total += jigsawExpectedCount;
            if (allowed.contains(SourceKind.CHEST_LOOT)) total += chestExpectedCount;
            if (allowed.contains(SourceKind.BLOCK_DROP)) total += dropExpectedCount;
            return total;
        }

        public double presentProbFor(Set<SourceKind> allowed) {
            double pMiss = 1.0;
            if (allowed.contains(SourceKind.ROOM_BLOCK) && directPresentProb > 0) pMiss *= (1.0 - directPresentProb);
            if (allowed.contains(SourceKind.JIGSAW_DECOR) && jigsawPresentProb > 0) pMiss *= (1.0 - jigsawPresentProb);
            if (allowed.contains(SourceKind.CHEST_LOOT) && chestPresentProb > 0) pMiss *= (1.0 - chestPresentProb);
            if (allowed.contains(SourceKind.BLOCK_DROP) && dropPresentProb > 0) pMiss *= (1.0 - dropPresentProb);
            return Math.max(0.0, Math.min(1.0, 1.0 - pMiss));
        }

        public boolean matchesSources(Set<SourceKind> allowed) {
            for (SourceKind k : allowed) {
                if (sources.contains(k)) return true;
            }
            return false;
        }
    }

    /**
     * Aggregated result for one Vault theme for a queried item.
     */
    public record ThemeItemReport(
            ThemeMeta theme,
            int totalPoolEntries,
            List<RoomItemMatch> rooms,
            double allSourcesSlotHitProb,
            double allSourcesExpectedPerSlot
    ) {
        public double slotHitProbFor(Set<SourceKind> allowed) {
            double sum = 0.0;
            for (RoomItemMatch r : rooms) {
                if (!r.matchesSources(allowed)) continue;
                sum += r.roomWeight() * r.presentProbFor(allowed);
            }
            return Math.min(1.0, sum);
        }

        public double expectedPerSlotFor(Set<SourceKind> allowed) {
            double sum = 0.0;
            for (RoomItemMatch r : rooms) {
                if (!r.matchesSources(allowed)) continue;
                sum += r.roomWeight() * r.expectedCountFor(allowed);
            }
            return sum;
        }

        public List<RoomItemMatch> roomsFor(Set<SourceKind> allowed) {
            List<RoomItemMatch> out = new ArrayList<>();
            for (RoomItemMatch r : rooms) {
                if (r.matchesSources(allowed)) {
                    out.add(r);
                }
            }
            return out;
        }
    }

    /**
     * Top-level summary for an item in the left-hand searchable list.
     */
    public record IndexedItemSummary(
            String itemId,
            int themeCount,
            int distinctRoomCount,
            double bestThemeSlotHitProb,
            double bestThemeExpectedPerSlot,
            Set<SourceKind> sources
    ) {}
}
