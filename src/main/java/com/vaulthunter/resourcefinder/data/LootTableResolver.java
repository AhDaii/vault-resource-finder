package com.vaulthunter.resourcefinder.data;

import com.google.gson.*;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Parses Vault Hunters 3 loot_tables and loot_pools JSONs and computes per-container
 * expected drop counts and hit probabilities for every item.
 */
public final class LootTableResolver {

    public record LootDropStat(
            String itemId,
            double expectedPerContainer,
            double probAtLeastOnePerContainer
    ) {}

    private final Map<String, JsonArray> lootPools = new HashMap<>();
    private final Map<String, Map<String, LootDropStat>> resolvedTables = new HashMap<>();
    private final Map<String, Map<String, LootDropStat>> itemToTables = new HashMap<>();

    public void loadLootPool(String poolId, Path jsonPath) {
        if (jsonPath == null || !Files.exists(jsonPath)) return;
        try (Reader r = Files.newBufferedReader(jsonPath, StandardCharsets.UTF_8)) {
            JsonElement el = JsonParser.parseReader(r);
            if (el.isJsonArray()) {
                lootPools.put(poolId, el.getAsJsonArray());
            } else if (el.isJsonObject() && el.getAsJsonObject().has("pool")) {
                lootPools.put(poolId, el.getAsJsonObject().getAsJsonArray("pool"));
            }
        } catch (IOException | JsonParseException ignored) {
        }
    }

    public void loadLootTable(String tableId, Path jsonPath) {
        if (jsonPath == null || !Files.exists(jsonPath)) return;
        try (Reader r = Files.newBufferedReader(jsonPath, StandardCharsets.UTF_8)) {
            JsonElement el = JsonParser.parseReader(r);
            if (!el.isJsonObject()) return;
            JsonArray entries = el.getAsJsonObject().getAsJsonArray("entries");
            if (entries == null || entries.isEmpty()) {
                resolvedTables.put(tableId, Collections.emptyMap());
                return;
            }
            Map<String, double[]> accum = new HashMap<>(); // itemId -> [expectedCount, probMiss]
            for (JsonElement entryEl : entries) {
                if (!entryEl.isJsonObject()) continue;
                JsonObject entryObj = entryEl.getAsJsonObject();
                double expectedRolls = expectedRollCount(entryObj.get("roll"));
                if (expectedRolls <= 0) continue;
                JsonArray poolArr = entryObj.getAsJsonArray("pool");
                if (poolArr == null || poolArr.isEmpty()) continue;

                // Per single roll distribution: itemId -> [probHitInOneRoll, expectedCountInOneRoll]
                Map<String, double[]> oneRoll = new HashMap<>();
                expandPool(poolArr, 1.0, oneRoll, new HashSet<>());

                for (Map.Entry<String, double[]> re : oneRoll.entrySet()) {
                    String itemId = re.getKey();
                    double pOne = Math.min(1.0, re.getValue()[0]);
                    double expOne = re.getValue()[1];
                    double[] a = accum.computeIfAbsent(itemId, k -> new double[]{0.0, 1.0});
                    a[0] += expectedRolls * expOne;
                    a[1] *= Math.pow(Math.max(0.0, 1.0 - pOne), expectedRolls);
                }
            }

            Map<String, LootDropStat> result = new HashMap<>(accum.size() * 2);
            for (Map.Entry<String, double[]> e : accum.entrySet()) {
                double exp = e.getValue()[0];
                double pHit = Math.max(0.0, Math.min(1.0, 1.0 - e.getValue()[1]));
                if (exp > 1e-9 || pHit > 1e-9) {
                    String itemId = e.getKey().intern();
                    LootDropStat stat = new LootDropStat(itemId, exp, pHit);
                    result.put(itemId, stat);
                    itemToTables.computeIfAbsent(itemId, k -> new HashMap<>()).put(tableId.intern(), stat);
                }
            }
            resolvedTables.put(tableId.intern(), Collections.unmodifiableMap(result));
        } catch (IOException | JsonParseException ignored) {
        }
    }

    public Map<String, LootDropStat> getLootTable(String tableId) {
        if (tableId == null) return Collections.emptyMap();
        return resolvedTables.getOrDefault(tableId, Collections.emptyMap());
    }

    /**
     * Returns map of lootTableId -> LootDropStat for all loot tables that can drop itemId.
     */
    public Map<String, LootDropStat> getTablesForItem(String itemId) {
        if (itemId == null) return Collections.emptyMap();
        return itemToTables.getOrDefault(itemId, Collections.emptyMap());
    }

    public int lootTableCount() {
        return resolvedTables.size();
    }

    private void expandPool(JsonArray poolArr, double scaleProb, Map<String, double[]> oneRoll, Set<String> seenPools) {
        double totalWeight = 0.0;
        for (JsonElement e : poolArr) {
            if (!e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            double w = o.has("weight") ? o.get("weight").getAsDouble() : 1.0;
            if (w > 0) totalWeight += w;
        }
        if (totalWeight <= 0) return;

        for (JsonElement e : poolArr) {
            if (!e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            double w = o.has("weight") ? o.get("weight").getAsDouble() : 1.0;
            if (w <= 0) continue;
            double p = scaleProb * (w / totalWeight);

            if (o.has("pool") && o.get("pool").isJsonArray()) {
                expandPool(o.getAsJsonArray("pool"), p, oneRoll, seenPools);
            } else if (o.has("reference") && o.get("reference").isJsonPrimitive()) {
                String refId = o.get("reference").getAsString();
                JsonArray refPool = lootPools.get(refId);
                if (refPool != null && seenPools.add(refId)) {
                    expandPool(refPool, p, oneRoll, seenPools);
                    seenPools.remove(refId);
                }
            } else if (o.has("item") && o.get("item").isJsonObject()) {
                JsonObject itemObj = o.getAsJsonObject("item");
                if (!itemObj.has("id") || !itemObj.get("id").isJsonPrimitive()) continue;
                String itemId = itemObj.get("id").getAsString();
                if (itemId.isEmpty() || "minecraft:air".equals(itemId)) continue;
                if (!itemId.contains(":")) itemId = "minecraft:" + itemId;
                double count = expectedRollCount(itemObj.get("count"));
                if (count <= 0) count = 1.0;
                double[] v = oneRoll.computeIfAbsent(itemId, k -> new double[]{0.0, 0.0});
                v[0] += p;
                v[1] += p * count;
            }
        }
    }

    private static double expectedRollCount(JsonElement rollEl) {
        if (rollEl == null || rollEl.isJsonNull()) return 1.0;
        if (rollEl.isJsonPrimitive()) return rollEl.getAsDouble();
        if (!rollEl.isJsonObject()) return 1.0;
        JsonObject o = rollEl.getAsJsonObject();
        String type = o.has("type") ? o.get("type").getAsString() : "constant";
        return switch (type) {
            case "constant" -> o.has("count") ? o.get("count").getAsDouble() : 1.0;
            case "uniform" -> {
                double min = o.has("min") ? o.get("min").getAsDouble() : 1.0;
                double max = o.has("max") ? o.get("max").getAsDouble() : min;
                yield 0.5 * (min + max);
            }
            case "trapezoidal" -> {
                double min = o.has("min") ? o.get("min").getAsDouble() : 1.0;
                double max = o.has("max") ? o.get("max").getAsDouble() : min;
                yield 0.5 * (min + max);
            }
            case "binomial" -> {
                double trials = o.has("trials") ? o.get("trials").getAsDouble() : 1.0;
                double prob = o.has("probability") ? o.get("probability").getAsDouble() : 0.5;
                yield trials * prob;
            }
            default -> {
                if (o.has("count")) yield o.get("count").getAsDouble();
                if (o.has("min") && o.has("max")) {
                    yield 0.5 * (o.get("min").getAsDouble() + o.get("max").getAsDouble());
                }
                yield 1.0;
            }
        };
    }
}
