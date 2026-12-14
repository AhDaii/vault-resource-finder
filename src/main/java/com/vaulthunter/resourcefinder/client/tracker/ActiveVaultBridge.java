package com.vaulthunter.resourcefinder.client.tracker;

import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.UUID;

/**
 * Zero-hard-dependency reflection bridge into Vault Hunters 3's client-synced {@code ClientVaults.getActive()}.
 * Safely reads active Vault UUID, theme ID, level, and room grid cell size (default 47x47)
 * in both singleplayer and multiplayer servers without requiring server installation.
 */
public final class ActiveVaultBridge {

    public enum LevelSource {
        VAULT,
        PLAYER,
        DEFAULT
    }

    public record LevelContext(
            int level,
            LevelSource source,
            String activeThemeId
    ) {}

    public record ActiveVaultInfo(
            boolean inVault,
            String vaultId,
            String themeId,
            int vaultLevel,
            int cellSizeX,
            int cellSizeZ
    ) {
        public static final ActiveVaultInfo NONE = new ActiveVaultInfo(false, "", "", 0, 47, 47);
    }

    private static boolean initialized = false;
    private static boolean available = false;

    private static Method clientVaultsGetActive;
    private static Method dataObjectGet;
    private static Method dataObjectHas;
    private static Method vaultLevelGet;
    private static Field playerVaultLevelField;

    private static Object vaultKeyId;
    private static Object vaultKeyLevel;
    private static Object vaultKeyWorld;
    private static Object worldKeyTheme;
    private static Object worldKeyGenerator;
    private static Class<?> gridGeneratorClass;
    private static Object gridKeyCellX;
    private static Object gridKeyCellZ;

    private ActiveVaultBridge() {}

    private static void ensureInit() {
        if (initialized) return;
        initialized = true;
        if (!ModList.get().isLoaded("the_vault")) return;
        try {
            Class<?> barOverlayCls = Class.forName("iskallia.vault.client.gui.overlay.VaultBarOverlay");
            playerVaultLevelField = barOverlayCls.getField("vaultLevel");
        } catch (Throwable ignored) {
            playerVaultLevelField = null;
        }
        try {
            Class<?> clientVaultsCls = Class.forName("iskallia.vault.core.vault.ClientVaults");
            Class<?> vaultCls = Class.forName("iskallia.vault.core.vault.Vault");
            Class<?> worldMgrCls = Class.forName("iskallia.vault.core.vault.WorldManager");
            Class<?> vaultLevelCls = Class.forName("iskallia.vault.core.vault.VaultLevel");
            Class<?> iDataObjCls = Class.forName("iskallia.vault.core.data.IDataObject");
            Class<?> fieldKeyCls = Class.forName("iskallia.vault.core.data.key.GenericFieldKey");
            gridGeneratorClass = Class.forName("iskallia.vault.core.world.generator.GridGenerator");

            clientVaultsGetActive = clientVaultsCls.getMethod("getActive");
            dataObjectGet = iDataObjCls.getMethod("get", fieldKeyCls);
            dataObjectHas = iDataObjCls.getMethod("has", fieldKeyCls);
            vaultLevelGet = vaultLevelCls.getMethod("get");

            vaultKeyId = staticField(vaultCls, "ID");
            vaultKeyLevel = staticField(vaultCls, "LEVEL");
            vaultKeyWorld = staticField(vaultCls, "WORLD");
            worldKeyTheme = staticField(worldMgrCls, "THEME");
            worldKeyGenerator = staticField(worldMgrCls, "GENERATOR");
            gridKeyCellX = staticField(gridGeneratorClass, "CELL_X");
            gridKeyCellZ = staticField(gridGeneratorClass, "CELL_Z");

            available = true;
        } catch (Throwable ignored) {
            available = false;
        }
    }

    /**
     * Reads the local player's synced Vault level from {@code VaultBarOverlay.vaultLevel}.
     * Returns -1 when not in a world or when {@code the_vault} is unavailable.
     */
    public static int getPlayerVaultLevel() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return -1;
        ensureInit();
        if (playerVaultLevelField == null) return -1;
        try {
            int val = playerVaultLevelField.getInt(null);
            return clampLevel(val);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /**
     * Pure context resolver: uses the active Vault's level while inside a Vault,
     * the player's Vault level while outside a Vault, or Lv.25 fallback if unavailable.
     */
    public static LevelContext resolveLevelContext(
            boolean inVault,
            int activeVaultLevel,
            String activeThemeId,
            int playerVaultLevel
    ) {
        if (inVault) {
            int lvl = activeVaultLevel >= 0 ? clampLevel(activeVaultLevel)
                    : (playerVaultLevel >= 0 ? clampLevel(playerVaultLevel) : 25);
            return new LevelContext(lvl, LevelSource.VAULT, activeThemeId == null ? "" : activeThemeId);
        }
        if (playerVaultLevel >= 0) {
            return new LevelContext(clampLevel(playerVaultLevel), LevelSource.PLAYER, "");
        }
        return new LevelContext(25, LevelSource.DEFAULT, "");
    }

    public static LevelContext resolveCurrentLevelContext() {
        ActiveVaultInfo active = getActiveVault();
        int playerLvl = getPlayerVaultLevel();
        return resolveLevelContext(active.inVault(), active.vaultLevel(), active.themeId(), playerLvl);
    }

    private static int clampLevel(int level) {
        return Math.max(0, Math.min(100, level));
    }

    private static Object staticField(Class<?> cls, String name) throws Exception {
        Field f = cls.getField(name);
        return f.get(null);
    }

    private static Object getFieldVal(Object dataObj, Object fieldKey) {
        if (dataObj == null || fieldKey == null) return null;
        try {
            Boolean present = (Boolean) dataObjectHas.invoke(dataObj, fieldKey);
            if (present == null || !present) return null;
            return dataObjectGet.invoke(dataObj, fieldKey);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Queries the current client Vault state. Safe to call on every tick or HUD frame.
     */
    public static ActiveVaultInfo getActiveVault() {
        Minecraft mc = Minecraft.getInstance();
        Level level = mc.level;
        if (level == null) return ActiveVaultInfo.NONE;

        ensureInit();
        if (available) {
            try {
                Object optObj = clientVaultsGetActive.invoke(null);
                if (optObj instanceof Optional<?> opt && opt.isPresent()) {
                    Object vault = opt.get();
                    String vaultId = "";
                    Object idObj = getFieldVal(vault, vaultKeyId);
                    if (idObj instanceof UUID uuid) {
                        vaultId = uuid.toString();
                    }

                    int vLevel = 0;
                    Object lvlObj = getFieldVal(vault, vaultKeyLevel);
                    if (lvlObj != null) {
                        Object val = vaultLevelGet.invoke(lvlObj);
                        if (val instanceof Number n) vLevel = n.intValue();
                    }

                    String themeId = "";
                    int cellX = 47;
                    int cellZ = 47;
                    Object worldMgr = getFieldVal(vault, vaultKeyWorld);
                    if (worldMgr != null) {
                        Object themeObj = getFieldVal(worldMgr, worldKeyTheme);
                        if (themeObj instanceof ResourceLocation rl) {
                            themeId = rl.toString();
                        }
                        Object genObj = getFieldVal(worldMgr, worldKeyGenerator);
                        if (genObj != null && gridGeneratorClass.isInstance(genObj)) {
                            Object cx = getFieldVal(genObj, gridKeyCellX);
                            Object cz = getFieldVal(genObj, gridKeyCellZ);
                            if (cx instanceof Number nx && nx.intValue() > 0) {
                                int v = nx.intValue();
                                cellX = v < 16 ? v * 16 : v;
                            }
                            if (cz instanceof Number nz && nz.intValue() > 0) {
                                int v = nz.intValue();
                                cellZ = v < 16 ? v * 16 : v;
                            }
                        }
                    }

                    // Only count as active if the player is actually inside a vault dimension
                    ResourceLocation dimLoc = level.dimension().location();
                    boolean inVaultDim = "the_vault".equals(dimLoc.getNamespace());
                    if (inVaultDim || !themeId.isEmpty()) {
                        return new ActiveVaultInfo(true, vaultId, themeId, vLevel, cellX, cellZ);
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // Fallback: dimension namespace check
        ResourceLocation dim = level.dimension().location();
        if ("the_vault".equals(dim.getNamespace()) && dim.getPath().startsWith("vault")) {
            int fallbackLvl = getPlayerVaultLevel();
            return new ActiveVaultInfo(true, dim.toString(), "", fallbackLvl >= 0 ? fallbackLvl : 25, 47, 47);
        }
        return ActiveVaultInfo.NONE;
    }
}
