package com.vaulthunter.resourcefinder.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.vaulthunter.resourcefinder.VaultResourceFinderMod;
import com.vaulthunter.resourcefinder.client.tracker.ActiveVaultBridge;
import com.vaulthunter.resourcefinder.client.tracker.VaultRoomRadar;
import com.vaulthunter.resourcefinder.client.tracker.VaultTrackerHud;
import com.vaulthunter.resourcefinder.client.tracker.VaultTrackerManager;
import com.vaulthunter.resourcefinder.client.tracker.VaultWorldMarkerRenderer;
import com.vaulthunter.resourcefinder.compat.jei.JeiIntegrationBridge;
import com.vaulthunter.resourcefinder.data.VaultIndexManager;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.ClientRegistry;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.registries.ForgeRegistries;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Path;

/**
 * Registers client keybindings, client commands (/vrf, /vaultfinder),
 * container/JEI hover lookup, in-Vault room tracker HUD & 3D markers, and async indexing.
 */
public final class ClientSetup {

    public static final String KEY_CATEGORY = "key.categories.vaultresourcefinder";
    public static final KeyMapping KEY_OPEN_FINDER = new KeyMapping(
            "key.vaultresourcefinder.open",
            KeyConflictContext.UNIVERSAL,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_K,
            KEY_CATEGORY
    );

    private static Screen pendingScreen = null;
    private static int prewarmTickCounter = 0;
    private static int lastPrewarmedLevel = -1;

    private ClientSetup() {}

    public static void init() {
        FMLJavaModLoadingContext.get().getModEventBus().addListener(ClientSetup::onClientSetup);
        MinecraftForge.EVENT_BUS.addListener(ClientSetup::onClientTick);
        MinecraftForge.EVENT_BUS.addListener(ClientSetup::onScreenKeyPressed);
        MinecraftForge.EVENT_BUS.addListener(ClientSetup::onRegisterClientCommands);
        MinecraftForge.EVENT_BUS.addListener(VaultTrackerHud::onRenderOverlay);
        MinecraftForge.EVENT_BUS.addListener(VaultWorldMarkerRenderer::onRenderLevelStage);
    }

    private static void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            ClientRegistry.registerKeyBinding(KEY_OPEN_FINDER);
            Path configDir = FMLPaths.CONFIGDIR.get();
            VaultTrackerManager.getInstance().load(configDir.resolve("vaultresourcefinder_tracked.json"));
            Path genDir = configDir.resolve("the_vault").resolve("gen");
            Path cacheFile = configDir.resolve("vaultresourcefinder_nbt_cache.dat");
            VaultResourceFinderMod.LOGGER.info("Starting Vault Resource Finder async index from {}", genDir);
            VaultIndexManager.getInstance().initializeAsync(genDir, cacheFile);
        });
    }

    public static void openFinderNextTick(Screen parent, String itemId, String searchQuery) {
        pendingScreen = new VaultFinderScreen(parent, itemId, searchQuery);
    }

    public static void openFinderNextTick(Screen parent, String itemId, String searchQuery, VaultFinderScreen.ScreenTab tab) {
        pendingScreen = new VaultFinderScreen(parent, itemId, searchQuery, tab);
    }

    private static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();

        JeiIntegrationBridge.trySyncRecipesIfReady();
        VaultRoomRadar.getInstance().onClientTick();

        if (mc.level == null || mc.player == null) {
            lastPrewarmedLevel = -1;
            prewarmTickCounter = 0;
        } else if (mc.screen == null) {
            prewarmTickCounter++;
            if (prewarmTickCounter >= 40) {
                prewarmTickCounter = 0;
                VaultIndexManager mgr = VaultIndexManager.getInstance();
                if (mgr.getState() == VaultIndexManager.State.READY && mgr.getBuildingLevel() < 0) {
                    ActiveVaultBridge.LevelContext ctx = ActiveVaultBridge.resolveCurrentLevelContext();
                    if (ctx.source() != ActiveVaultBridge.LevelSource.DEFAULT && ctx.level() != lastPrewarmedLevel) {
                        lastPrewarmedLevel = ctx.level();
                        mgr.getOrRequestLevelAsync(ctx.level());
                    }
                }
            }
        }

        if (pendingScreen != null) {
            Screen toOpen = pendingScreen;
            pendingScreen = null;
            mc.setScreen(toOpen);
            return;
        }

        if (mc.screen == null && mc.player != null) {
            while (KEY_OPEN_FINDER.consumeClick()) {
                mc.setScreen(new VaultFinderScreen(null, null, null));
            }
        }
    }

    private static void onScreenKeyPressed(ScreenEvent.KeyboardKeyPressedEvent.Pre event) {
        Screen screen = event.getScreen();
        if (screen instanceof VaultFinderScreen) return;
        if (!(screen instanceof AbstractContainerScreen<?> containerScreen)) return;
        if (!KEY_OPEN_FINDER.matches(event.getKeyCode(), event.getScanCode())) return;

        if (screen.getFocused() instanceof EditBox eb && eb.canConsumeInput()) return;
        if (JeiIntegrationBridge.isJeiSearchFocused()) return;

        ItemStack hovered = ItemStack.EMPTY;
        Slot slot = containerScreen.getSlotUnderMouse();
        if (slot != null && slot.hasItem()) {
            hovered = slot.getItem();
        }
        if (hovered.isEmpty()) {
            hovered = JeiIntegrationBridge.getHoveredItemStack();
        }

        String itemId = null;
        if (!hovered.isEmpty()) {
            ResourceLocation key = ForgeRegistries.ITEMS.getKey(hovered.getItem());
            if (key != null) {
                itemId = key.toString();
            }
        }

        Minecraft.getInstance().setScreen(new VaultFinderScreen(screen, itemId, null));
        event.setCanceled(true);
    }

    private static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        registerAlias(dispatcher, "vrf");
        registerAlias(dispatcher, "vaultfinder");
    }

    private static void registerAlias(CommandDispatcher<CommandSourceStack> dispatcher, String name) {
        dispatcher.register(Commands.literal(name)
                .executes(ctx -> {
                    openFinderNextTick(null, null, null);
                    return 1;
                })
                .then(Commands.literal("reload").executes(ctx -> {
                    VaultIndexManager.getInstance().reloadAsync();
                    VaultRoomRadar.getInstance().invalidateBlockCaches();
                    JeiIntegrationBridge.resetSyncFlag();
                    ctx.getSource().sendSuccess(new TranslatableComponent("vrf.cmd.reloading"), false);
                    return 1;
                }))
                .then(Commands.literal("track").executes(ctx -> {
                    Minecraft mc = Minecraft.getInstance();
                    if (mc.player == null || mc.player.getMainHandItem().isEmpty()) {
                        ctx.getSource().sendSuccess(new TranslatableComponent("vrf.cmd.track_empty"), false);
                        return 0;
                    }
                    ResourceLocation rl = ForgeRegistries.ITEMS.getKey(mc.player.getMainHandItem().getItem());
                    if (rl != null) {
                        String id = rl.toString();
                        boolean now = VaultTrackerManager.getInstance().toggleTrack(id);
                        VaultRoomRadar.getInstance().invalidateBlockCaches();
                        String disp = VaultNameHelper.getItemDisplayName(id);
                        ctx.getSource().sendSuccess(new TranslatableComponent(
                                now ? "vrf.cmd.tracked" : "vrf.cmd.untracked", disp), false);
                    }
                    return 1;
                }))
                .then(Commands.literal("tracked").executes(ctx -> {
                    openFinderNextTick(null, null, null, VaultFinderScreen.ScreenTab.TRACKED);
                    return 1;
                }))
                .then(Commands.literal("manage").executes(ctx -> {
                    openFinderNextTick(null, null, null, VaultFinderScreen.ScreenTab.TRACKED);
                    return 1;
                }))
                .then(Commands.literal("untrack").executes(ctx -> {
                    VaultTrackerManager.getInstance().clearTracked();
                    VaultRoomRadar.getInstance().invalidateBlockCaches();
                    ctx.getSource().sendSuccess(new TranslatableComponent("vrf.cmd.untrack_all"), false);
                    return 1;
                }))
                .then(Commands.literal("hud")
                        .executes(ctx -> {
                            boolean on = VaultTrackerManager.getInstance().toggleHud();
                            ctx.getSource().sendSuccess(new TranslatableComponent(
                                    on ? "vrf.cmd.hud_on" : "vrf.cmd.hud_off"), false);
                            return 1;
                        })
                        .then(Commands.literal("test").executes(ctx -> {
                            VaultTrackerManager tm = VaultTrackerManager.getInstance();
                            boolean on = !tm.isTestHudOutsideVault();
                            tm.setTestHudOutsideVault(on);
                            ctx.getSource().sendSuccess(new TranslatableComponent(
                                    on ? "vrf.cmd.hud_test_on" : "vrf.cmd.hud_test_off"), false);
                            return 1;
                        })))
                .then(Commands.literal("marker").executes(ctx -> {
                    boolean on = VaultTrackerManager.getInstance().toggleMarker();
                    ctx.getSource().sendSuccess(new TranslatableComponent(
                            on ? "vrf.cmd.marker_on" : "vrf.cmd.marker_off"), false);
                    return 1;
                }))
                .then(Commands.literal("sound").executes(ctx -> {
                    boolean on = VaultTrackerManager.getInstance().toggleSound();
                    ctx.getSource().sendSuccess(new TranslatableComponent(
                            on ? "vrf.cmd.sound_on" : "vrf.cmd.sound_off"), false);
                    return 1;
                }))
                .then(Commands.argument("query", StringArgumentType.greedyString()).executes(ctx -> {
                    String q = StringArgumentType.getString(ctx, "query").trim();
                    if (q.contains(":")) {
                        openFinderNextTick(null, q, null);
                    } else {
                        openFinderNextTick(null, null, q);
                    }
                    return 1;
                }))
        );
    }
}
