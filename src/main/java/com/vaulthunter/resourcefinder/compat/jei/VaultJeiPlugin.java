package com.vaulthunter.resourcefinder.compat.jei;

import com.vaulthunter.resourcefinder.VaultResourceFinderMod;
import com.vaulthunter.resourcefinder.client.VaultNameHelper;
import com.vaulthunter.resourcefinder.data.VaultGenModels.IndexedItemSummary;
import com.vaulthunter.resourcefinder.data.VaultGenModels.ThemeItemReport;
import com.vaulthunter.resourcefinder.data.VaultIndexManager;
import com.vaulthunter.resourcefinder.data.VaultLevelIndex;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.registration.IRecipeRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * JEI 10.2.1 Plugin registering the "Vault Rooms" recipe category and exposing hover-item lookup.
 */
@JeiPlugin
public final class VaultJeiPlugin implements IModPlugin {

    private static final ResourceLocation PLUGIN_ID =
            ResourceLocation.tryParse(VaultResourceFinderMod.MOD_ID + ":jei_plugin");

    private static volatile IJeiRuntime runtime;
    private static volatile boolean recipesSynced = false;

    @Override
    public ResourceLocation getPluginUid() {
        return PLUGIN_ID;
    }

    @Override
    public void registerCategories(IRecipeCategoryRegistration registration) {
        registration.addRecipeCategories(new VaultSourceJeiCategory(registration.getJeiHelpers().getGuiHelper()));
    }

    @Override
    public void registerRecipes(IRecipeRegistration registration) {
        VaultIndexManager mgr = VaultIndexManager.getInstance();
        if (mgr.getState() == VaultIndexManager.State.READY) {
            List<VaultSourceRecipe> recipes = buildJeiRecipes();
            if (!recipes.isEmpty()) {
                registration.addRecipes(VaultSourceJeiCategory.RECIPE_TYPE, recipes);
                recipesSynced = true;
            }
        }
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
        runtime = jeiRuntime;
        trySyncRecipesIfReady();
    }

    static void resetSyncFlag() {
        recipesSynced = false;
    }

    static void trySyncRecipesIfReady() {
        if (recipesSynced || runtime == null) return;
        VaultIndexManager mgr = VaultIndexManager.getInstance();
        if (mgr.getState() != VaultIndexManager.State.READY) return;
        recipesSynced = true;
        List<VaultSourceRecipe> recipes = buildJeiRecipes();
        if (!recipes.isEmpty()) {
            runtime.getRecipeManager().addRecipes(VaultSourceJeiCategory.RECIPE_TYPE, recipes);
            VaultResourceFinderMod.LOGGER.info("Registered {} Vault room source entries with JEI", recipes.size());
        }
    }

    private static List<VaultSourceRecipe> buildJeiRecipes() {
        // Use Lv.25 as a representative mid-game snapshot for JEI preview cards
        VaultLevelIndex index = VaultIndexManager.getInstance().getIndexForLevel(25);
        if (index == null) return List.of();
        List<VaultSourceRecipe> out = new ArrayList<>();
        for (IndexedItemSummary summary : index.getAllItems()) {
            ItemStack stack = VaultNameHelper.getItemStack(summary.itemId());
            if (stack.isEmpty()) continue;
            List<ThemeItemReport> themes = index.getThemesForItem(summary.itemId());
            if (themes.isEmpty()) continue;
            List<ThemeItemReport> top = themes.size() > 4 ? themes.subList(0, 4) : themes;
            out.add(new VaultSourceRecipe(summary.itemId(), stack, top, themes.size()));
        }
        return out;
    }

    static ItemStack getHoveredItemStack() {
        IJeiRuntime rt = runtime;
        if (rt == null) return ItemStack.EMPTY;
        ItemStack over = rt.getIngredientListOverlay().getIngredientUnderMouse(VanillaTypes.ITEM_STACK);
        if (over != null && !over.isEmpty()) return over;
        ItemStack bm = rt.getBookmarkOverlay().getIngredientUnderMouse(VanillaTypes.ITEM_STACK);
        if (bm != null && !bm.isEmpty()) return bm;
        return ItemStack.EMPTY;
    }

    static boolean isSearchFocused() {
        IJeiRuntime rt = runtime;
        return rt != null && rt.getIngredientListOverlay().hasKeyboardFocus();
    }
}
