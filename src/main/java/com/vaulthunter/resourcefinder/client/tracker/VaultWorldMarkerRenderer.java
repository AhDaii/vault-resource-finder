package com.vaulthunter.resourcefinder.client.tracker;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import com.vaulthunter.resourcefinder.client.tracker.VaultRoomRadar.ItemRadarStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.event.RenderLevelStageEvent;

import java.util.List;

/**
 * Optional, toggleable 3D wireframe highlight rendered around discovered tracked blocks
 * inside the player's current Vault room (e.g. ceiling Spore Blossoms or ores).
 */
public final class VaultWorldMarkerRenderer {

    private VaultWorldMarkerRenderer() {}

    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return;

        VaultTrackerManager tracker = VaultTrackerManager.getInstance();
        if (!tracker.isMarkerEnabled()) return;

        VaultRoomRadar radar = VaultRoomRadar.getInstance();
        if (!radar.isActive()) return;

        List<ItemRadarStatus> statuses = radar.getLatestStatuses();
        if (statuses.isEmpty()) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;

        // Quick check whether any highlight positions exist in the current room
        boolean any = false;
        for (ItemRadarStatus st : statuses) {
            if (!st.currentRoomDirectPositions().isEmpty()
                    || (st.currentRoomDirectPositions().isEmpty() && !st.currentRoomChestPositions().isEmpty())) {
                any = true;
                break;
            }
        }
        if (!any) return;

        Vec3 cam = event.getCamera().getPosition();
        PoseStack ps = event.getPoseStack();
        ps.pushPose();
        ps.translate(-cam.x, -cam.y, -cam.z);

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.depthMask(false);
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getRendertypeLinesShader);
        RenderSystem.lineWidth(2.0F);

        Tesselator tess = Tesselator.getInstance();
        BufferBuilder buf = tess.getBuilder();
        buf.begin(VertexFormat.Mode.LINES, DefaultVertexFormat.POSITION_COLOR_NORMAL);

        for (ItemRadarStatus st : statuses) {
            if (!st.currentRoomDirectPositions().isEmpty()) {
                for (BlockPos pos : st.currentRoomDirectPositions()) {
                    // Vivid magenta-pink outline for direct blocks/ores
                    LevelRenderer.renderLineBox(
                            ps, buf,
                            pos.getX() - 0.02, pos.getY() - 0.02, pos.getZ() - 0.02,
                            pos.getX() + 1.02, pos.getY() + 1.02, pos.getZ() + 1.02,
                            1.0F, 0.30F, 0.82F, 0.85F
                    );
                }
            } else if (!st.currentRoomChestPositions().isEmpty()) {
                for (BlockPos pos : st.currentRoomChestPositions()) {
                    // Warm gold outline for matching chests
                    LevelRenderer.renderLineBox(
                            ps, buf,
                            pos.getX() - 0.02, pos.getY() - 0.02, pos.getZ() - 0.02,
                            pos.getX() + 1.02, pos.getY() + 1.02, pos.getZ() + 1.02,
                            0.96F, 0.78F, 0.28F, 0.78F
                    );
                }
            }
        }

        tess.end();

        RenderSystem.lineWidth(1.0F);
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
        ps.popPose();
    }
}
