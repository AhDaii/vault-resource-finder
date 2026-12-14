package com.vaulthunter.resourcefinder.compat.jei;

import com.vaulthunter.resourcefinder.data.VaultGenModels.ThemeItemReport;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * Lightweight JEI recipe entry summarizing the top Vault themes & rooms where an item can be found.
 */
public record VaultSourceRecipe(
        String itemId,
        ItemStack outputStack,
        List<ThemeItemReport> topThemes,
        int totalThemeCount
) {}
