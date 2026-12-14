package com.vaulthunter.resourcefinder.data;

import com.google.gson.*;
import com.vaulthunter.resourcefinder.data.VaultGenModels.BlockKey;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses Vault Hunters 3 palette JSONs and simulates exact block transformation
 * probability distributions through a palette chain at a given Vault level.
 */
public final class PaletteSimulator {

    private static final Pattern LOOT_TABLE_PATTERN =
            Pattern.compile("LootTable\\s*:\\s*\"?([a-zA-Z0-9_./:-]+)\"?");

    public record BlockToken(
            String blockId,
            String placeholderType, // lowercase, non-null only if blockId == "the_vault:placeholder"
            String stateTag,        // compact sorted k=v props (empty if none)
            String lootTable        // non-null if block has a LootTable NBT tag
    ) {
        public static BlockToken fromBlockKey(BlockKey key) {
            return new BlockToken(
                    key.blockId(),
                    key.placeholderType(),
                    key.blockStateTag() == null ? "" : key.blockStateTag(),
                    key.lootTable()
            );
        }

        public boolean isAir() {
            return "minecraft:air".equals(blockId)
                    || "minecraft:cave_air".equals(blockId)
                    || "minecraft:void_air".equals(blockId)
                    || "minecraft:structure_void".equals(blockId);
        }
    }

    public record SimOutcome(
            Map<BlockToken, Double> distribution,
            List<String> ruleNotes
    ) {}

    private sealed interface Proc permits RefProc, WeightedProc, PlaceholderProc, LeveledProc {}

    private record RefProc(String paletteId) implements Proc {}

    private record BlockMatcher(
            String blockId,
            Map<String, String> requiredProps,
            String requiredLootTable
    ) {
        boolean matches(BlockToken token) {
            if (!blockId.equals(token.blockId())) return false;
            if (requiredLootTable != null && !requiredLootTable.equals(token.lootTable())) {
                return false;
            }
            if (requiredProps.isEmpty()) return true;
            // Check placeholder shortcut
            if ("the_vault:placeholder".equals(blockId) && requiredProps.containsKey("type")) {
                String want = requiredProps.get("type").toLowerCase(Locale.ROOT);
                if (token.placeholderType() == null || !want.equals(token.placeholderType())) {
                    return false;
                }
                if (requiredProps.size() == 1) return true;
            }
            if (token.stateTag().isEmpty()) return false;
            for (Map.Entry<String, String> e : requiredProps.entrySet()) {
                String needle = e.getKey() + "=" + e.getValue();
                if (!containsProp(token.stateTag(), needle)) {
                    return false;
                }
            }
            return true;
        }

        private static boolean containsProp(String stateTag, String needle) {
            int idx = stateTag.indexOf(needle);
            while (idx >= 0) {
                boolean leftOk = idx == 0 || stateTag.charAt(idx - 1) == ',';
                int end = idx + needle.length();
                boolean rightOk = end == stateTag.length() || stateTag.charAt(end) == ',';
                if (leftOk && rightOk) return true;
                idx = stateTag.indexOf(needle, idx + 1);
            }
            return false;
        }
    }

    private record WeightedOut(BlockToken token, double weight) {}

    private record WeightedProc(
            String sourcePalette,
            List<BlockMatcher> matchers,
            List<WeightedOut> outputs,
            double totalWeight
    ) implements Proc {}

    private record PlaceholderLevel(
            int level,
            double probability,
            List<WeightedOut> success,
            double successTotal,
            List<WeightedOut> failure,
            double failureTotal
    ) {}

    private record PlaceholderProc(
            String sourcePalette,
            String targetTypeLower,
            List<PlaceholderLevel> levels
    ) implements Proc {}

    private record LeveledEntry(int level, Proc proc) {}

    private record LeveledProc(List<LeveledEntry> entries) implements Proc {}

    private final Map<String, List<Proc>> palettes = new HashMap<>();
    private final Map<CacheKey, SimOutcome> cache = new ConcurrentHashMap<>();

    private record CacheKey(BlockToken source, List<String> paletteChain, int vaultLevel) {}

    public void loadPalette(String paletteId, Path jsonPath) {
        if (jsonPath == null || !Files.exists(jsonPath)) return;
        try (Reader reader = Files.newBufferedReader(jsonPath, StandardCharsets.UTF_8)) {
            JsonElement root = JsonParser.parseReader(reader);
            if (!root.isJsonObject()) return;
            JsonObject obj = root.getAsJsonObject();
            JsonArray arr = obj.getAsJsonArray("tile_processors");
            if (arr == null) {
                palettes.put(paletteId, Collections.emptyList());
                return;
            }
            List<Proc> procs = new ArrayList<>(arr.size());
            String shortName = shortId(paletteId);
            for (JsonElement el : arr) {
                Proc p = parseProc(shortName, el);
                if (p != null) procs.add(p);
            }
            palettes.put(paletteId, procs);
        } catch (IOException | JsonParseException ignored) {
            // Skip malformed optional palette files gracefully
        }
    }

    public int paletteCount() {
        return palettes.size();
    }

    public void clearCache() {
        cache.clear();
    }

    /**
     * Simulates a single source block token through the ordered palette chain at vaultLevel.
     */
    public SimOutcome simulate(BlockToken source, List<String> paletteChain, int vaultLevel) {
        if (paletteChain == null || paletteChain.isEmpty()) {
            return new SimOutcome(Map.of(source, 1.0), Collections.emptyList());
        }
        CacheKey key = new CacheKey(source, paletteChain, vaultLevel);
        SimOutcome cached = cache.get(key);
        if (cached != null) return cached;

        Map<BlockToken, Double> dist = new LinkedHashMap<>();
        dist.put(source, 1.0);
        List<String> notes = new ArrayList<>();
        Set<String> activeStack = new HashSet<>();

        for (String palId : paletteChain) {
            dist = applyPalette(palId, dist, vaultLevel, notes, activeStack);
            if (dist.isEmpty()) break;
        }

        // Prune tiny floating-point dust
        dist.entrySet().removeIf(e -> e.getValue() <= 1e-9);
        SimOutcome outcome = new SimOutcome(
                Collections.unmodifiableMap(dist),
                notes.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(notes)
        );
        if (cache.size() >= 32768) {
            cache.clear();
        }
        cache.put(key, outcome);
        return outcome;
    }

    private Map<BlockToken, Double> applyPalette(
            String paletteId,
            Map<BlockToken, Double> dist,
            int vaultLevel,
            List<String> notes,
            Set<String> stack
    ) {
        if (paletteId == null || !stack.add(paletteId)) return dist;
        try {
            List<Proc> procs = palettes.get(paletteId);
            if (procs == null || procs.isEmpty()) return dist;
            Map<BlockToken, Double> current = dist;
            for (Proc proc : procs) {
                current = applyProc(proc, current, vaultLevel, notes, stack);
                if (current.isEmpty()) break;
            }
            return current;
        } finally {
            stack.remove(paletteId);
        }
    }

    private Map<BlockToken, Double> applyProc(
            Proc proc,
            Map<BlockToken, Double> dist,
            int vaultLevel,
            List<String> notes,
            Set<String> stack
    ) {
        if (proc instanceof RefProc ref) {
            return applyPalette(ref.paletteId(), dist, vaultLevel, notes, stack);
        }
        if (proc instanceof LeveledProc lp) {
            Proc chosen = pickLeveledProc(lp.entries(), vaultLevel);
            return chosen == null ? dist : applyProc(chosen, dist, vaultLevel, notes, stack);
        }
        if (proc instanceof WeightedProc wp) {
            if (wp.totalWeight() <= 0 || wp.outputs().isEmpty()) return dist;
            boolean anyMatch = false;
            for (BlockToken t : dist.keySet()) {
                if (matchesAny(wp.matchers(), t)) {
                    anyMatch = true;
                    break;
                }
            }
            if (!anyMatch) return dist;

            Map<BlockToken, Double> next = new LinkedHashMap<>();
            for (Map.Entry<BlockToken, Double> entry : dist.entrySet()) {
                BlockToken token = entry.getKey();
                double prob = entry.getValue();
                if (prob <= 1e-9) continue;
                if (matchesAny(wp.matchers(), token)) {
                    double selfKeep = 0.0;
                    for (WeightedOut out : wp.outputs()) {
                        double share = out.weight() / wp.totalWeight();
                        if (out.token().blockId().equals(token.blockId())) {
                            selfKeep += share;
                        }
                        if (!out.token().isAir()) {
                            next.merge(out.token(), prob * share, Double::sum);
                        }
                    }
                    if (notes.size() < 4) {
                        if (selfKeep > 0 && selfKeep < 0.999) {
                            notes.add(String.format(Locale.ROOT, "keep|%.1f", selfKeep * 100.0));
                        } else if (selfKeep <= 0) {
                            notes.add("replace");
                        }
                    }
                } else {
                    next.merge(token, prob, Double::sum);
                }
            }
            return next;
        }
        if (proc instanceof PlaceholderProc pp) {
            boolean anyMatch = false;
            for (BlockToken t : dist.keySet()) {
                if ("the_vault:placeholder".equals(t.blockId())
                        && pp.targetTypeLower().equals(t.placeholderType())) {
                    anyMatch = true;
                    break;
                }
            }
            if (!anyMatch) return dist;

            PlaceholderLevel lvl = pickPlaceholderLevel(pp.levels(), vaultLevel);
            if (lvl == null) return dist;

            Map<BlockToken, Double> next = new LinkedHashMap<>();
            for (Map.Entry<BlockToken, Double> entry : dist.entrySet()) {
                BlockToken token = entry.getKey();
                double prob = entry.getValue();
                if (prob <= 1e-9) continue;
                if ("the_vault:placeholder".equals(token.blockId())
                        && pp.targetTypeLower().equals(token.placeholderType())) {
                    double pSucc = Math.max(0.0, Math.min(1.0, lvl.probability()));
                    double pFail = 1.0 - pSucc;
                    if (pSucc > 0 && lvl.successTotal() > 0) {
                        for (WeightedOut out : lvl.success()) {
                            if (!out.token().isAir()) {
                                next.merge(out.token(), prob * pSucc * (out.weight() / lvl.successTotal()), Double::sum);
                            }
                        }
                    }
                    if (pFail > 0 && lvl.failureTotal() > 0) {
                        for (WeightedOut out : lvl.failure()) {
                            if (!out.token().isAir()) {
                                next.merge(out.token(), prob * pFail * (out.weight() / lvl.failureTotal()), Double::sum);
                            }
                        }
                    }
                    if (notes.size() < 4) {
                        notes.add(String.format(Locale.ROOT, "placeholder|%s|%.1f",
                                pp.targetTypeLower(), pSucc * 100.0));
                    }
                } else {
                    next.merge(token, prob, Double::sum);
                }
            }
            return next;
        }
        return dist;
    }

    private static boolean matchesAny(List<BlockMatcher> matchers, BlockToken token) {
        for (BlockMatcher m : matchers) {
            if (m.matches(token)) return true;
        }
        return false;
    }

    private static Proc pickLeveledProc(List<LeveledEntry> entries, int vaultLevel) {
        Proc best = null;
        int bestLvl = Integer.MIN_VALUE;
        for (LeveledEntry e : entries) {
            if (e.level() <= vaultLevel && e.level() >= bestLvl) {
                bestLvl = e.level();
                best = e.proc();
            }
        }
        if (best == null && !entries.isEmpty()) {
            return entries.get(0).proc();
        }
        return best;
    }

    private static PlaceholderLevel pickPlaceholderLevel(List<PlaceholderLevel> levels, int vaultLevel) {
        PlaceholderLevel best = null;
        int bestLvl = Integer.MIN_VALUE;
        for (PlaceholderLevel l : levels) {
            if (l.level() <= vaultLevel && l.level() >= bestLvl) {
                bestLvl = l.level();
                best = l;
            }
        }
        if (best == null && !levels.isEmpty()) {
            return levels.get(0);
        }
        return best;
    }

    private static Proc parseProc(String sourcePalette, JsonElement el) {
        if (!el.isJsonObject()) return null;
        JsonObject obj = el.getAsJsonObject();
        String type = optString(obj, "type");
        if (type == null) return null;

        switch (type) {
            case "reference" -> {
                String id = optString(obj, "id");
                return (id != null && !id.isEmpty()) ? new RefProc(id) : null;
            }
            case "weighted_target" -> {
                List<BlockMatcher> matchers = parseTargets(obj.get("target"));
                if (matchers.isEmpty()) return null;
                List<WeightedOut> outputs = parseOutputs(obj.get("output"));
                double tot = outputs.stream().mapToDouble(WeightedOut::weight).sum();
                if (tot <= 0) return null;
                return new WeightedProc(sourcePalette, matchers, outputs, tot);
            }
            case "placeholder" -> {
                String tgt = optString(obj, "target");
                JsonArray levelsArr = obj.getAsJsonArray("levels");
                if (tgt == null || levelsArr == null || levelsArr.isEmpty()) return null;
                List<PlaceholderLevel> levels = new ArrayList<>();
                for (JsonElement le : levelsArr) {
                    if (!le.isJsonObject()) continue;
                    JsonObject lo = le.getAsJsonObject();
                    int lvl = lo.has("level") ? lo.get("level").getAsInt() : 0;
                    double prob = lo.has("probability") ? lo.get("probability").getAsDouble() : 1.0;
                    List<WeightedOut> succ = parseOutputs(lo.get("success"));
                    List<WeightedOut> fail = parseOutputs(lo.get("failure"));
                    double st = succ.stream().mapToDouble(WeightedOut::weight).sum();
                    double ft = fail.stream().mapToDouble(WeightedOut::weight).sum();
                    levels.add(new PlaceholderLevel(lvl, prob, succ, st, fail, ft));
                }
                levels.sort(Comparator.comparingInt(PlaceholderLevel::level));
                return new PlaceholderProc(sourcePalette, tgt.toLowerCase(Locale.ROOT), levels);
            }
            case "leveled" -> {
                JsonArray levelsArr = obj.getAsJsonArray("levels");
                if (levelsArr == null || levelsArr.isEmpty()) return null;
                List<LeveledEntry> entries = new ArrayList<>();
                for (JsonElement le : levelsArr) {
                    if (!le.isJsonObject()) continue;
                    JsonObject lo = le.getAsJsonObject();
                    int lvl = lo.has("level") ? lo.get("level").getAsInt() : 0;
                    Proc sub = parseProc(sourcePalette, lo);
                    if (sub != null) {
                        entries.add(new LeveledEntry(lvl, sub));
                    }
                }
                entries.sort(Comparator.comparingInt(LeveledEntry::level));
                return entries.isEmpty() ? null : new LeveledProc(entries);
            }
            default -> {
                // template_stack_tile, template_stack_spawner, spawner_element do not change block identity
                return null;
            }
        }
    }

    private static List<BlockMatcher> parseTargets(JsonElement targetEl) {
        if (targetEl == null || targetEl.isJsonNull()) return Collections.emptyList();
        List<BlockMatcher> out = new ArrayList<>();
        if (targetEl.isJsonPrimitive()) {
            BlockMatcher m = parseBlockMatcher(targetEl.getAsString());
            if (m != null) out.add(m);
        } else if (targetEl.isJsonArray()) {
            for (JsonElement e : targetEl.getAsJsonArray()) {
                if (e.isJsonPrimitive()) {
                    BlockMatcher m = parseBlockMatcher(e.getAsString());
                    if (m != null) out.add(m);
                }
            }
        }
        return out;
    }

    private static List<WeightedOut> parseOutputs(JsonElement outputEl) {
        if (outputEl == null || outputEl.isJsonNull()) return Collections.emptyList();
        List<WeightedOut> out = new ArrayList<>();
        if (outputEl.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : outputEl.getAsJsonObject().entrySet()) {
                if (!e.getValue().isJsonPrimitive()) continue;
                double w = e.getValue().getAsDouble();
                if (w <= 0) continue;
                BlockToken tok = parseBlockSpec(e.getKey());
                if (tok != null) {
                    out.add(new WeightedOut(tok, w));
                }
            }
        } else if (outputEl.isJsonArray()) {
            for (JsonElement e : outputEl.getAsJsonArray()) {
                if (e.isJsonObject()) {
                    JsonObject obj = e.getAsJsonObject();
                    String blockStr = optString(obj, "block");
                    double w = obj.has("weight") ? obj.get("weight").getAsDouble() : 1.0;
                    if (blockStr != null && w > 0) {
                        BlockToken tok = parseBlockSpec(blockStr);
                        if (tok != null) {
                            out.add(new WeightedOut(tok, w));
                        }
                    }
                } else if (e.isJsonPrimitive()) {
                    BlockToken tok = parseBlockSpec(e.getAsString());
                    if (tok != null) {
                        out.add(new WeightedOut(tok, 1.0));
                    }
                }
            }
        }
        return out;
    }

    static BlockMatcher parseBlockMatcher(String spec) {
        if (spec == null) return null;
        spec = spec.trim();
        if (spec.isEmpty() || spec.startsWith("@")) return null;
        ParsedSpec ps = parseRawSpec(spec);
        if (ps == null) return null;
        return new BlockMatcher(ps.blockId(), ps.props(), ps.lootTable());
    }

    public static BlockToken parseBlockSpec(String spec) {
        if (spec == null) return null;
        spec = spec.trim();
        if (spec.isEmpty()) return null;
        ParsedSpec ps = parseRawSpec(spec);
        if (ps == null) return null;
        String phType = null;
        if ("the_vault:placeholder".equals(ps.blockId()) && ps.props().containsKey("type")) {
            phType = ps.props().get("type").toLowerCase(Locale.ROOT);
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : ps.props().entrySet()) {
            if (sb.length() > 0) sb.append(',');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return new BlockToken(ps.blockId(), phType, sb.toString(), ps.lootTable());
    }

    private record ParsedSpec(String blockId, TreeMap<String, String> props, String lootTable) {}

    private static ParsedSpec parseRawSpec(String spec) {
        int braceIdx = spec.indexOf('{');
        String nbtPart = braceIdx >= 0 ? spec.substring(braceIdx) : null;
        String beforeNbt = braceIdx >= 0 ? spec.substring(0, braceIdx) : spec;

        int bracketIdx = beforeNbt.indexOf('[');
        String propsPart = null;
        String idPart = beforeNbt;
        if (bracketIdx >= 0) {
            int closeBracket = beforeNbt.indexOf(']', bracketIdx);
            idPart = beforeNbt.substring(0, bracketIdx);
            propsPart = closeBracket > bracketIdx
                    ? beforeNbt.substring(bracketIdx + 1, closeBracket)
                    : beforeNbt.substring(bracketIdx + 1);
        }
        idPart = idPart.trim();
        if (idPart.isEmpty()) return null;
        if (!idPart.contains(":")) {
            idPart = "minecraft:" + idPart;
        }

        TreeMap<String, String> props = new TreeMap<>();
        if (propsPart != null && !propsPart.isBlank()) {
            for (String pair : propsPart.split(",")) {
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    props.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
                }
            }
        }

        String lootTable = null;
        if (nbtPart != null) {
            Matcher m = LOOT_TABLE_PATTERN.matcher(nbtPart);
            if (m.find()) {
                lootTable = m.group(1);
            }
        }
        return new ParsedSpec(idPart, props, lootTable);
    }

    private static String optString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : null;
    }

    private static String shortId(String id) {
        if (id == null) return "";
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }
}
