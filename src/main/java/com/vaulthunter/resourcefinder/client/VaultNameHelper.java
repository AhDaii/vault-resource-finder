package com.vaulthunter.resourcefinder.client;

import com.vaulthunter.resourcefinder.data.VaultGenModels.RoomCategory;
import com.vaulthunter.resourcefinder.data.VaultGenModels.SourceKind;
import com.vaulthunter.resourcefinder.data.VaultGenModels.ThemeMeta;
import com.vaulthunter.resourcefinder.data.VaultGenModels.ThemeType;
import net.minecraft.client.gui.Font;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves localized, player-friendly display names for items, Vault themes, rooms,
 * chest loot tables, placeholder points, jigsaw decor pools, augment series/perks, and mods.
 */
public final class VaultNameHelper {

    private static final Pattern TRAILING_NUM = Pattern.compile("^(.*?)(\\d+)$");
    private static final Pattern LOOT_LVL_SUFFIX = Pattern.compile("^(.*?)_lvl(\\d+)$");
    private static final Map<String, ItemStack> STACK_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, String> MOD_NAME_CACHE = new ConcurrentHashMap<>();

    private VaultNameHelper() {}

    public static ItemStack getItemStack(String itemId) {
        if (itemId == null || itemId.isEmpty()) return ItemStack.EMPTY;
        return STACK_CACHE.computeIfAbsent(itemId, id -> {
            ResourceLocation rl = ResourceLocation.tryParse(id);
            if (rl == null) return ItemStack.EMPTY;
            Item item = ForgeRegistries.ITEMS.getValue(rl);
            if (item == null || item == Items.AIR) return ItemStack.EMPTY;
            return new ItemStack(item);
        });
    }

    public static String getItemDisplayName(String itemId) {
        ItemStack stack = getItemStack(itemId);
        if (!stack.isEmpty()) {
            return stack.getHoverName().getString();
        }
        return prettifyPath(stripNamespace(itemId));
    }

    public static String getModDisplayName(String itemId) {
        String ns = getNamespace(itemId);
        String key = "vrf.mod." + ns.toLowerCase(Locale.ROOT);
        if (I18n.exists(key)) {
            return I18n.get(key);
        }
        return MOD_NAME_CACHE.computeIfAbsent(ns, id ->
                ModList.get().getModContainerById(id)
                        .map(c -> c.getModInfo().getDisplayName())
                        .orElse(prettifyPath(id))
        );
    }

    public static String getNamespace(String id) {
        if (id == null) return "minecraft";
        int idx = id.indexOf(':');
        return idx > 0 ? id.substring(0, idx) : "minecraft";
    }

    public static String stripNamespace(String id) {
        if (id == null) return "";
        int idx = id.indexOf(':');
        return idx >= 0 ? id.substring(idx + 1) : id;
    }

    /**
     * Returns clean localized Theme name (pure Chinese in zh_cn without redundant English clutter on cards).
     */
    public static String getThemeDisplayName(ThemeMeta theme) {
        String path = stripNamespace(theme.id());
        String key = "vrf.theme." + path;
        if (I18n.exists(key)) {
            return I18n.get(key);
        }
        return theme.name();
    }

    public static String getThemeShortName(ThemeMeta theme) {
        return getThemeDisplayName(theme);
    }

    public static String getSeriesDisplayName(String series) {
        if (series == null || series.isEmpty()) return "";
        String key = "vrf.series." + series.toLowerCase(Locale.ROOT);
        return I18n.exists(key) ? I18n.get(key) : series;
    }

    public static String getSeriesPerkDisplay(String series, String fallbackPerk) {
        if (series != null && !series.isEmpty()) {
            String key = "vrf.perk." + series.toLowerCase(Locale.ROOT);
            if (I18n.exists(key)) {
                return I18n.get(key);
            }
        }
        return fallbackPerk == null ? "" : fallbackPerk;
    }

    /**
     * Returns readable room display name, translating known room families via lang keys.
     */
    public static String getRoomDisplayName(String templateId, String fallbackName) {
        String path = stripNamespace(templateId);
        String shortPath = path;
        if (shortPath.startsWith("vault/rooms/")) {
            shortPath = shortPath.substring("vault/rooms/".length());
        } else if (shortPath.startsWith("vault/starts/")) {
            shortPath = "start/" + shortPath.substring("vault/starts/".length());
        } else if (shortPath.startsWith("vault/tunnels/")) {
            shortPath = "tunnel/" + shortPath.substring("vault/tunnels/".length());
        } else if (shortPath.startsWith("vault/treasure_rooms/")) {
            shortPath = "treasure/" + shortPath.substring("vault/treasure_rooms/".length());
        } else if (shortPath.startsWith("vault/vendor_rooms/")) {
            shortPath = "vendor/" + shortPath.substring("vault/vendor_rooms/".length());
        }

        // Exact key first
        String exactKey = "vrf.room." + shortPath.replace('/', '.');
        if (I18n.exists(exactKey)) {
            return I18n.get(exactKey);
        }

        // Family prefix + trailing number
        int slash = shortPath.lastIndexOf('/');
        String leaf = slash >= 0 ? shortPath.substring(slash + 1) : shortPath;
        Matcher m = TRAILING_NUM.matcher(leaf);
        String base = leaf;
        String num = "";
        if (m.matches() && !m.group(1).isEmpty()) {
            base = m.group(1);
            num = m.group(2);
        }
        String famKey = "vrf.room_family." + base;
        if (I18n.exists(famKey)) {
            String fam = I18n.get(famKey);
            return num.isEmpty() ? fam : (fam + " " + num);
        }

        if (fallbackName != null && !fallbackName.isBlank()) {
            return fallbackName;
        }
        return prettifyPath(leaf);
    }

    public static String getRoomShortCode(String templateId) {
        String path = stripNamespace(templateId);
        if (path.startsWith("vault/rooms/")) {
            return path.substring("vault/rooms/".length());
        }
        if (path.startsWith("vault/")) {
            return path.substring("vault/".length());
        }
        return path;
    }

    /**
     * Translates structured rule notes emitted by PaletteSimulator / VaultLevelIndex
     * into natural, everyday Chinese / English sentences without internal IDs.
     */
    public static String formatRuleNote(String rawNote) {
        if (rawNote == null || rawNote.isEmpty()) return "";
        String[] parts = rawNote.split("\\|", -1);
        String tag = parts[0];
        return switch (tag) {
            case "keep" -> parts.length >= 2
                    ? I18n.get("vrf.rule.keep", parts[1] + "%")
                    : rawNote;
            case "replace" -> I18n.get("vrf.rule.replace");
            case "placeholder" -> {
                if (parts.length >= 3) {
                    String phLabel = translatePlaceholderType(parts[1]);
                    yield I18n.get("vrf.rule.placeholder", phLabel, parts[2] + "%");
                }
                yield rawNote;
            }
            case "chest" -> parts.length >= 2
                    ? I18n.get("vrf.rule.chest", translateLootTable(parts[1]))
                    : rawNote;
            case "jigsaw" -> parts.length >= 2
                    ? I18n.get("vrf.rule.jigsaw", translateDecorPool(parts[1]))
                    : rawNote;
            case "jigsaw_drop" -> parts.length >= 2
                    ? I18n.get("vrf.rule.jigsaw_drop", translateDecorPool(parts[1]))
                    : rawNote;
            default -> rawNote;
        };
    }

    public static String translateLootTable(String shortLootId) {
        if (shortLootId == null || shortLootId.isEmpty()) return "";
        String s = stripNamespace(shortLootId).toLowerCase(Locale.ROOT);
        String exactKey = "vrf.loot." + s;
        if (I18n.exists(exactKey)) {
            return I18n.get(exactKey);
        }
        Matcher m = LOOT_LVL_SUFFIX.matcher(s);
        if (m.matches()) {
            String base = m.group(1);
            String lvl = m.group(2);
            String baseKey = "vrf.loot." + base;
            String baseName = I18n.exists(baseKey) ? I18n.get(baseKey) : prettifyPath(base);
            return I18n.get("vrf.loot.with_level", baseName, lvl);
        }
        return prettifyPath(s);
    }

    public static String translatePlaceholderType(String typeLower) {
        if (typeLower == null || typeLower.isEmpty()) return "";
        String norm = typeLower.toLowerCase(Locale.ROOT);
        String key = "vrf.placeholder." + norm;
        if (I18n.exists(key)) {
            return I18n.get(key);
        }
        // Strip _waterlogged suffix and compose cleanly
        if (norm.endsWith("_waterlogged")) {
            String base = norm.substring(0, norm.length() - "_waterlogged".length());
            String baseKey = "vrf.placeholder." + base;
            String baseName = I18n.exists(baseKey) ? I18n.get(baseKey) : prettifyPath(base);
            return I18n.get("vrf.placeholder.waterlogged_fmt", baseName);
        }
        return prettifyPath(norm);
    }

    public static String translateDecorPool(String shortPool) {
        if (shortPool == null || shortPool.isEmpty()) return "";
        String p = stripNamespace(shortPool).toLowerCase(Locale.ROOT);
        if (p.startsWith("vault/decor/")) p = p.substring("vault/decor/".length());
        if (p.startsWith("vault/")) p = p.substring("vault/".length());

        // Highlighter room-specific structures (e.g. highlighter/lakes2/structure4)
        if (p.startsWith("highlighter/")) {
            String rest = p.substring("highlighter/".length());
            String roomPart = rest.contains("/") ? rest.substring(0, rest.indexOf('/')) : rest;
            String roomLabel = translateRoomLeaf(roomPart);
            return I18n.get("vrf.decor.highlighter_fmt", roomLabel);
        }
        if (p.startsWith("raw/farm")) return I18n.get("vrf.decor.raw_farm");
        if (p.startsWith("raw/quarry")) return I18n.get("vrf.decor.raw_quarry");
        if (p.startsWith("raw/chromatic_caves")) return I18n.get("vrf.decor.raw_chromatic");
        if (p.startsWith("raw/end")) return I18n.get("vrf.decor.raw_end");
        if (p.startsWith("crystal_caves")) return I18n.get("vrf.decor.crystal_caves");
        if (p.startsWith("generic/ore")) return I18n.get("vrf.decor.generic_ore");
        if (p.startsWith("generic/omega")) return I18n.get("vrf.decor.generic_omega");
        if (p.startsWith("generic/")) return I18n.get("vrf.decor.generic_poi");
        if (p.startsWith("village")) return I18n.get("vrf.decor.village");
        if (p.startsWith("mine")) return I18n.get("vrf.decor.mine");
        if (p.startsWith("mush_room")) return I18n.get("vrf.decor.mush_room");
        if (p.startsWith("omega_digsite")) return I18n.get("vrf.decor.digsite");
        if (p.startsWith("dragon")) return I18n.get("vrf.decor.dragon");
        if (p.startsWith("factory")) return I18n.get("vrf.decor.factory");
        if (p.startsWith("wildwest")) return I18n.get("vrf.decor.wildwest");
        if (p.startsWith("cove")) return I18n.get("vrf.decor.cove");
        if (p.startsWith("painting")) return I18n.get("vrf.decor.painting");
        if (p.startsWith("pixel")) return I18n.get("vrf.decor.pixel");
        if (p.startsWith("temple")) return I18n.get("vrf.decor.temple");
        if (p.startsWith("vendor")) return I18n.get("vrf.decor.vendor");
        if (p.startsWith("x-spot") || p.startsWith("x-mark")) return I18n.get("vrf.decor.xmark");
        if (p.startsWith("altars")) return I18n.get("vrf.decor.altars");
        if (p.startsWith("objectives")) return I18n.get("vrf.decor.objectives");
        return I18n.get("vrf.decor.fallback");
    }

    private static String translateRoomLeaf(String leaf) {
        if ("mustard_s".equals(leaf)) {
            return I18n.exists("vrf.room_family.mustard") ? I18n.get("vrf.room_family.mustard") : leaf;
        }
        if ("mushroom4".equals(leaf)) {
            return I18n.exists("vrf.room_family.mushroom_forest") ? I18n.get("vrf.room_family.mushroom_forest") + " 4" : leaf;
        }
        Matcher m = TRAILING_NUM.matcher(leaf);
        if (m.matches() && !m.group(1).isEmpty()) {
            String key = "vrf.room_family." + m.group(1);
            if (I18n.exists(key)) return I18n.get(key) + " " + m.group(2);
        }
        String key = "vrf.room_family." + leaf;
        return I18n.exists(key) ? I18n.get(key) : prettifyPath(leaf);
    }

    public static String getCategoryLabel(RoomCategory cat) {
        String key = "vrf.category." + cat.name().toLowerCase(Locale.ROOT);
        return I18n.exists(key) ? I18n.get(key) : cat.name();
    }

    public static int getCategoryColor(RoomCategory cat) {
        return switch (cat) {
            case OMEGA -> 0xFF39C97C;
            case CHALLENGE -> 0xFFF2A138;
            case RAW -> 0xFF38B6E8;
            case COMMON -> 0xFF7B88A0;
            case EPIC -> 0xFFC56CF0;
            case SPECIAL -> 0xFFE85D75;
            case START -> 0xFF66A3FF;
            case TUNNEL -> 0xFF8C8C8C;
            case DUNGEON -> 0xFFD96459;
            case OTHER -> 0xFF7A8090;
        };
    }

    public static String getThemeTypeLabel(ThemeType type) {
        String key = "vrf.theme_type." + type.name().toLowerCase(Locale.ROOT);
        return I18n.exists(key) ? I18n.get(key) : type.name();
    }

    public static int getThemeTypeColor(ThemeType type) {
        return switch (type) {
            case CLASSIC -> 0xFF6488C4;
            case RAW -> 0xFF2EA8CC;
            case DIY -> 0xFFB884E0;
            case RAID -> 0xFFE0643C;
            case GREED -> 0xFFD9B434;
            case SPECIAL -> 0xFFD45B7A;
        };
    }

    public static String getSourceLabel(SourceKind kind) {
        String key = "vrf.source." + kind.name().toLowerCase(Locale.ROOT);
        return I18n.exists(key) ? I18n.get(key) : kind.name();
    }

    public static int getSourceColor(SourceKind kind) {
        return switch (kind) {
            case ROOM_BLOCK -> 0xFF56C271;
            case JIGSAW_DECOR -> 0xFF9F7AEA;
            case CHEST_LOOT -> 0xFFE6B84C;
            case BLOCK_DROP -> 0xFF4FD1C5;
        };
    }

    public static String formatPercent(double prob) {
        double pct = prob * 100.0;
        if (pct >= 99.95) return "100%";
        if (pct >= 10.0) return String.format(Locale.ROOT, "%.1f%%", pct);
        if (pct >= 0.1) return String.format(Locale.ROOT, "%.2f%%", pct);
        if (pct > 0.0) return "<0.1%";
        return "0%";
    }

    public static String formatExpected(double value) {
        if (value >= 100.0) return String.format(Locale.ROOT, "%.0f", value);
        if (value >= 10.0) return String.format(Locale.ROOT, "%.1f", value);
        if (value >= 0.1) return String.format(Locale.ROOT, "%.2f", value);
        if (value > 0.0) return String.format(Locale.ROOT, "%.3f", value);
        return "0";
    }

    public static String truncate(Font font, String text, int maxWidth) {
        if (text == null || maxWidth <= 6) return "";
        if (font.width(text) <= maxWidth) return text;
        String ellipsis = "...";
        int ew = font.width(ellipsis);
        return font.plainSubstrByWidth(text, Math.max(0, maxWidth - ew)) + ellipsis;
    }

    public static int ensureVisibleThemeColor(int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        if (r + g + b < 75) {
            return 0xFF6880A4;
        }
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static String prettifyPath(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String[] parts = raw.replace('/', ' ').replace('_', ' ').split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
        }
        return sb.toString();
    }
}
