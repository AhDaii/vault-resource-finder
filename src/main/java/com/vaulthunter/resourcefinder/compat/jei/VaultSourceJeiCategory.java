package com.vaulthunter.resourcefinder.compat.jei;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.vertex.PoseStack;
import com.vaulthunter.resourcefinder.VaultResourceFinderMod;
import com.vaulthunter.resourcefinder.client.VaultFinderScreen;
import com.vaulthunter.resourcefinder.client.VaultNameHelper;
import com.vaulthunter.resourcefinder.client.tracker.VaultRoomRadar;
import com.vaulthunter.resourcefinder.client.tracker.VaultTrackerManager;
import com.vaulthunter.resourcefinder.data.VaultGenModels.RoomItemMatch;
import com.vaulthunter.resourcefinder.data.VaultGenModels.ThemeItemReport;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiComponent;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/**
 * Vanilla-JEI styled Recipe Category ("宝库哪里出 / Vault Sources") displayed when pressing R in JEI.
 * Blends natively onto JEI's light-gray (#C6C6C6) recipe canvas using JEI's own slot drawable,
 * classic recessed list panels, high-contrast dark text, and a Minecraft-style beveled CTA button.
 */
public final class VaultSourceJeiCategory implements IRecipeCategory<VaultSourceRecipe> {

    public static final ResourceLocation UID = ResourceLocation.tryParse(VaultResourceFinderMod.MOD_ID + ":vault_sources");
    public static final RecipeType<VaultSourceRecipe> RECIPE_TYPE =
            new RecipeType<>(UID, VaultSourceRecipe.class);

    private static final int WIDTH = 166;
    private static final int HEIGHT = 128;
    private static final int BTN_Y = 109;
    private static final int BTN_H = 17;
    private static final int BTN_OPEN_X = 2;
    private static final int BTN_OPEN_W = 108;
    private static final int BTN_TRACK_X = 112;
    private static final int BTN_TRACK_W = WIDTH - BTN_TRACK_X - 2;

    // Vanilla JEI light-gray palette
    private static final int COL_TEXT_DARK = 0xFF3A3A3A;
    private static final int COL_TEXT_SUB = 0xFF606060;
    private static final int COL_TEXT_GREEN = 0xFF1B6E2D;
    private static final int COL_ROW_BG = 0xFFB8B8B8;
    private static final int COL_BEVEL_DARK = 0xFF8B8B8B;
    private static final int COL_BEVEL_LIGHT = 0xFFE6E6E6;
    private static final int COL_DIVIDER = 0xFF9A9A9A;

    private final IDrawable background;
    private final IDrawable slotDrawable;
    private final IDrawable icon;

    public VaultSourceJeiCategory(IGuiHelper guiHelper) {
        this.background = guiHelper.createBlankDrawable(WIDTH, HEIGHT);
        this.slotDrawable = guiHelper.getSlotDrawable();
        ItemStack iconStack = VaultNameHelper.getItemStack("the_vault:vault_crystal");
        if (iconStack.isEmpty()) {
            iconStack = new ItemStack(Items.COMPASS);
        }
        this.icon = guiHelper.createDrawableIngredient(VanillaTypes.ITEM_STACK, iconStack);
    }

    @Override
    public RecipeType<VaultSourceRecipe> getRecipeType() {
        return RECIPE_TYPE;
    }

    @Override
    @SuppressWarnings("removal")
    public ResourceLocation getUid() {
        return UID;
    }

    @Override
    @SuppressWarnings("removal")
    public Class<? extends VaultSourceRecipe> getRecipeClass() {
        return VaultSourceRecipe.class;
    }

    @Override
    public Component getTitle() {
        return new TranslatableComponent("vrf.jei.category.title");
    }

    @Override
    public IDrawable getBackground() {
        return background;
    }

    @Override
    public IDrawable getIcon() {
        return icon;
    }

    @Override
    public void setRecipe(IRecipeLayoutBuilder builder, VaultSourceRecipe recipe, IFocusGroup focuses) {
        builder.addSlot(RecipeIngredientRole.OUTPUT, 4, 3)
                .setBackground(slotDrawable, -1, -1)
                .addItemStack(recipe.outputStack());
    }

    @Override
    public void draw(VaultSourceRecipe recipe, IRecipeSlotsView recipeSlotsView, PoseStack poseStack, double mouseX, double mouseY) {
        Font font = Minecraft.getInstance().font;

        // Top header directly on JEI's native #C6C6C6 surface
        String title = VaultNameHelper.truncate(font, VaultNameHelper.getItemDisplayName(recipe.itemId()), WIDTH - 30);
        font.draw(poseStack, title, 26, 3, COL_TEXT_DARK);
        String sub = I18n.get("vrf.jei.summary", recipe.totalThemeCount());
        font.draw(poseStack, VaultNameHelper.truncate(font, sub, WIDTH - 30), 26, 13, COL_TEXT_SUB);

        // Subtle vanilla divider line
        GuiComponent.fill(poseStack, 2, 23, WIDTH - 2, 24, COL_DIVIDER);
        GuiComponent.fill(poseStack, 2, 24, WIDTH - 2, 25, COL_BEVEL_LIGHT);

        // Top 4 Vault themes in recessed vanilla-JEI rows
        int y = 27;
        List<ThemeItemReport> themes = recipe.topThemes();
        int shown = Math.min(4, themes.size());
        for (int i = 0; i < shown; i++) {
            ThemeItemReport r = themes.get(i);
            int rowH = 19;
            // Classic 1px recessed slot-like frame
            GuiComponent.fill(poseStack, 2, y, WIDTH - 2, y + rowH, COL_ROW_BG);
            GuiComponent.fill(poseStack, 2, y, WIDTH - 2, y + 1, COL_BEVEL_DARK);
            GuiComponent.fill(poseStack, 2, y, 3, y + rowH, COL_BEVEL_DARK);
            GuiComponent.fill(poseStack, 2, y + rowH - 1, WIDTH - 2, y + rowH, COL_BEVEL_LIGHT);
            GuiComponent.fill(poseStack, WIDTH - 3, y, WIDTH - 2, y + rowH, COL_BEVEL_LIGHT);

            // Theme color indicator strip (darkened slightly if near-white so it stays clear on light gray)
            int tCol = ensureVisibleOnLightBg(r.theme().color());
            GuiComponent.fill(poseStack, 3, y + 1, 6, y + rowH - 1, tCol);

            String tName = VaultNameHelper.getThemeShortName(r.theme());
            String pct = I18n.get("vrf.jei.row_metric",
                    VaultNameHelper.formatPercent(r.allSourcesSlotHitProb()),
                    VaultNameHelper.formatExpected(r.allSourcesExpectedPerSlot()));
            int pw = font.width(pct);
            font.draw(poseStack, VaultNameHelper.truncate(font, tName, WIDTH - pw - 16), 9, y + 2, COL_TEXT_DARK);
            font.draw(poseStack, pct, WIDTH - pw - 5, y + 2, COL_TEXT_GREEN);

            String topRoom = "";
            if (!r.rooms().isEmpty()) {
                RoomItemMatch best = r.rooms().get(0);
                String bestName = VaultNameHelper.getRoomDisplayName(best.templateId(), best.templateName());
                topRoom = r.rooms().size() > 1
                        ? I18n.get("vrf.jei.top_rooms_multi", bestName, r.rooms().size())
                        : bestName;
            }
            font.draw(poseStack, VaultNameHelper.truncate(font, topRoom, WIDTH - 16), 9, y + 10, COL_TEXT_SUB);
            y += 20;
        }

        // Bottom row: two classic vanilla Minecraft beveled buttons (Open Details + Track)
        boolean hoverOpen = mouseX >= BTN_OPEN_X && mouseX < BTN_OPEN_X + BTN_OPEN_W
                && mouseY >= BTN_Y && mouseY < BTN_Y + BTN_H;
        drawVanillaButton(poseStack, BTN_OPEN_X, BTN_Y, BTN_OPEN_W, BTN_H, hoverOpen, false);
        String openTxt = VaultNameHelper.truncate(font, I18n.get("vrf.jei.open_full"), BTN_OPEN_W - 6);
        font.draw(poseStack, openTxt, BTN_OPEN_X + (BTN_OPEN_W - font.width(openTxt)) / 2, BTN_Y + 5,
                hoverOpen ? 0xFF1F2B46 : COL_TEXT_DARK);

        boolean tracked = VaultTrackerManager.getInstance().isTracked(recipe.itemId());
        boolean hoverTrack = mouseX >= BTN_TRACK_X && mouseX < BTN_TRACK_X + BTN_TRACK_W
                && mouseY >= BTN_Y && mouseY < BTN_Y + BTN_H;
        drawVanillaButton(poseStack, BTN_TRACK_X, BTN_Y, BTN_TRACK_W, BTN_H, hoverTrack, tracked);
        String trackTxt = I18n.get(tracked ? "vrf.jei.tracked" : "vrf.jei.track");
        font.draw(poseStack, trackTxt, BTN_TRACK_X + (BTN_TRACK_W - font.width(trackTxt)) / 2, BTN_Y + 5,
                tracked ? 0xFF7A4B00 : (hoverTrack ? 0xFF1F2B46 : COL_TEXT_DARK));
    }

    private static void drawVanillaButton(PoseStack ps, int x, int y, int w, int h, boolean hovered, boolean active) {
        int outer = active ? 0xFF8C6614 : (hovered ? 0xFF3E5680 : 0xFF555555);
        int fill = active ? 0xFFE6D095 : (hovered ? 0xFFB8C4DA : 0xFFAFAFAF);
        int hi = active ? 0xFFF7E9BF : (hovered ? 0xFFDBE4F5 : 0xFFDADADA);
        int lo = active ? 0xFFB39448 : (hovered ? 0xFF7B8AA6 : 0xFF7A7A7A);
        GuiComponent.fill(ps, x, y, x + w, y + h, outer);
        GuiComponent.fill(ps, x + 1, y + 1, x + w - 1, y + h - 1, fill);
        GuiComponent.fill(ps, x + 1, y + 1, x + w - 1, y + 2, hi);
        GuiComponent.fill(ps, x + 1, y + 1, x + 2, y + h - 1, hi);
        GuiComponent.fill(ps, x + 1, y + h - 2, x + w - 1, y + h - 1, lo);
        GuiComponent.fill(ps, x + w - 2, y + 1, x + w - 1, y + h - 1, lo);
    }

    private static int ensureVisibleOnLightBg(int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        // If theme color is near-white or near-black (#000000 in themes.json), normalize cleanly for #B8B8B8 background
        int lum = r + g + b;
        if (lum < 60) return 0xFF5A6D8A;
        if (lum > 640) {
            r = (int) (r * 0.72);
            g = (int) (g * 0.72);
            b = (int) (b * 0.72);
        }
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    @Override
    public boolean handleInput(VaultSourceRecipe recipe, double mouseX, double mouseY, InputConstants.Key input) {
        if (input.getType() == InputConstants.Type.MOUSE && input.getValue() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (mouseY >= BTN_Y && mouseY < BTN_Y + BTN_H) {
                if (mouseX >= BTN_OPEN_X && mouseX < BTN_OPEN_X + BTN_OPEN_W) {
                    Minecraft mc = Minecraft.getInstance();
                    mc.setScreen(new VaultFinderScreen(mc.screen, recipe.itemId(), null));
                    return true;
                }
                if (mouseX >= BTN_TRACK_X && mouseX < BTN_TRACK_X + BTN_TRACK_W) {
                    VaultTrackerManager.getInstance().toggleTrack(recipe.itemId());
                    VaultRoomRadar.getInstance().invalidateBlockCaches();
                    return true;
                }
            }
        }
        return false;
    }
}
