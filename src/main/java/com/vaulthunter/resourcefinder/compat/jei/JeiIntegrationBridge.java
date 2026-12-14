package com.vaulthunter.resourcefinder.compat.jei;

import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;

/**
 * Safe soft-dependency bridge to JEI. Contains zero direct JEI class imports so the mod
 * functions cleanly whether or not JEI is installed.
 */
public final class JeiIntegrationBridge {

    private static boolean jeiLoaded = false;
    private static boolean checked = false;

    private JeiIntegrationBridge() {}

    private static boolean isJeiLoaded() {
        if (!checked) {
            jeiLoaded = ModList.get().isLoaded("jei");
            checked = true;
        }
        return jeiLoaded;
    }

    public static ItemStack getHoveredItemStack() {
        if (!isJeiLoaded()) return ItemStack.EMPTY;
        try {
            return VaultJeiPlugin.getHoveredItemStack();
        } catch (Throwable ignored) {
            return ItemStack.EMPTY;
        }
    }

    public static boolean isJeiSearchFocused() {
        if (!isJeiLoaded()) return false;
        try {
            return VaultJeiPlugin.isSearchFocused();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void trySyncRecipesIfReady() {
        if (!isJeiLoaded()) return;
        try {
            VaultJeiPlugin.trySyncRecipesIfReady();
        } catch (Throwable ignored) {
        }
    }

    public static void resetSyncFlag() {
        if (!isJeiLoaded()) return;
        try {
            VaultJeiPlugin.resetSyncFlag();
        } catch (Throwable ignored) {
        }
    }
}
