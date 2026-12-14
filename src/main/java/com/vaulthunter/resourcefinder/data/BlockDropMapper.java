package com.vaulthunter.resourcefinder.data;

import java.util.*;

/**
 * Maps placed blocks to their standard survival-mining item drops (e.g. diamond_ore -> diamond,
 * cave_vines -> glow_berries, the_vault:ore_larimar -> the_vault:gem_larimar),
 * so players searching for either the block OR the harvested item get intuitive results.
 */
public final class BlockDropMapper {

    public record DropMapping(String itemId, double avgYield) {}

    private static final Map<String, List<DropMapping>> DROPS = new HashMap<>();

    static {
        // Vanilla ores
        add("minecraft:coal_ore", "minecraft:coal", 1.0);
        add("minecraft:deepslate_coal_ore", "minecraft:coal", 1.0);
        add("minecraft:iron_ore", "minecraft:raw_iron", 1.0);
        add("minecraft:deepslate_iron_ore", "minecraft:raw_iron", 1.0);
        add("minecraft:copper_ore", "minecraft:raw_copper", 3.5);
        add("minecraft:deepslate_copper_ore", "minecraft:raw_copper", 3.5);
        add("minecraft:gold_ore", "minecraft:raw_gold", 1.0);
        add("minecraft:deepslate_gold_ore", "minecraft:raw_gold", 1.0);
        add("minecraft:nether_gold_ore", "minecraft:gold_nugget", 4.0);
        add("minecraft:redstone_ore", "minecraft:redstone", 4.5);
        add("minecraft:deepslate_redstone_ore", "minecraft:redstone", 4.5);
        add("minecraft:lapis_ore", "minecraft:lapis_lazuli", 6.5);
        add("minecraft:deepslate_lapis_ore", "minecraft:lapis_lazuli", 6.5);
        add("minecraft:diamond_ore", "minecraft:diamond", 1.0);
        add("minecraft:deepslate_diamond_ore", "minecraft:diamond", 1.0);
        add("minecraft:emerald_ore", "minecraft:emerald", 1.0);
        add("minecraft:deepslate_emerald_ore", "minecraft:emerald", 1.0);
        add("minecraft:nether_quartz_ore", "minecraft:quartz", 1.0);

        // Vanilla utility / nature / crop blocks
        add("minecraft:clay", "minecraft:clay_ball", 4.0);
        add("minecraft:glowstone", "minecraft:glowstone_dust", 3.0);
        add("minecraft:sea_lantern", "minecraft:prismarine_crystals", 2.5);
        add("minecraft:amethyst_cluster", "minecraft:amethyst_shard", 4.0);
        add("minecraft:snow_block", "minecraft:snowball", 4.0);
        add("minecraft:snow", "minecraft:snowball", 1.0);
        add("minecraft:melon", "minecraft:melon_slice", 5.0);
        add("minecraft:cave_vines", "minecraft:glow_berries", 0.5);
        add("minecraft:cave_vines_plant", "minecraft:glow_berries", 0.5);
        add("minecraft:sweet_berry_bush", "minecraft:sweet_berries", 2.0);
        add("minecraft:wheat", "minecraft:wheat", 1.0);
        add("minecraft:carrots", "minecraft:carrot", 2.0);
        add("minecraft:potatoes", "minecraft:potato", 2.0);
        add("minecraft:beetroots", "minecraft:beetroot", 1.0);
        add("minecraft:nether_wart", "minecraft:nether_wart", 2.5);
        add("minecraft:cocoa", "minecraft:cocoa_beans", 2.0);
        add("minecraft:tall_seagrass", "minecraft:seagrass", 1.0);
        add("minecraft:kelp_plant", "minecraft:kelp", 1.0);
        add("minecraft:bamboo_sapling", "minecraft:bamboo", 1.0);
        add("minecraft:weeping_vines_plant", "minecraft:weeping_vines", 1.0);
        add("minecraft:twisting_vines_plant", "minecraft:twisting_vines", 1.0);
        add("minecraft:redstone_wire", "minecraft:redstone", 1.0);
        add("minecraft:tripwire", "minecraft:string", 1.0);
        add("minecraft:cobweb", "minecraft:string", 1.0);
        add("minecraft:gilded_blackstone", "minecraft:gold_nugget", 0.35);
        add("minecraft:gravel", "minecraft:flint", 0.1);
        add("minecraft:bookshelf", "minecraft:book", 3.0);

        // Vault Hunters 3 ores -> gems / raw materials
        add("the_vault:chromatic_iron_ore", "the_vault:raw_chromatic_iron", 2.5);
        add("the_vault:ore_larimar", "the_vault:gem_larimar", 1.0);
        add("the_vault:ore_benitoite", "the_vault:gem_benitoite", 1.0);
        add("the_vault:ore_alexandrite", "the_vault:gem_alexandrite", 1.0);
        add("the_vault:ore_painite", "the_vault:gem_painite", 1.0);
        add("the_vault:ore_wutodie", "the_vault:gem_wutodie", 1.0);
        add("the_vault:ore_black_opal", "the_vault:gem_black_opal", 1.0);
        add("the_vault:ore_echo", "the_vault:gem_echo", 1.0);
        add("the_vault:ore_iskallium", "the_vault:gem_iskallium", 1.0);
        add("the_vault:ore_gorginite", "the_vault:gem_gorginite", 1.0);
        add("the_vault:ore_sparkletine", "the_vault:gem_sparkletine", 1.0);
        add("the_vault:ore_ashium", "the_vault:gem_ashium", 1.0);
        add("the_vault:ore_bomignite", "the_vault:gem_bomignite", 1.0);
        add("the_vault:ore_tubium", "the_vault:gem_tubium", 1.0);
        add("the_vault:ore_upaline", "the_vault:gem_upaline", 1.0);
        add("the_vault:ore_petzanite", "the_vault:gem_petzanite", 1.0);
        add("the_vault:ore_xenium", "the_vault:gem_xenium", 1.0);
        add("the_vault:vault_stone", "the_vault:vault_cobblestone", 1.0);
    }

    private BlockDropMapper() {}

    private static void add(String blockId, String itemId, double avgYield) {
        DROPS.computeIfAbsent(blockId, k -> new ArrayList<>()).add(new DropMapping(itemId, avgYield));
    }

    /**
     * Normalizes wall/plant/technical block IDs to their corresponding inventory item ID when different.
     */
    public static String normalizeBlockToItemId(String blockId) {
        if (blockId == null) return null;
        return switch (blockId) {
            case "minecraft:carrots" -> "minecraft:carrot";
            case "minecraft:potatoes" -> "minecraft:potato";
            case "minecraft:beetroots" -> "minecraft:beetroot";
            case "minecraft:cave_vines", "minecraft:cave_vines_plant" -> "minecraft:glow_berries";
            case "minecraft:sweet_berry_bush" -> "minecraft:sweet_berries";
            case "minecraft:tall_seagrass" -> "minecraft:seagrass";
            case "minecraft:kelp_plant" -> "minecraft:kelp";
            case "minecraft:weeping_vines_plant" -> "minecraft:weeping_vines";
            case "minecraft:twisting_vines_plant" -> "minecraft:twisting_vines";
            case "minecraft:bamboo_sapling" -> "minecraft:bamboo";
            case "minecraft:wall_torch" -> "minecraft:torch";
            case "minecraft:soul_wall_torch" -> "minecraft:soul_torch";
            case "minecraft:redstone_wall_torch" -> "minecraft:redstone_torch";
            case "minecraft:redstone_wire" -> "minecraft:redstone";
            case "minecraft:water", "minecraft:lava", "minecraft:bubble_column",
                 "minecraft:fire", "minecraft:soul_fire", "minecraft:nether_portal",
                 "minecraft:light", "minecraft:barrier", "minecraft:jigsaw",
                 "the_vault:placeholder", "the_vault:vault_portal" -> null;
            default -> {
                if (blockId.startsWith("minecraft:potted_")) {
                    yield "minecraft:" + blockId.substring("minecraft:potted_".length());
                }
                if (blockId.endsWith("_wall_sign")) {
                    yield blockId.replace("_wall_sign", "_sign");
                }
                if (blockId.endsWith("_wall_banner")) {
                    yield blockId.replace("_wall_banner", "_banner");
                }
                if (blockId.endsWith("_wall_skull")) {
                    yield blockId.replace("_wall_skull", "_skull");
                }
                if (blockId.endsWith("_wall_head")) {
                    yield blockId.replace("_wall_head", "_head");
                }
                if (blockId.endsWith("_wall_fan")) {
                    yield blockId.replace("_wall_fan", "_fan");
                }
                yield blockId;
            }
        };
    }

    public static List<DropMapping> getExtraDrops(String blockId) {
        return DROPS.getOrDefault(blockId, Collections.emptyList());
    }

    /**
     * Reverse lookup: returns all block IDs in the world that either represent {@code itemId}
     * directly (including plant/wall variants) or drop {@code itemId} when mined/harvested.
     */
    public static Set<String> getTargetWorldBlockIds(String itemId) {
        if (itemId == null || itemId.isEmpty()) return Collections.emptySet();
        Set<String> out = new LinkedHashSet<>();
        out.add(itemId);

        // Reverse plant/crop/wall block mappings
        switch (itemId) {
            case "minecraft:carrot" -> out.add("minecraft:carrots");
            case "minecraft:potato" -> out.add("minecraft:potatoes");
            case "minecraft:beetroot" -> out.add("minecraft:beetroots");
            case "minecraft:glow_berries" -> {
                out.add("minecraft:cave_vines");
                out.add("minecraft:cave_vines_plant");
            }
            case "minecraft:sweet_berries" -> out.add("minecraft:sweet_berry_bush");
            case "minecraft:seagrass" -> out.add("minecraft:tall_seagrass");
            case "minecraft:kelp" -> out.add("minecraft:kelp_plant");
            case "minecraft:weeping_vines" -> out.add("minecraft:weeping_vines_plant");
            case "minecraft:twisting_vines" -> out.add("minecraft:twisting_vines_plant");
            case "minecraft:bamboo" -> out.add("minecraft:bamboo_sapling");
            case "minecraft:torch" -> out.add("minecraft:wall_torch");
            case "minecraft:soul_torch" -> out.add("minecraft:soul_wall_torch");
            case "minecraft:redstone_torch" -> out.add("minecraft:redstone_wall_torch");
            case "minecraft:redstone" -> out.add("minecraft:redstone_wire");
            default -> {}
        }

        // Reverse ore/drop mappings (e.g. diamond -> diamond_ore + deepslate_diamond_ore)
        for (Map.Entry<String, List<DropMapping>> e : DROPS.entrySet()) {
            for (DropMapping dm : e.getValue()) {
                if (itemId.equals(dm.itemId())) {
                    out.add(e.getKey());
                }
            }
        }
        return out;
    }
}
