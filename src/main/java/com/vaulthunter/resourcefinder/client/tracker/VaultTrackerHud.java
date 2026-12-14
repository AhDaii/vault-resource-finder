package com.vaulthunter.resourcefinder.client.tracker;

import com.mojang.blaze3d.vertex.PoseStack;
import com.vaulthunter.resourcefinder.client.VaultNameHelper;
import com.vaulthunter.resourcefinder.client.tracker.ActiveVaultBridge.ActiveVaultInfo;
import com.vaulthunter.resourcefinder.client.tracker.VaultRoomRadar.ItemRadarStatus;
import com.vaulthunter.resourcefinder.client.tracker.VaultTrackerManager.DirectionCue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiComponent;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.RenderGameOverlayEvent;

import java.util.List;

/**
 * Clean, compact in-Vault HUD panel pinned to the upper-right edge.
 * Shows real-time room discovery alerts, directional compass arrows (↑ ↗ → ...),
 * height deltas, distances, adjacent-room alerts, and theme room tips for tracked items.
 */
public final class VaultTrackerHud {

    private static final int HUD_WIDTH = 178;
    private static final int ROW_HEIGHT = 27;

    private VaultTrackerHud() {}

    public static void onRenderOverlay(RenderGameOverlayEvent.Post event) {
        if (event.getType() != RenderGameOverlayEvent.ElementType.ALL) return;
        VaultTrackerManager tracker = VaultTrackerManager.getInstance();
        if (!tracker.isHudEnabled()) return;

        VaultRoomRadar radar = VaultRoomRadar.getInstance();
        if (!radar.isActive()) return;

        List<ItemRadarStatus> statuses = radar.getLatestStatuses();
        if (statuses.isEmpty()) return;

        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.options.renderDebug) return;

        Font font = mc.font;
        PoseStack ps = event.getMatrixStack();
        int screenW = event.getWindow().getGuiScaledWidth();
        int x = screenW - HUD_WIDTH - 6;
        int y = 44;

        String toast = radar.getActiveToastText();
        int toastH = (toast != null) ? 18 : 0;
        int headerH = 17;
        int totalH = headerH + toastH + statuses.size() * ROW_HEIGHT + 4;

        // Translucent dark-slate card + crisp gold top stripe
        GuiComponent.fill(ps, x, y, x + HUD_WIDTH, y + totalH, 0xCC13161E);
        GuiComponent.fill(ps, x, y, x + HUD_WIDTH, y + 2, 0xFFE6B84C);
        drawOutline(ps, x, y, HUD_WIDTH, totalH, 0xCC3A4258);

        // Header: ★ 宝库追踪 · 蜂蜜洞窟
        ActiveVaultInfo info = radar.getActiveVault();
        String themeLabel = info.inVault() && !info.themeId().isEmpty()
                ? resolveThemeShort(info.themeId())
                : I18n.get("vrf.hud.test_mode");
        String hdr = I18n.get("vrf.hud.header", themeLabel);
        font.drawShadow(ps, VaultNameHelper.truncate(font, hdr, HUD_WIDTH - 12), x + 6, y + 5, 0xFFE6B84C);

        int curY = y + headerH;
        GuiComponent.fill(ps, x + 1, curY, x + HUD_WIDTH - 1, curY + 1, 0xAA2D3447);
        curY += 2;

        // Fresh room discovery toast banner
        if (toast != null) {
            GuiComponent.fill(ps, x + 3, curY, x + HUD_WIDTH - 3, curY + 15, 0xDD1A4A2E);
            drawOutline(ps, x + 3, curY, HUD_WIDTH - 6, 15, 0xFF4FD178);
            font.drawShadow(ps, VaultNameHelper.truncate(font, toast, HUD_WIDTH - 14), x + 7, curY + 4, 0xFF7DF5A0);
            curY += 18;
        }

        double px = player.getX();
        double py = player.getY();
        double pz = player.getZ();
        float yaw = player.getYRot();

        for (ItemRadarStatus st : statuses) {
            int rowBg = (st.currentRoomDirectCount() > 0)
                    ? 0xBB192F24
                    : (st.adjacentDirectCount() > 0 ? 0xBB1A2736 : 0xAA1C212D);
            GuiComponent.fill(ps, x + 3, curY, x + HUD_WIDTH - 3, curY + ROW_HEIGHT - 2, rowBg);

            int accentCol = st.currentRoomDirectCount() > 0 ? 0xFF4FD178
                    : (st.adjacentDirectCount() > 0 ? 0xFF4AC2EC
                    : (st.currentRoomChestCount() > 0 ? 0xFFE6B84C : 0xFF495268));
            GuiComponent.fill(ps, x + 3, curY, x + 5, curY + ROW_HEIGHT - 2, accentCol);

            // Item icon
            ItemStack stack = VaultNameHelper.getItemStack(st.itemId());
            if (!stack.isEmpty()) {
                mc.getItemRenderer().renderGuiItem(stack, x + 8, curY + 4);
            }

            // Line 1: Item name + count badge
            String itemName = VaultNameHelper.getItemDisplayName(st.itemId());
            String rightBadge;
            int badgeColor;
            if (st.currentRoomDirectCount() > 0) {
                rightBadge = I18n.get("vrf.hud.badge.here", st.currentRoomDirectCount());
                badgeColor = 0xFF56E388;
            } else if (st.adjacentDirectCount() > 0) {
                rightBadge = I18n.get("vrf.hud.badge.nearby", st.adjacentDirectCount());
                badgeColor = 0xFF56CBF5;
            } else if (st.currentRoomChestCount() > 0) {
                rightBadge = I18n.get("vrf.hud.badge.chests", st.currentRoomChestCount());
                badgeColor = 0xFFF2C654;
            } else {
                rightBadge = "";
                badgeColor = 0xFF8A94A8;
            }

            int bw = rightBadge.isEmpty() ? 0 : font.width(rightBadge) + 4;
            font.drawShadow(ps, VaultNameHelper.truncate(font, itemName, HUD_WIDTH - 34 - bw),
                    x + 27, curY + 3, 0xFFF0F2F8);
            if (!rightBadge.isEmpty()) {
                font.drawShadow(ps, rightBadge, x + HUD_WIDTH - 6 - font.width(rightBadge), curY + 3, badgeColor);
            }

            // Line 2: Directional guidance / adjacent room pointer / theme room tip
            String subText;
            int subColor;
            if (st.currentRoomDirectCount() > 0 && st.nearestCurrentDirectPos() != null) {
                subText = formatDirectionalGuide(st.nearestCurrentDirectPos(), px, py, pz, yaw, false);
                subColor = 0xFF9AF0B5;
            } else if (st.adjacentDirectCount() > 0 && st.nearestAdjacentDirectPos() != null) {
                subText = formatDirectionalGuide(st.nearestAdjacentDirectPos(), px, py, pz, yaw, true);
                subColor = 0xFF85DCFA;
            } else if (st.currentRoomChestCount() > 0 && st.nearestCurrentChestPos() != null) {
                String chestName = VaultNameHelper.getItemDisplayName(st.nearestChestBlockId());
                subText = formatChestGuide(st.nearestCurrentChestPos(), chestName, px, py, pz, yaw);
                subColor = 0xFFF2D479;
            } else {
                subText = st.themeHint();
                subColor = st.themeCanDrop() ? 0xFF9EA8BC : 0xFF7B8294;
            }
            font.draw(ps, VaultNameHelper.truncate(font, subText, HUD_WIDTH - 34), x + 27, curY + 14, subColor);

            curY += ROW_HEIGHT;
        }
    }

    private static String formatDirectionalGuide(BlockPos target, double px, double py, double pz, float yaw, boolean adjacent) {
        double dx = (target.getX() + 0.5) - px;
        double dy = (target.getY() + 0.5) - py;
        double dz = (target.getZ() + 0.5) - pz;
        int dist = (int) Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz));
        DirectionCue cue = VaultTrackerManager.computeRelativeDirection(dx, dz, yaw);
        String dirName = I18n.get(cue.labelKey());

        if (adjacent) {
            return I18n.get("vrf.hud.guide.adjacent", cue.arrow(), dirName, dist);
        }
        String yPart;
        int dyInt = (int) Math.round(dy);
        if (dyInt >= 3) {
            yPart = I18n.get("vrf.hud.y_above", dyInt);
        } else if (dyInt <= -3) {
            yPart = I18n.get("vrf.hud.y_below", -dyInt);
        } else {
            yPart = I18n.get("vrf.hud.y_same");
        }
        return I18n.get("vrf.hud.guide.current", cue.arrow(), dirName, dist, yPart);
    }

    private static String formatChestGuide(BlockPos target, String chestName, double px, double py, double pz, float yaw) {
        double dx = (target.getX() + 0.5) - px;
        double dy = (target.getY() + 0.5) - py;
        double dz = (target.getZ() + 0.5) - pz;
        int dist = (int) Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz));
        DirectionCue cue = VaultTrackerManager.computeRelativeDirection(dx, dz, yaw);
        return I18n.get("vrf.hud.guide.chest", cue.arrow(), chestName, dist);
    }

    private static String resolveThemeShort(String themeId) {
        String p = VaultNameHelper.stripNamespace(themeId);
        String key = "vrf.theme." + p;
        return I18n.exists(key) ? I18n.get(key) : p;
    }

    private static void drawOutline(PoseStack ps, int x, int y, int w, int h, int color) {
        GuiComponent.fill(ps, x, y, x + w, y + 1, color);
        GuiComponent.fill(ps, x, y + h - 1, x + w, y + h, color);
        GuiComponent.fill(ps, x, y + 1, x + 1, y + h - 1, color);
        GuiComponent.fill(ps, x + w - 1, y + 1, x + w, y + h - 1, color);
    }
}
