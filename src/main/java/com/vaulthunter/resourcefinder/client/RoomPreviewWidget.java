package com.vaulthunter.resourcefinder.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.vaulthunter.resourcefinder.data.VaultGenModels.StructureLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiComponent;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import java.util.List;

/**
 * Renders an on-demand 2D room structure preview (Interior Top-Down Map or Side Cross-Section)
 * with bright highlighted markers showing exact target block / placeholder locations inside the room.
 */
public final class RoomPreviewWidget {

    public enum ViewMode {
        TOP_DOWN,
        SIDE_SLICE
    }

    private static final int SCALE = 2;
    private static final int HIT_FILL_ARGB = 0xFFFF38C8;    // Vivid magenta
    private static final int HIT_OUTLINE_ARGB = 0xFFFFFFFF; // Crisp white core/border
    private static final int JIGSAW_FILL_ARGB = 0xFFFFD038; // Gold for jigsaw anchor

    private DynamicTexture dynamicTexture;
    private ResourceLocation textureLocation;
    private int texWidth;
    private int texHeight;
    private StructureLayout currentLayout;
    private ViewMode viewMode = ViewMode.TOP_DOWN;

    public ViewMode getViewMode() {
        return viewMode;
    }

    public void toggleViewMode() {
        this.viewMode = (this.viewMode == ViewMode.TOP_DOWN) ? ViewMode.SIDE_SLICE : ViewMode.TOP_DOWN;
        if (currentLayout != null) {
            rebuildTexture(currentLayout);
        }
    }

    public void setLayout(StructureLayout layout) {
        if (layout == currentLayout && dynamicTexture != null) return;
        this.currentLayout = layout;
        if (layout == null) {
            dispose();
            return;
        }
        rebuildTexture(layout);
    }

    public StructureLayout getCurrentLayout() {
        return currentLayout;
    }

    private void rebuildTexture(StructureLayout layout) {
        dispose();
        int gridW = layout.sizeX();
        int gridH = (viewMode == ViewMode.TOP_DOWN) ? layout.sizeZ() : layout.sizeY();
        if (gridW <= 0 || gridH <= 0) return;

        int imgW = gridW * SCALE;
        int imgH = gridH * SCALE;
        NativeImage img = new NativeImage(NativeImage.Format.RGBA, imgW, imgH, false);

        if (viewMode == ViewMode.TOP_DOWN) {
            int[][] map = layout.topDownColors();
            for (int x = 0; x < gridW; x++) {
                for (int z = 0; z < gridH; z++) {
                    fillCell(img, x, z, map[x][z]);
                }
            }
            // Subtle grid frame border
            drawBorder(img, imgW, imgH, 0xFF3A4154);
            // Overlay highlighted target positions
            drawMarkers(img, layout.jigsawPositions(), true, gridW, gridH, JIGSAW_FILL_ARGB);
            drawMarkers(img, layout.hitPositions(), true, gridW, gridH, HIT_FILL_ARGB);
        } else {
            int[][] slice = layout.sideSliceColors();
            for (int x = 0; x < gridW; x++) {
                for (int y = 0; y < gridH; y++) {
                    int py = (gridH - 1) - y; // top = high Y
                    fillCell(img, x, py, slice[x][y]);
                }
            }
            drawBorder(img, imgW, imgH, 0xFF3A4154);
            drawMarkers(img, layout.jigsawPositions(), false, gridW, gridH, JIGSAW_FILL_ARGB);
            drawMarkers(img, layout.hitPositions(), false, gridW, gridH, HIT_FILL_ARGB);
        }

        this.texWidth = imgW;
        this.texHeight = imgH;
        this.dynamicTexture = new DynamicTexture(img);
        this.textureLocation = Minecraft.getInstance()
                .getTextureManager()
                .register("vrf_room_preview", this.dynamicTexture);
    }

    private static void drawMarkers(NativeImage img, List<int[]> positions, boolean topDown, int gridW, int gridH, int color) {
        if (positions == null || positions.isEmpty()) return;
        int imgW = gridW * SCALE;
        int imgH = gridH * SCALE;
        for (int[] p : positions) {
            int gx = p[0];
            int gy = topDown ? p[2] : (gridH - 1 - p[1]);
            if (gx < 0 || gx >= gridW || gy < 0 || gy >= gridH) continue;
            int cx = gx * SCALE;
            int cy = gy * SCALE;
            // Draw bright 3x3 cross/halo when markers are sparse (< 250) so individual blocks pop clearly
            if (positions.size() < 250) {
                setPixelSafe(img, imgW, imgH, cx - 1, cy, color);
                setPixelSafe(img, imgW, imgH, cx + SCALE, cy, color);
                setPixelSafe(img, imgW, imgH, cx, cy - 1, color);
                setPixelSafe(img, imgW, imgH, cx, cy + SCALE, color);
                fillCell(img, gx, gy, HIT_OUTLINE_ARGB);
                setPixelSafe(img, imgW, imgH, cx, cy, color);
            } else {
                // Dense targets (e.g. 1482 ore placeholders): clean crisp dot per block
                fillCell(img, gx, gy, color);
            }
        }
    }

    private static void fillCell(NativeImage img, int gx, int gy, int argb) {
        int abgr = argbToAbgr(argb);
        int bx = gx * SCALE;
        int by = gy * SCALE;
        for (int dx = 0; dx < SCALE; dx++) {
            for (int dy = 0; dy < SCALE; dy++) {
                img.setPixelRGBA(bx + dx, by + dy, abgr);
            }
        }
    }

    private static void setPixelSafe(NativeImage img, int w, int h, int x, int y, int argb) {
        if (x >= 0 && x < w && y >= 0 && y < h) {
            img.setPixelRGBA(x, y, argbToAbgr(argb));
        }
    }

    private static void drawBorder(NativeImage img, int w, int h, int argb) {
        int abgr = argbToAbgr(argb);
        for (int x = 0; x < w; x++) {
            img.setPixelRGBA(x, 0, abgr);
            img.setPixelRGBA(x, h - 1, abgr);
        }
        for (int y = 0; y < h; y++) {
            img.setPixelRGBA(0, y, abgr);
            img.setPixelRGBA(w - 1, y, abgr);
        }
    }

    private static int argbToAbgr(int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return (a << 24) | (b << 16) | (g << 8) | r;
    }

    public void render(PoseStack poseStack, int x, int y, int boxSize) {
        GuiComponent.fill(poseStack, x, y, x + boxSize, y + boxSize, 0xFF0E1016);
        if (textureLocation == null || texWidth <= 0 || texHeight <= 0) {
            return;
        }
        // Aspect-fit inside square boxSize
        double aspect = (double) texWidth / (double) texHeight;
        int drawW, drawH;
        if (aspect >= 1.0) {
            drawW = boxSize - 2;
            drawH = Math.max(1, (int) Math.round(drawW / aspect));
        } else {
            drawH = boxSize - 2;
            drawW = Math.max(1, (int) Math.round(drawH * aspect));
        }
        int ox = x + (boxSize - drawW) / 2;
        int oy = y + (boxSize - drawH) / 2;

        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.setShaderTexture(0, textureLocation);
        GuiComponent.blit(poseStack, ox, oy, drawW, drawH, 0.0F, 0.0F, texWidth, texHeight, texWidth, texHeight);
    }

    public void dispose() {
        if (dynamicTexture != null) {
            dynamicTexture.close();
            dynamicTexture = null;
        }
        textureLocation = null;
    }
}
