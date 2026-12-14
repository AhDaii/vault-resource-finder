package com.vaulthunter.resourcefinder.client;

import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.vaulthunter.resourcefinder.client.tracker.ActiveVaultBridge;
import com.vaulthunter.resourcefinder.client.tracker.ActiveVaultBridge.LevelContext;
import com.vaulthunter.resourcefinder.client.tracker.ActiveVaultBridge.LevelSource;
import com.vaulthunter.resourcefinder.client.tracker.VaultRoomRadar;
import com.vaulthunter.resourcefinder.client.tracker.VaultRoomRadar.ItemRadarStatus;
import com.vaulthunter.resourcefinder.client.tracker.VaultTrackerManager;
import com.vaulthunter.resourcefinder.data.PinyinMatcher;
import com.vaulthunter.resourcefinder.data.VaultGenModels.*;
import com.vaulthunter.resourcefinder.data.VaultGenRepository;
import com.vaulthunter.resourcefinder.data.VaultIndexManager;
import com.vaulthunter.resourcefinder.data.VaultLevelIndex;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.registries.ForgeRegistries;
import org.lwjgl.glfw.GLFW;

import java.util.*;

/**
 * Main 3-column Master-Detail UI for Vault Resource Finder (宝库资源查询助手).
 * Column 1 (Left): Searchable Vault item list with icons & inventory shortcut.
 * Column 2 (Center): Ranked Vault themes with theme colors, slot hit rate bar, and expected yield.
 * Column 3 (Right): Matching rooms inside selected theme + interactive 2D room minimap preview.
 */
public final class VaultFinderScreen extends Screen {

    // Palette — clean dark slate aesthetic inspired by modern MC / Vault Hunters UIs
    private static final int COL_SCRIM = 0xB8080A0F;
    private static final int COL_BG = 0xFF13161E;
    private static final int COL_HEADER = 0xFF1A1E2A;
    private static final int COL_FILTER_BAR = 0xFF161923;
    private static final int COL_PANEL = 0xFF181C26;
    private static final int COL_CARD = 0xFF202533;
    private static final int COL_CARD_HOVER = 0xFF282F41;
    private static final int COL_CARD_SELECTED = 0xFF2C354C;
    private static final int COL_BORDER = 0xFF2D3447;
    private static final int COL_BORDER_BRIGHT = 0xFF424C66;
    private static final int COL_GOLD = 0xFFE6B84C;
    private static final int COL_TEXT_PRIMARY = 0xFFF0F2F8;
    private static final int COL_TEXT_SECONDARY = 0xFF9EA8BC;
    private static final int COL_TEXT_MUTED = 0xFF6B7488;
    private static final int COL_GREEN = 0xFF4FD178;
    private static final int COL_AMBER = 0xFFF0B848;
    private static final int COL_CYAN = 0xFF4AC2EC;
    private static final int COL_RED = 0xFFE05A5A;
    private static final int COL_MAGENTA = 0xFFFF66D9;
    private static final int COL_BAR_BG = 0xFF11141C;

    private static final int[] LEVEL_PRESETS = {0, 10, 20, 25, 30, 40, 50, 65, 80, 100};

    private static final int ITEM_ROW_H = 22;
    private static final int THEME_ROW_H = 42;
    private static final int ROOM_ROW_H = 44;
    private static final int TRACKED_ROW_H = 62;

    public enum ScreenTab {
        SEARCH,
        TRACKED
    }

    // Session-persisted UI preferences
    private static String persistedSearch = "";
    private static String persistedItemId = null;
    private static SourceFilter persistedSourceFilter = SourceFilter.ALL;
    private static ThemeFilter persistedThemeFilter = ThemeFilter.ALL;
    private static boolean persistedHideTrace = true;
    private static boolean persistedSortByExpected = true;
    private static boolean persistedInventoryOnly = false;
    private static boolean persistedTrackedOnly = false;

    public enum SourceFilter {
        ALL("vrf.filter.source.all", EnumSet.allOf(SourceKind.class)),
        ROOM_BLOCK("vrf.filter.source.room", EnumSet.of(SourceKind.ROOM_BLOCK)),
        JIGSAW("vrf.filter.source.jigsaw", EnumSet.of(SourceKind.JIGSAW_DECOR)),
        CHEST("vrf.filter.source.chest", EnumSet.of(SourceKind.CHEST_LOOT)),
        DROP("vrf.filter.source.drop", EnumSet.of(SourceKind.BLOCK_DROP));

        final String langKey;
        final Set<SourceKind> kinds;

        SourceFilter(String langKey, Set<SourceKind> kinds) {
            this.langKey = langKey;
            this.kinds = kinds;
        }
    }

    public enum ThemeFilter {
        ALL("vrf.filter.theme.all"),
        CLASSIC("vrf.filter.theme.classic"),
        RAW("vrf.filter.theme.raw"),
        DIY("vrf.filter.theme.diy");

        final String langKey;

        ThemeFilter(String langKey) {
            this.langKey = langKey;
        }

        boolean matches(ThemeType t) {
            return switch (this) {
                case ALL -> true;
                case CLASSIC -> t == ThemeType.CLASSIC || t == ThemeType.GREED || t == ThemeType.RAID || t == ThemeType.SPECIAL;
                case RAW -> t == ThemeType.RAW;
                case DIY -> t == ThemeType.DIY;
            };
        }
    }

    private record PillRect(int x, int y, int w, int h, String label, boolean active, int accentColor,
                            String tooltip, Runnable action) {
        boolean hit(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private final Screen parentScreen;
    private final String initialItemId;
    private final String initialSearchQuery;

    private EditBox searchBox;
    private final RoomPreviewWidget previewWidget = new RoomPreviewWidget();

    // Active state
    private ScreenTab activeTab;
    private LevelContext autoLevelContext = new LevelContext(25, LevelSource.DEFAULT, "");
    private boolean manualLevelOverride = false;
    private boolean levelInitialized = false;
    private int contextPollTicks = 0;
    private int vaultLevel = 25;
    private SourceFilter sourceFilter = persistedSourceFilter;
    private ThemeFilter themeFilter = persistedThemeFilter;
    private boolean hideTrace = persistedHideTrace;
    private boolean sortByExpected = persistedSortByExpected;
    private boolean inventoryOnly = persistedInventoryOnly;
    private boolean trackedOnly = persistedTrackedOnly;

    private VaultLevelIndex currentIndex;
    private List<IndexedItemSummary> filteredItems = Collections.emptyList();
    private String selectedItemId;

    private List<ThemeItemReport> filteredThemes = Collections.emptyList();
    private int hiddenTraceCount = 0;
    private String selectedThemeId;

    private List<RoomItemMatch> filteredRooms = Collections.emptyList();
    private String selectedRoomTemplateId;

    // Scroll offsets (in pixels)
    private double itemScroll = 0;
    private double themeScroll = 0;
    private double roomScroll = 0;
    private double trackerScroll = 0;

    // Computed layout rectangles
    private int panelX, panelY, panelW, panelH;
    private int col1X, col1W, col2X, col2W, col3X, col3W;
    private int bodyY, bodyH;
    private int itemListY, itemListH;
    private int themeListY, themeListH;
    private int roomListY, roomListH;
    private int previewY, previewH;

    // Interactive pills & tabs rebuilt each layout/render
    private final List<PillRect> tabPills = new ArrayList<>();
    private final List<PillRect> pills = new ArrayList<>();
    private final List<PillRect> trackedCardButtons = new ArrayList<>();
    private int headerControlsLeftX;
    private int headerTabsEndX;
    private int headerTitleMaxW;
    private int trackedStripControlsLeftX;
    private ItemStack headerIcon = ItemStack.EMPTY;

    // Deferred hover tooltip rendered last (outside scissor!)
    private List<Component> pendingTooltip = null;
    private ItemStack pendingItemTooltip = ItemStack.EMPTY;
    private int tooltipX, tooltipY;

    // Track manager state transition so screen auto-populates once async indexing completes
    private VaultIndexManager.State lastSeenState = null;

    public VaultFinderScreen(Screen parentScreen, String initialItemId, String initialSearchQuery) {
        this(parentScreen, initialItemId, initialSearchQuery, ScreenTab.SEARCH);
    }

    public VaultFinderScreen(Screen parentScreen, String initialItemId, String initialSearchQuery, ScreenTab initialTab) {
        super(new TranslatableComponent("vrf.screen.title"));
        this.parentScreen = parentScreen;
        this.initialItemId = initialItemId;
        this.initialSearchQuery = initialSearchQuery;
        this.activeTab = (initialItemId != null || initialSearchQuery != null)
                ? ScreenTab.SEARCH
                : (initialTab != null ? initialTab : ScreenTab.SEARCH);
    }

    @Override
    protected void init() {
        super.init();
        if (headerIcon.isEmpty()) {
            ItemStack crystal = VaultNameHelper.getItemStack("the_vault:vault_crystal");
            headerIcon = crystal.isEmpty() ? new ItemStack(Items.COMPASS) : crystal;
        }

        if (!levelInitialized) {
            levelInitialized = true;
            autoLevelContext = ActiveVaultBridge.resolveCurrentLevelContext();
            vaultLevel = autoLevelContext.level();
            manualLevelOverride = false;
        }

        computeLayout();

        String startQuery = initialSearchQuery != null ? initialSearchQuery
                : (initialItemId != null ? "" : persistedSearch);

        int searchX = col1X + 6;
        int searchY = bodyY + 7;
        int searchW = Math.max(40, col1W - 26);

        searchBox = new EditBox(this.font, searchX + 2, searchY + 4, searchW - 4, 12,
                new TranslatableComponent("vrf.search.placeholder"));
        searchBox.setMaxLength(80);
        searchBox.setBordered(false);
        searchBox.setTextColor(COL_TEXT_PRIMARY);
        searchBox.setTextColorUneditable(COL_TEXT_MUTED);
        searchBox.setValue(startQuery);
        searchBox.setResponder(val -> {
            persistedSearch = val;
            itemScroll = 0;
            rebuildItemList();
        });
        addWidget(searchBox);
        boolean isSearchTab = (activeTab == ScreenTab.SEARCH);
        searchBox.setVisible(isSearchTab);
        if (isSearchTab) {
            setInitialFocus(searchBox);
            searchBox.setFocus(true);
        } else {
            searchBox.setFocus(false);
        }

        if (initialItemId != null) {
            selectedItemId = initialItemId;
            persistedItemId = initialItemId;
        } else if (selectedItemId == null) {
            selectedItemId = persistedItemId;
        }

        syncFromIndexManager();
        rebuildPills();
    }

    private void computeLayout() {
        int marginX = Math.max(6, Math.min(24, this.width / 28));
        int marginY = Math.max(6, Math.min(20, this.height / 28));
        panelW = Math.min(this.width - marginX * 2, 760);
        panelH = Math.min(this.height - marginY * 2, 460);
        panelX = (this.width - panelW) / 2;
        panelY = (this.height - panelH) / 2;

        int headerH = 26;
        int filterH = 22;
        bodyY = panelY + headerH + filterH + 4;
        bodyH = Math.max(120, panelH - (headerH + filterH + 8));

        int gutter = 4;
        int innerW = panelW - 12 - gutter * 2;
        col1W = Math.max(106, (int) (innerW * 0.27));
        col2W = Math.max(128, (int) (innerW * 0.33));
        col3W = Math.max(144, innerW - col1W - col2W);

        col1X = panelX + 6;
        col2X = col1X + col1W + gutter;
        col3X = col2X + col2W + gutter;

        // Column 1: search box (26px) + quick filter strip (18px) + list
        itemListY = bodyY + 46;
        itemListH = Math.max(40, bodyH - 50);

        // Column 2: selected item banner (38px) + sort bar (18px) + theme list
        themeListY = bodyY + 58;
        themeListH = Math.max(40, bodyH - 62);

        // Column 3: theme header (24px) + room list + bottom preview panel
        previewH = Math.max(92, Math.min(126, (int) (bodyH * 0.39)));
        roomListY = bodyY + 26;
        roomListH = Math.max(44, bodyH - 26 - previewH - 6);
        previewY = roomListY + roomListH + 4;
    }

    private void rebuildPills() {
        pills.clear();
        tabPills.clear();
        VaultTrackerManager tm = VaultTrackerManager.getInstance();
        int trackedCnt = tm.getTrackedCount();

        int hx = panelX + panelW - 6;
        int hy = panelY + 5;

        // Top-right controls: [X] [Reload] [+] [Level] [-]
        int closeW = 16;
        hx -= closeW;
        pills.add(new PillRect(hx, hy, closeW, 16, "×", false, COL_RED,
                I18n.get("vrf.tooltip.close"), this::onClose));
        hx -= 4;

        String reloadLbl = I18n.get("vrf.btn.reload");
        int reloadW = font.width(reloadLbl) + 8;
        hx -= reloadW;
        pills.add(new PillRect(hx, hy, reloadW, 16, reloadLbl, false, COL_CYAN,
                I18n.get("vrf.tooltip.reload"), () -> {
            VaultIndexManager.getInstance().reloadAsync();
            VaultRoomRadar.getInstance().invalidateBlockCaches();
            lastSeenState = null;
        }));
        hx -= 6;

        // Level stepper (Auto follows active Vault inside a Vault, or Player Vault Level outside)
        int stepW = 15;
        hx -= stepW;
        pills.add(new PillRect(hx, hy, stepW, 16, "+", false, COL_GOLD,
                I18n.get("vrf.tooltip.level_up"), () -> adjustLevel(1)));
        hx -= 2;

        String lvlText = formatLevelPillLabel();
        int lvlAccent = resolveLevelPillAccent();
        String lvlTooltip = formatLevelPillTooltip();
        int lvlW = font.width(lvlText) + 10;
        hx -= lvlW;
        pills.add(new PillRect(hx, hy, lvlW, 16, lvlText, true, lvlAccent,
                lvlTooltip, this::resetLevelToAuto));
        hx -= 2;

        hx -= stepW;
        pills.add(new PillRect(hx, hy, stepW, 16, "-", false, COL_GOLD,
                I18n.get("vrf.tooltip.level_down"), () -> adjustLevel(-1)));
        headerControlsLeftX = hx;

        // Header Tabs right next to title: [资源查询] [★ 追踪管理 (N/5)]
        String tab1Lbl = I18n.get("vrf.tab.search");
        int tab1W = font.width(tab1Lbl) + 14;
        String tab2Lbl = trackedCnt > 0
                ? I18n.get("vrf.tab.tracked_count", trackedCnt, VaultTrackerManager.MAX_TRACKED)
                : I18n.get("vrf.tab.tracked");
        int tab2W = font.width(tab2Lbl) + 14;

        String titleStr = I18n.get("vrf.screen.title");
        int fullTitleW = font.width(titleStr);
        int maxAllowedTitleW = Math.max(36, (headerControlsLeftX - 10) - (panelX + 26) - (tab1W + 4 + tab2W + 8));
        headerTitleMaxW = Math.min(fullTitleW, maxAllowedTitleW);

        int tabX = panelX + 26 + headerTitleMaxW + 8;
        int tabY = panelY + 4;
        int tabH = 23;
        tabPills.add(new PillRect(tabX, tabY, tab1W, tabH, tab1Lbl, activeTab == ScreenTab.SEARCH, COL_GOLD,
                I18n.get("vrf.tooltip.tab_search"), () -> switchTab(ScreenTab.SEARCH)));
        tabPills.add(new PillRect(tabX + tab1W + 4, tabY, tab2W, tabH, tab2Lbl, activeTab == ScreenTab.TRACKED, COL_GOLD,
                I18n.get("vrf.tooltip.tab_tracked"), () -> switchTab(ScreenTab.TRACKED)));
        headerTabsEndX = tabX + tab1W + 4 + tab2W;

        int fy = panelY + 29;
        if (activeTab == ScreenTab.TRACKED) {
            // Second strip on Tracked Manager Tab: tracker controls aligned right
            int rx = panelX + panelW - 6;
            int minLeft = panelX + 120;

            if (trackedCnt > 0) {
                String clrLbl = I18n.get("vrf.tracked.btn.clear_all");
                int clrW = font.width(clrLbl) + 8;
                if (rx - clrW >= minLeft) {
                    rx -= clrW;
                    pills.add(new PillRect(rx, fy, clrW, 15, clrLbl, false, COL_RED,
                            I18n.get("vrf.tooltip.clear_tracked"), () -> {
                        tm.clearTracked();
                        VaultRoomRadar.getInstance().invalidateBlockCaches();
                        trackerScroll = 0;
                        if (trackedOnly) {
                            rebuildItemList();
                        } else {
                            rebuildPills();
                        }
                    }));
                    rx -= 5;
                }
            }

            String testLbl = I18n.get(tm.isTestHudOutsideVault() ? "vrf.btn.test_hud.on" : "vrf.btn.test_hud.off");
            int testW = font.width(testLbl) + 8;
            if (rx - testW >= minLeft) {
                rx -= testW;
                pills.add(new PillRect(rx, fy, testW, 15, testLbl, tm.isTestHudOutsideVault(), COL_CYAN,
                        I18n.get("vrf.tooltip.test_hud_toggle"), () -> {
                    tm.setTestHudOutsideVault(!tm.isTestHudOutsideVault());
                    rebuildPills();
                }));
                rx -= 3;
            }

            String soundLbl = I18n.get(tm.isSoundEnabled() ? "vrf.btn.sound.on" : "vrf.btn.sound.off");
            int soundW = font.width(soundLbl) + 8;
            if (rx - soundW >= minLeft) {
                rx -= soundW;
                pills.add(new PillRect(rx, fy, soundW, 15, soundLbl, tm.isSoundEnabled(), COL_GREEN,
                        I18n.get("vrf.tooltip.sound_toggle"), () -> {
                    tm.toggleSound();
                    rebuildPills();
                }));
                rx -= 3;
            }

            String markerLbl = I18n.get(tm.isMarkerEnabled() ? "vrf.btn.marker.on" : "vrf.btn.marker.off");
            int markerW = font.width(markerLbl) + 8;
            if (rx - markerW >= minLeft) {
                rx -= markerW;
                pills.add(new PillRect(rx, fy, markerW, 15, markerLbl, tm.isMarkerEnabled(), COL_MAGENTA,
                        I18n.get("vrf.tooltip.marker_toggle"), () -> {
                    tm.toggleMarker();
                    rebuildPills();
                }));
                rx -= 3;
            }

            String hudLbl = I18n.get(tm.isHudEnabled() ? "vrf.btn.hud.on" : "vrf.btn.hud.off");
            int hudW = font.width(hudLbl) + 8;
            if (rx - hudW >= minLeft) {
                rx -= hudW;
                pills.add(new PillRect(rx, fy, hudW, 15, hudLbl, tm.isHudEnabled(), COL_GOLD,
                        I18n.get("vrf.tooltip.hud_toggle"), () -> {
                    tm.toggleHud();
                    rebuildPills();
                }));
            }
            trackedStripControlsLeftX = rx;

            // Empty-state CTA button inside Tracked Manager body
            if (trackedCnt == 0) {
                String goLbl = I18n.get("vrf.tracked.empty.go_search");
                int goW = Math.min(panelW - 40, font.width(goLbl) + 18);
                int goX = panelX + (panelW - goW) / 2;
                int goY = bodyY + bodyH / 2 + 28;
                if (goY + 18 < bodyY + bodyH - 4) {
                    pills.add(new PillRect(goX, goY, goW, 18, goLbl, true, COL_GOLD, null,
                            () -> switchTab(ScreenTab.SEARCH)));
                }
            }
            return;
        }

        // Second strip (Search tab): Source filters (left) + Theme filters + Hide trace (right)
        int fx = panelX + 6;
        for (SourceFilter sf : SourceFilter.values()) {
            String lbl = I18n.get(sf.langKey);
            int w = font.width(lbl) + 8;
            if (fx + w > panelX + panelW - 160) break;
            boolean active = (sourceFilter == sf);
            pills.add(new PillRect(fx, fy, w, 15, lbl, active, COL_GREEN, null, () -> {
                sourceFilter = sf;
                persistedSourceFilter = sf;
                themeScroll = 0;
                roomScroll = 0;
                rebuildItemList();
            }));
            fx += w + 3;
        }

        // Theme filters + Hide low-rate aligned right on filter bar
        int rx = panelX + panelW - 6;
        String traceLbl = I18n.get(hideTrace ? "vrf.filter.hide_trace.on" : "vrf.filter.hide_trace.off");
        int traceW = font.width(traceLbl) + 8;
        rx -= traceW;
        pills.add(new PillRect(rx, fy, traceW, 15, traceLbl, hideTrace, COL_AMBER,
                I18n.get("vrf.tooltip.hide_trace"), () -> {
            hideTrace = !hideTrace;
            persistedHideTrace = hideTrace;
            themeScroll = 0;
            rebuildThemeList();
        }));
        rx -= 6;

        ThemeFilter[] tfs = ThemeFilter.values();
        for (int i = tfs.length - 1; i >= 0; i--) {
            ThemeFilter tf = tfs[i];
            String lbl = I18n.get(tf.langKey);
            int w = font.width(lbl) + 8;
            if (rx - w < fx + 4) break;
            rx -= w;
            boolean active = (themeFilter == tf);
            pills.add(new PillRect(rx, fy, w, 15, lbl, active, COL_CYAN, null, () -> {
                themeFilter = tf;
                persistedThemeFilter = tf;
                themeScroll = 0;
                rebuildThemeList();
            }));
            rx -= 3;
        }

        // Column 1 quick filter: [全部] [背包物品] + Clear search [x]
        int clearX = col1X + col1W - 18;
        int clearY = bodyY + 7;
        if (searchBox != null && !searchBox.getValue().isEmpty()) {
            pills.add(new PillRect(clearX, clearY + 1, 13, 14, "×", false, COL_TEXT_SECONDARY,
                    I18n.get("vrf.tooltip.clear_search"), () -> {
                searchBox.setValue("");
                searchBox.setFocus(true);
            }));
        }

        int qy = bodyY + 28;
        String allItemsLbl = I18n.get("vrf.filter.items.all");
        int aw = font.width(allItemsLbl) + 6;
        pills.add(new PillRect(col1X + 5, qy, aw, 14, allItemsLbl, !inventoryOnly && !trackedOnly, COL_GOLD, null, () -> {
            inventoryOnly = false;
            trackedOnly = false;
            persistedInventoryOnly = false;
            persistedTrackedOnly = false;
            itemScroll = 0;
            rebuildItemList();
        }));
        String invLbl = I18n.get("vrf.filter.items.inventory");
        int iw = font.width(invLbl) + 6;
        pills.add(new PillRect(col1X + 5 + aw + 2, qy, iw, 14, invLbl, inventoryOnly, COL_CYAN,
                I18n.get("vrf.tooltip.inventory_filter"), () -> {
            inventoryOnly = true;
            trackedOnly = false;
            persistedInventoryOnly = true;
            persistedTrackedOnly = false;
            itemScroll = 0;
            rebuildItemList();
        }));
        String trkLbl = trackedCnt > 0
                ? I18n.get("vrf.filter.items.tracked_count", trackedCnt)
                : I18n.get("vrf.filter.items.tracked");
        int tw = font.width(trkLbl) + 6;
        if (col1X + 5 + aw + 2 + iw + 2 + tw <= col1X + col1W - 22) {
            pills.add(new PillRect(col1X + 5 + aw + 2 + iw + 2, qy, tw, 14, trkLbl, trackedOnly, COL_GOLD,
                    I18n.get("vrf.tooltip.tracked_filter"), () -> {
                inventoryOnly = false;
                trackedOnly = true;
                persistedInventoryOnly = false;
                persistedTrackedOnly = true;
                itemScroll = 0;
                rebuildItemList();
            }));
        }

        // Column 1 empty-state 1-click Reset Filters button when filters/search hide everything
        if (currentIndex != null && filteredItems.isEmpty() && hasActiveItemFiltersOrQuery()) {
            String rstLbl = I18n.get("vrf.empty.reset_filters");
            int rstW = Math.min(col1W - 16, font.width(rstLbl) + 12);
            int rstX = col1X + (col1W - rstW) / 2;
            int rstY = itemListY + 52;
            if (rstY + 16 < itemListY + itemListH) {
                pills.add(new PillRect(rstX, rstY, rstW, 16, rstLbl, true, COL_CYAN, null, this::resetItemFilters));
            }
        }

        // Column 2: Track button right inside the selected-item banner
        if (selectedItemId != null) {
            boolean isTracked = tm.isTracked(selectedItemId);
            String tbLbl = I18n.get(isTracked ? "vrf.btn.tracked" : "vrf.btn.track");
            int tbW = font.width(tbLbl) + 10;
            int tbX = col2X + col2W - tbW - 5;
            int tbY = bodyY + 11;
            pills.add(new PillRect(tbX, tbY, tbW, 16, tbLbl, isTracked, COL_GOLD,
                    I18n.get(isTracked ? "vrf.tooltip.untrack_item" : "vrf.tooltip.track_item"), () -> {
                tm.toggleTrack(selectedItemId);
                VaultRoomRadar.getInstance().invalidateBlockCaches();
                if (trackedOnly) {
                    rebuildItemList();
                } else {
                    rebuildPills();
                }
            }));
        }

        // Column 2 sort toggles: [按平均产量] [按遇到概率]
        int sy = bodyY + 41;
        String expLbl = I18n.get("vrf.sort.expected");
        int ew = font.width(expLbl) + 8;
        pills.add(new PillRect(col2X + 6, sy, ew, 14, expLbl, sortByExpected, COL_GOLD, null, () -> {
            sortByExpected = true;
            persistedSortByExpected = true;
            rebuildThemeList();
        }));
        String hitLbl = I18n.get("vrf.sort.hit_rate");
        int hw = font.width(hitLbl) + 8;
        pills.add(new PillRect(col2X + 6 + ew + 3, sy, hw, 14, hitLbl, !sortByExpected, COL_GOLD, null, () -> {
            sortByExpected = false;
            persistedSortByExpected = false;
            rebuildThemeList();
        }));

        // Column 3 Preview View Mode toggle ([俯视(内部)] / [侧剖面])
        if (selectedRoomTemplateId != null && previewWidget.getCurrentLayout() != null) {
            int mapSize = Math.min(previewH - 12, Math.max(68, col3W / 2 - 12));
            int infoX = col3X + 8 + mapSize + 8;
            int infoW = Math.max(40, (col3X + col3W - 6) - infoX);
            String modeLbl = previewWidget.getViewMode() == RoomPreviewWidget.ViewMode.TOP_DOWN
                    ? I18n.get("vrf.preview.mode.top")
                    : I18n.get("vrf.preview.mode.side");
            int mw = Math.min(infoW, font.width(modeLbl) + 10);
            pills.add(new PillRect(infoX, previewY + 6, mw, 15, modeLbl, true, COL_CYAN,
                    I18n.get("vrf.tooltip.toggle_preview"), () -> {
                previewWidget.toggleViewMode();
                rebuildPills();
            }));
        }
    }

    private String formatLevelPillLabel() {
        if (manualLevelOverride) {
            return I18n.get("vrf.level.label.manual", vaultLevel);
        }
        return switch (autoLevelContext.source()) {
            case VAULT -> I18n.get("vrf.level.label.vault", vaultLevel);
            case PLAYER -> I18n.get("vrf.level.label.player", vaultLevel);
            case DEFAULT -> I18n.get("vrf.level.label", vaultLevel);
        };
    }

    private int resolveLevelPillAccent() {
        if (manualLevelOverride) return COL_AMBER;
        return autoLevelContext.source() == LevelSource.VAULT ? COL_GREEN : COL_GOLD;
    }

    private String formatLevelPillTooltip() {
        if (manualLevelOverride) {
            String actualDesc = switch (autoLevelContext.source()) {
                case VAULT -> I18n.get("vrf.level.label.vault", autoLevelContext.level());
                case PLAYER -> I18n.get("vrf.level.label.player", autoLevelContext.level());
                case DEFAULT -> I18n.get("vrf.level.label", autoLevelContext.level());
            };
            return I18n.get("vrf.tooltip.level_manual", vaultLevel, actualDesc);
        }
        return switch (autoLevelContext.source()) {
            case VAULT -> I18n.get("vrf.tooltip.level_auto_vault", vaultLevel);
            case PLAYER -> I18n.get("vrf.tooltip.level_auto_player", vaultLevel);
            case DEFAULT -> I18n.get("vrf.tooltip.level_info");
        };
    }

    private void resetLevelToAuto() {
        autoLevelContext = ActiveVaultBridge.resolveCurrentLevelContext();
        manualLevelOverride = false;
        if (vaultLevel != autoLevelContext.level()) {
            vaultLevel = autoLevelContext.level();
            loadIndexForCurrentLevel();
        }
        rebuildPills();
    }

    private void switchTab(ScreenTab tab) {
        if (tab == null || tab == activeTab) return;
        activeTab = tab;
        if (searchBox != null) {
            boolean isSearch = (tab == ScreenTab.SEARCH);
            searchBox.setVisible(isSearch);
            searchBox.setFocus(isSearch);
            setFocused(isSearch ? searchBox : null);
        }
        rebuildPills();
    }

    private void jumpToItemInSearch(String itemId) {
        if (itemId == null || itemId.isEmpty()) return;
        selectedItemId = itemId;
        persistedItemId = itemId;
        activeTab = ScreenTab.SEARCH;
        if (searchBox != null) {
            searchBox.setVisible(true);
        }
        // Clear restrictive filters if the jumped item is hidden by them
        boolean needReset = inventoryOnly || trackedOnly || sourceFilter != SourceFilter.ALL
                || (searchBox != null && !searchBox.getValue().trim().isEmpty());
        if (needReset) {
            inventoryOnly = false;
            trackedOnly = false;
            sourceFilter = SourceFilter.ALL;
            persistedInventoryOnly = false;
            persistedTrackedOnly = false;
            persistedSourceFilter = SourceFilter.ALL;
            persistedSearch = "";
            if (searchBox != null && !searchBox.getValue().isEmpty()) {
                searchBox.setValue("");
            } else {
                rebuildItemList();
            }
        } else {
            rebuildItemList();
        }
        // Scroll item list to selected item
        for (int i = 0; i < filteredItems.size(); i++) {
            if (filteredItems.get(i).itemId().equals(itemId)) {
                itemScroll = clampScroll(i * ITEM_ROW_H - itemListH / 3.0,
                        filteredItems.size() * ITEM_ROW_H, itemListH);
                break;
            }
        }
        themeScroll = 0;
        roomScroll = 0;
        rebuildThemeList();
        if (searchBox != null) {
            searchBox.setFocus(false);
            setFocused(null);
        }
        rebuildPills();
    }

    private void adjustLevel(int dir) {
        if (Screen.hasShiftDown()) {
            vaultLevel = Math.max(0, Math.min(100, vaultLevel + dir));
        } else {
            if (dir > 0) {
                int next = 100;
                for (int p : LEVEL_PRESETS) {
                    if (p > vaultLevel) {
                        next = p;
                        break;
                    }
                }
                vaultLevel = next;
            } else {
                int prev = 0;
                for (int i = LEVEL_PRESETS.length - 1; i >= 0; i--) {
                    if (LEVEL_PRESETS[i] < vaultLevel) {
                        prev = LEVEL_PRESETS[i];
                        break;
                    }
                }
                vaultLevel = prev;
            }
        }
        manualLevelOverride = (vaultLevel != autoLevelContext.level());
        loadIndexForCurrentLevel();
        rebuildPills();
    }

    private void syncFromIndexManager() {
        VaultIndexManager mgr = VaultIndexManager.getInstance();
        VaultIndexManager.State st = mgr.getState();
        if (st != lastSeenState) {
            lastSeenState = st;
            if (st == VaultIndexManager.State.READY) {
                loadIndexForCurrentLevel();
                rebuildPills();
            }
        } else if (st == VaultIndexManager.State.READY
                && (currentIndex == null || currentIndex.getVaultLevel() != vaultLevel)) {
            VaultLevelIndex ready = mgr.getCachedLevel(vaultLevel);
            if (ready != null) {
                currentIndex = ready;
                rebuildItemList();
                rebuildPills();
            } else if (currentIndex == null) {
                VaultLevelIndex fallback = mgr.getBestAvailableIndex(vaultLevel);
                if (fallback != null) {
                    currentIndex = fallback;
                    rebuildItemList();
                    rebuildPills();
                }
            }
        }
    }

    private void loadIndexForCurrentLevel() {
        VaultIndexManager mgr = VaultIndexManager.getInstance();
        VaultLevelIndex idx = mgr.getOrRequestLevelAsync(vaultLevel);
        if (idx == null) {
            // Keep showing current level (or best cached fallback if freshly opened) while target level builds
            if (currentIndex == null) {
                VaultLevelIndex fallback = mgr.getBestAvailableIndex(vaultLevel);
                if (fallback != null) {
                    currentIndex = fallback;
                    rebuildItemList();
                }
            }
            return;
        }
        currentIndex = idx;
        rebuildItemList();
    }

    private boolean hasActiveItemFiltersOrQuery() {
        boolean hasQuery = searchBox != null && !searchBox.getValue().trim().isEmpty();
        return hasQuery || inventoryOnly || trackedOnly || sourceFilter != SourceFilter.ALL;
    }

    private void resetItemFilters() {
        inventoryOnly = false;
        trackedOnly = false;
        sourceFilter = SourceFilter.ALL;
        persistedInventoryOnly = false;
        persistedTrackedOnly = false;
        persistedSourceFilter = SourceFilter.ALL;
        persistedSearch = "";
        itemScroll = 0;
        themeScroll = 0;
        roomScroll = 0;
        if (searchBox != null && !searchBox.getValue().isEmpty()) {
            searchBox.setValue("");
        } else {
            rebuildItemList();
        }
    }

    private String describeActiveItemFilters() {
        List<String> active = new ArrayList<>(3);
        if (trackedOnly) active.add(I18n.get("vrf.filter.items.tracked"));
        if (inventoryOnly) active.add(I18n.get("vrf.filter.items.inventory"));
        if (sourceFilter != SourceFilter.ALL) active.add(I18n.get(sourceFilter.langKey));
        return String.join(" · ", active);
    }

    private void rebuildItemList() {
        if (currentIndex == null) {
            filteredItems = Collections.emptyList();
            rebuildThemeList();
            return;
        }

        String query = searchBox != null ? searchBox.getValue().trim().toLowerCase(Locale.ROOT) : "";
        Set<String> invItems = inventoryOnly ? collectPlayerInventoryItemIds() : null;

        List<IndexedItemSummary> matches = new ArrayList<>();
        Map<String, Integer> scores = query.isEmpty() ? null : new HashMap<>();
        for (IndexedItemSummary summary : currentIndex.getAllItems()) {
            if (sourceFilter != SourceFilter.ALL && !hasAnySource(summary.sources(), sourceFilter.kinds)) {
                continue;
            }
            if (invItems != null && !invItems.contains(summary.itemId())) {
                continue;
            }
            if (trackedOnly && !VaultTrackerManager.getInstance().isTracked(summary.itemId())) {
                continue;
            }
            if (!query.isEmpty()) {
                int sc = computeSearchScore(summary.itemId(), query);
                if (sc <= 0) continue;
                scores.put(summary.itemId(), sc);
            }
            matches.add(summary);
        }

        // If user typed a query, rank exact / Pinyin-prefix / initials matches higher
        if (scores != null) {
            matches.sort((a, b) -> {
                int sa = scores.getOrDefault(a.itemId(), 0);
                int sb = scores.getOrDefault(b.itemId(), 0);
                if (sa != sb) return Integer.compare(sb, sa);
                return Integer.compare(b.themeCount(), a.themeCount());
            });
        }

        filteredItems = matches;

        // Preserve selectedItemId if still present; otherwise pick first match
        boolean stillPresent = false;
        if (selectedItemId != null) {
            for (IndexedItemSummary s : filteredItems) {
                if (s.itemId().equals(selectedItemId)) {
                    stillPresent = true;
                    break;
                }
            }
        }
        if (!stillPresent) {
            selectedItemId = filteredItems.isEmpty() ? null : filteredItems.get(0).itemId();
            if (selectedItemId != null) persistedItemId = selectedItemId;
            themeScroll = 0;
            roomScroll = 0;
        }

        rebuildThemeList();
        rebuildPills();
    }

    private void rebuildThemeList() {
        if (currentIndex == null || selectedItemId == null) {
            filteredThemes = Collections.emptyList();
            hiddenTraceCount = 0;
            selectedThemeId = null;
            rebuildRoomList();
            return;
        }

        List<ThemeItemReport> all = currentIndex.getThemesForItem(selectedItemId);
        List<ThemeItemReport> eligible = new ArrayList<>();
        for (ThemeItemReport r : all) {
            if (!themeFilter.matches(r.theme().themeType())) continue;
            if (r.roomsFor(sourceFilter.kinds).isEmpty()) continue;
            if (r.expectedPerSlotFor(sourceFilter.kinds) <= 1e-7 && r.slotHitProbFor(sourceFilter.kinds) <= 1e-7) continue;
            eligible.add(r);
        }

        eligible.sort((a, b) -> {
            if (sortByExpected) {
                int cmp = Double.compare(b.expectedPerSlotFor(sourceFilter.kinds), a.expectedPerSlotFor(sourceFilter.kinds));
                if (cmp != 0) return cmp;
                return Double.compare(b.slotHitProbFor(sourceFilter.kinds), a.slotHitProbFor(sourceFilter.kinds));
            } else {
                int cmp = Double.compare(b.slotHitProbFor(sourceFilter.kinds), a.slotHitProbFor(sourceFilter.kinds));
                if (cmp != 0) return cmp;
                return Double.compare(b.expectedPerSlotFor(sourceFilter.kinds), a.expectedPerSlotFor(sourceFilter.kinds));
            }
        });

        int hidden = 0;
        List<ThemeItemReport> shown;
        if (hideTrace && eligible.size() > 1) {
            double bestHit = eligible.stream()
                    .mapToDouble(r -> r.slotHitProbFor(sourceFilter.kinds))
                    .max().orElse(0.0);
            if (bestHit >= 0.02) {
                shown = new ArrayList<>();
                for (ThemeItemReport r : eligible) {
                    if (r.slotHitProbFor(sourceFilter.kinds) >= 0.01) {
                        shown.add(r);
                    } else {
                        hidden++;
                    }
                }
                if (shown.isEmpty()) {
                    shown = eligible;
                    hidden = 0;
                }
            } else {
                shown = eligible;
            }
        } else {
            shown = eligible;
        }

        filteredThemes = shown;
        hiddenTraceCount = hidden;

        boolean themeStillPresent = false;
        if (selectedThemeId != null) {
            for (ThemeItemReport r : filteredThemes) {
                if (r.theme().id().equals(selectedThemeId)) {
                    themeStillPresent = true;
                    break;
                }
            }
        }
        if (!themeStillPresent) {
            selectedThemeId = filteredThemes.isEmpty() ? null : filteredThemes.get(0).theme().id();
            roomScroll = 0;
        }

        rebuildRoomList();
    }

    private void rebuildRoomList() {
        ThemeItemReport selectedTheme = getSelectedThemeReport();
        if (selectedTheme == null) {
            filteredRooms = Collections.emptyList();
            selectedRoomTemplateId = null;
            previewWidget.setLayout(null);
            rebuildPills();
            return;
        }

        List<RoomItemMatch> rooms = new ArrayList<>(selectedTheme.roomsFor(sourceFilter.kinds));
        rooms.sort((a, b) -> {
            double ea = a.roomWeight() * a.expectedCountFor(sourceFilter.kinds);
            double eb = b.roomWeight() * b.expectedCountFor(sourceFilter.kinds);
            int cmp = Double.compare(eb, ea);
            if (cmp != 0) return cmp;
            return Double.compare(b.expectedCountFor(sourceFilter.kinds), a.expectedCountFor(sourceFilter.kinds));
        });
        filteredRooms = rooms;

        boolean roomStillPresent = false;
        if (selectedRoomTemplateId != null) {
            for (RoomItemMatch r : filteredRooms) {
                if (r.templateId().equals(selectedRoomTemplateId)) {
                    roomStillPresent = true;
                    break;
                }
            }
        }
        if (!roomStillPresent) {
            selectedRoomTemplateId = filteredRooms.isEmpty() ? null : filteredRooms.get(0).templateId();
        }

        refreshRoomPreview();
        rebuildPills();
    }

    private void refreshRoomPreview() {
        RoomItemMatch room = getSelectedRoomMatch();
        if (room == null) {
            previewWidget.setLayout(null);
            return;
        }
        StructureLayout layout = VaultIndexManager.getInstance().getRoomLayout(
                room.templateId(),
                room.highlightBlocks(),
                room.highlightPlaceholders()
        );
        previewWidget.setLayout(layout);
    }

    private ThemeItemReport getSelectedThemeReport() {
        if (selectedThemeId == null) return null;
        for (ThemeItemReport r : filteredThemes) {
            if (r.theme().id().equals(selectedThemeId)) return r;
        }
        return null;
    }

    private RoomItemMatch getSelectedRoomMatch() {
        if (selectedRoomTemplateId == null) return null;
        for (RoomItemMatch r : filteredRooms) {
            if (r.templateId().equals(selectedRoomTemplateId)) return r;
        }
        return null;
    }

    @Override
    public void tick() {
        super.tick();
        if (searchBox != null && activeTab == ScreenTab.SEARCH) {
            searchBox.tick();
        }
        syncFromIndexManager();

        contextPollTicks++;
        if (contextPollTicks >= 20) {
            contextPollTicks = 0;
            LevelContext fresh = ActiveVaultBridge.resolveCurrentLevelContext();
            if (!fresh.equals(autoLevelContext)) {
                autoLevelContext = fresh;
                if (!manualLevelOverride && vaultLevel != fresh.level()) {
                    vaultLevel = fresh.level();
                    loadIndexForCurrentLevel();
                }
                rebuildPills();
            }
        }
    }

    @Override
    public void render(PoseStack poseStack, int mouseX, int mouseY, float partialTick) {
        pendingTooltip = null;
        pendingItemTooltip = ItemStack.EMPTY;

        // 1. Dark backdrop scrim
        fill(poseStack, 0, 0, this.width, this.height, COL_SCRIM);

        // 2. Main outer frame + subtle gold top bar
        drawFramedBox(poseStack, panelX, panelY, panelW, panelH, COL_BG, COL_BORDER_BRIGHT);
        fill(poseStack, panelX + 1, panelY + 1, panelX + panelW - 1, panelY + 2, COL_GOLD);

        // 3. Header bar & Second strip (Filter bar on Search tab / Tracker controls on Tracked tab)
        fill(poseStack, panelX + 1, panelY + 2, panelX + panelW - 1, panelY + 26, COL_HEADER);
        fill(poseStack, panelX + 1, panelY + 26, panelX + panelW - 1, panelY + 27, COL_BORDER);
        fill(poseStack, panelX + 1, panelY + 27, panelX + panelW - 1, panelY + 48, COL_FILTER_BAR);
        fill(poseStack, panelX + 1, panelY + 48, panelX + panelW - 1, panelY + 49, COL_BORDER);

        // Header icon & title
        this.itemRenderer.renderGuiItem(headerIcon, panelX + 6, panelY + 5);
        String titleStr = VaultNameHelper.truncate(this.font, I18n.get("vrf.screen.title"), Math.max(36, headerTitleMaxW));
        drawString(poseStack, this.font, titleStr, panelX + 26, panelY + 9, COL_TEXT_PRIMARY);

        // Top-level Tabs: [资源查询] [★ 追踪管理 (N/5)]
        for (PillRect tab : tabPills) {
            renderTab(poseStack, tab, mouseX, mouseY);
        }

        // Header status badge between tabs and right controls
        int statusX = headerTabsEndX + 8;
        int statusMaxW = Math.max(0, headerControlsLeftX - 6 - statusX);
        VaultIndexManager mgrForHdr = VaultIndexManager.getInstance();
        int bLvl = mgrForHdr.getBuildingLevel();
        String lvlErr = mgrForHdr.getLastLevelError();
        if (statusMaxW >= 44) {
            if (bLvl >= 0) {
                String busy = VaultNameHelper.truncate(this.font,
                        I18n.get("vrf.header.switching_level", bLvl), statusMaxW);
                drawString(poseStack, this.font, busy, statusX, panelY + 9, COL_AMBER);
            } else if (lvlErr != null) {
                String err = VaultNameHelper.truncate(this.font,
                        I18n.get("vrf.header.level_error", lvlErr), statusMaxW);
                drawString(poseStack, this.font, err, statusX, panelY + 9, 0xFFFF6B6B);
            } else if (currentIndex != null && activeTab == ScreenTab.SEARCH) {
                String countBadge = VaultNameHelper.truncate(this.font,
                        I18n.get("vrf.header.indexed_count", currentIndex.getAllItems().size()), statusMaxW);
                drawString(poseStack, this.font, countBadge, statusX, panelY + 9, COL_TEXT_MUTED);
            }
        }

        // 4. Render top header & second-strip pills
        for (PillRect pill : pills) {
            if (pill.y() < bodyY) {
                renderPill(poseStack, pill, mouseX, mouseY);
            }
        }

        // 5. Tracked Manager Tab (usable even while index is still loading)
        if (activeTab == ScreenTab.TRACKED) {
            renderTrackedTabHeaderStrip(poseStack);
            renderTrackedTab(poseStack, mouseX, mouseY);
            for (PillRect pill : pills) {
                if (pill.y() >= bodyY) {
                    renderPill(poseStack, pill, mouseX, mouseY);
                }
            }
            renderPendingTooltip(poseStack);
            return;
        }

        // 6. Search Tab: check loading / error state
        VaultIndexManager mgr = VaultIndexManager.getInstance();
        if (mgr.getState() != VaultIndexManager.State.READY || currentIndex == null) {
            renderStatusOverlay(poseStack, mgr);
            renderPendingTooltip(poseStack);
            return;
        }

        // 7. Render 3 Columns
        renderItemsColumn(poseStack, mouseX, mouseY, partialTick);
        renderThemesColumn(poseStack, mouseX, mouseY);
        renderRoomsColumn(poseStack, mouseX, mouseY);

        // 8. Render body interactive pills ON TOP of column panels
        for (PillRect pill : pills) {
            if (pill.y() >= bodyY) {
                renderPill(poseStack, pill, mouseX, mouseY);
            }
        }

        // 9. Render pending tooltips on top (outside all scissors)
        renderPendingTooltip(poseStack);
    }

    private void renderStatusOverlay(PoseStack poseStack, VaultIndexManager mgr) {
        int cx = panelX + panelW / 2;
        int cy = bodyY + bodyH / 2;
        int boxW = Math.min(panelW - 40, 320);
        int boxH = 68;
        drawFramedBox(poseStack, cx - boxW / 2, cy - boxH / 2, boxW, boxH, COL_PANEL, COL_BORDER_BRIGHT);
        String title = mgr.getState() == VaultIndexManager.State.ERROR
                ? I18n.get("vrf.status.error_title")
                : I18n.get("vrf.status.loading_title");
        int titleCol = mgr.getState() == VaultIndexManager.State.ERROR ? 0xFFFF6B6B : COL_GOLD;
        drawCenteredString(poseStack, this.font, title, cx, cy - 18, titleCol);
        String msg = VaultNameHelper.truncate(this.font, mgr.getStatusMessage(), boxW - 20);
        drawCenteredString(poseStack, this.font, msg, cx, cy + 2, COL_TEXT_SECONDARY);
        if (mgr.getState() == VaultIndexManager.State.ERROR) {
            drawCenteredString(poseStack, this.font, I18n.get("vrf.status.error_hint"), cx, cy + 17, COL_TEXT_MUTED);
        }
    }

    private void renderItemsColumn(PoseStack poseStack, int mouseX, int mouseY, float partialTick) {
        drawFramedBox(poseStack, col1X, bodyY, col1W, bodyH, COL_PANEL, COL_BORDER);

        // Search input box frame
        int sx = col1X + 5;
        int sy = bodyY + 6;
        int sw = col1W - 10;
        int borderCol = (searchBox != null && searchBox.isFocused()) ? COL_GOLD : COL_BORDER_BRIGHT;
        drawFramedBox(poseStack, sx, sy, sw, 18, 0xFF0E1118, borderCol);
        if (searchBox != null) {
            searchBox.render(poseStack, mouseX, mouseY, partialTick);
            if (searchBox.getValue().isEmpty() && !searchBox.isFocused()) {
                String ph = VaultNameHelper.truncate(this.font, I18n.get("vrf.search.placeholder"), sw - 12);
                drawString(poseStack, this.font, ph, sx + 4, sy + 5, COL_TEXT_MUTED);
            }
        }

        // Result count on right of quick filter strip
        String cntText = filteredItems.size() + "";
        drawString(poseStack, this.font, cntText,
                col1X + col1W - 6 - this.font.width(cntText), bodyY + 31, COL_TEXT_MUTED);

        fill(poseStack, col1X + 1, itemListY - 1, col1X + col1W - 1, itemListY, COL_BORDER);

        if (filteredItems.isEmpty()) {
            String empty = I18n.get("vrf.empty.items");
            drawCenteredString(poseStack, this.font, VaultNameHelper.truncate(this.font, empty, col1W - 12),
                    col1X + col1W / 2, itemListY + 20, COL_TEXT_MUTED);
            String activeFilters = describeActiveItemFilters();
            if (!activeFilters.isEmpty()) {
                String hint = I18n.get("vrf.empty.filter_hint", activeFilters);
                drawCenteredString(poseStack, this.font, VaultNameHelper.truncate(this.font, hint, col1W - 10),
                        col1X + col1W / 2, itemListY + 34, COL_AMBER);
            }
            return;
        }

        int contentH = filteredItems.size() * ITEM_ROW_H;
        itemScroll = clampScroll(itemScroll, contentH, itemListH);
        int scrollBarW = contentH > itemListH ? 5 : 0;
        int rowW = col1W - 8 - scrollBarW;

        enableScissor(col1X + 1, itemListY, col1W - 2, itemListH);
        try {
            int firstIdx = Math.max(0, (int) (itemScroll / ITEM_ROW_H));
            int lastIdx = Math.min(filteredItems.size() - 1, (int) ((itemScroll + itemListH) / ITEM_ROW_H) + 1);
            for (int i = firstIdx; i <= lastIdx; i++) {
                IndexedItemSummary item = filteredItems.get(i);
                int ry = itemListY + i * ITEM_ROW_H - (int) itemScroll + 2;
                int rx = col1X + 4;
                boolean selected = item.itemId().equals(selectedItemId);
                boolean hovered = mouseX >= rx && mouseX < rx + rowW
                        && mouseY >= Math.max(itemListY, ry) && mouseY < Math.min(itemListY + itemListH, ry + ITEM_ROW_H - 2);

                int bg = selected ? COL_CARD_SELECTED : (hovered ? COL_CARD_HOVER : COL_CARD);
                fill(poseStack, rx, ry, rx + rowW, ry + ITEM_ROW_H - 2, bg);
                if (selected) {
                    fill(poseStack, rx, ry, rx + 2, ry + ITEM_ROW_H - 2, COL_GOLD);
                }

                ItemStack stack = VaultNameHelper.getItemStack(item.itemId());
                if (!stack.isEmpty()) {
                    this.itemRenderer.renderGuiItem(stack, rx + 4, ry + 2);
                } else {
                    fill(poseStack, rx + 6, ry + 4, rx + 18, ry + 16, 0xFF3A4256);
                }

                boolean isTrackedRow = VaultTrackerManager.getInstance().isTracked(item.itemId());
                String badge = I18n.get("vrf.badge.themes_short", item.themeCount());
                int bw = this.font.width(badge);
                String rawName = (isTrackedRow ? "★ " : "") + VaultNameHelper.getItemDisplayName(item.itemId());
                String name = VaultNameHelper.truncate(this.font, rawName, rowW - 28 - bw);
                drawString(poseStack, this.font, name, rx + 23, ry + 6,
                        isTrackedRow ? COL_GOLD : (selected ? COL_TEXT_PRIMARY : 0xFFDCE1EC));
                drawString(poseStack, this.font, badge, rx + rowW - bw - 4, ry + 6, COL_TEXT_MUTED);

                if (hovered) {
                    scheduleItemRowTooltip(item, stack, mouseX, mouseY);
                }
            }
        } finally {
            disableScissor();
        }

        if (scrollBarW > 0) {
            drawScrollbar(poseStack, col1X + col1W - 5, itemListY + 2, 3, itemListH - 4, itemScroll, contentH, itemListH);
        }
    }

    private void renderThemesColumn(PoseStack poseStack, int mouseX, int mouseY) {
        drawFramedBox(poseStack, col2X, bodyY, col2W, bodyH, COL_PANEL, COL_BORDER);

        // Top selected-item summary banner
        fill(poseStack, col2X + 1, bodyY + 1, col2X + col2W - 1, bodyY + 38, COL_HEADER);
        fill(poseStack, col2X + 1, bodyY + 38, col2X + col2W - 1, bodyY + 39, COL_BORDER);

        if (selectedItemId != null) {
            ItemStack stack = VaultNameHelper.getItemStack(selectedItemId);
            if (!stack.isEmpty()) {
                this.itemRenderer.renderGuiItem(stack, col2X + 7, bodyY + 11);
            }
            int trackBtnReserve = 54;
            String dispName = VaultNameHelper.truncate(this.font,
                    VaultNameHelper.getItemDisplayName(selectedItemId), Math.max(40, col2W - 34 - trackBtnReserve));
            drawString(poseStack, this.font, dispName, col2X + 27, bodyY + 7, COL_GOLD);

            String sub = I18n.get("vrf.summary.item_stats", filteredThemes.size(), countDistinctRooms(filteredThemes));
            if (hiddenTraceCount > 0) {
                sub += " " + I18n.get("vrf.summary.hidden_trace", hiddenTraceCount);
            }
            drawString(poseStack, this.font, VaultNameHelper.truncate(this.font, sub, Math.max(40, col2W - 34 - trackBtnReserve)),
                    col2X + 27, bodyY + 20, COL_TEXT_SECONDARY);
        } else {
            drawString(poseStack, this.font, I18n.get("vrf.empty.select_item"), col2X + 8, bodyY + 15, COL_TEXT_MUTED);
        }

        fill(poseStack, col2X + 1, themeListY - 1, col2X + col2W - 1, themeListY, COL_BORDER);

        if (filteredThemes.isEmpty()) {
            String empty = I18n.get("vrf.empty.themes");
            drawCenteredString(poseStack, this.font, VaultNameHelper.truncate(this.font, empty, col2W - 14),
                    col2X + col2W / 2, themeListY + 26, COL_TEXT_MUTED);
            return;
        }

        int contentH = filteredThemes.size() * THEME_ROW_H + 4;
        themeScroll = clampScroll(themeScroll, contentH, themeListH);
        int scrollBarW = contentH > themeListH ? 5 : 0;
        int cardW = col2W - 8 - scrollBarW;

        enableScissor(col2X + 1, themeListY, col2W - 2, themeListH);
        try {
            int firstIdx = Math.max(0, (int) (themeScroll / THEME_ROW_H));
            int lastIdx = Math.min(filteredThemes.size() - 1, (int) ((themeScroll + themeListH) / THEME_ROW_H) + 1);
            for (int i = firstIdx; i <= lastIdx; i++) {
                ThemeItemReport report = filteredThemes.get(i);
                int cy = themeListY + 3 + i * THEME_ROW_H - (int) themeScroll;
                int cx = col2X + 4;
                int cardH = THEME_ROW_H - 4;
                boolean selected = report.theme().id().equals(selectedThemeId);
                boolean hovered = mouseX >= cx && mouseX < cx + cardW
                        && mouseY >= Math.max(themeListY, cy) && mouseY < Math.min(themeListY + themeListH, cy + cardH);

                int bg = selected ? COL_CARD_SELECTED : (hovered ? COL_CARD_HOVER : COL_CARD);
                fill(poseStack, cx, cy, cx + cardW, cy + cardH, bg);
                int border = selected ? COL_GOLD : COL_BORDER;
                drawOutline(poseStack, cx, cy, cardW, cardH, border);

                // Official Vault theme color accent stripe on left
                int themeCol = VaultNameHelper.ensureVisibleThemeColor(report.theme().color());
                boolean isCurrentVaultTheme = autoLevelContext.source() == LevelSource.VAULT
                        && !autoLevelContext.activeThemeId().isEmpty()
                        && report.theme().id().equals(autoLevelContext.activeThemeId());
                fill(poseStack, cx + 1, cy + 1, cx + 4, cy + cardH - 1, isCurrentVaultTheme ? COL_GREEN : themeCol);

                // Line 1: Theme Display Name + optional [当前] badge + Type Tag
                String typeTag = VaultNameHelper.getThemeTypeLabel(report.theme().themeType());
                int typeW = this.font.width(typeTag) + 6;
                int rightTagX = cx + cardW - typeW - 4;
                int typeCol = VaultNameHelper.getThemeTypeColor(report.theme().themeType());
                fill(poseStack, rightTagX, cy + 4, cx + cardW - 4, cy + 14, (typeCol & 0x00FFFFFF) | 0x38000000);
                drawString(poseStack, this.font, typeTag, rightTagX + 3, cy + 5, typeCol);

                if (isCurrentVaultTheme) {
                    String curLbl = I18n.get("vrf.badge.current_vault");
                    int curW = this.font.width(curLbl) + 6;
                    rightTagX -= (curW + 3);
                    fill(poseStack, rightTagX, cy + 4, rightTagX + curW, cy + 14, (COL_GREEN & 0x00FFFFFF) | 0x3A000000);
                    drawString(poseStack, this.font, curLbl, rightTagX + 3, cy + 5, COL_GREEN);
                }

                String themeName = VaultNameHelper.truncate(this.font,
                        VaultNameHelper.getThemeDisplayName(report.theme()), Math.max(24, rightTagX - (cx + 8) - 4));
                drawString(poseStack, this.font, themeName, cx + 8, cy + 5,
                        isCurrentVaultTheme ? COL_GREEN : COL_TEXT_PRIMARY);

                // Line 2: Hit rate & Expected/slot
                double hitProb = report.slotHitProbFor(sourceFilter.kinds);
                double expSlot = report.expectedPerSlotFor(sourceFilter.kinds);
                int matchRooms = report.roomsFor(sourceFilter.kinds).size();

                String metricLeft = I18n.get("vrf.theme.hit_rate", VaultNameHelper.formatPercent(hitProb));
                String metricRight = I18n.get("vrf.theme.exp_and_rooms",
                        VaultNameHelper.formatExpected(expSlot), matchRooms);
                drawString(poseStack, this.font, metricLeft, cx + 8, cy + 17,
                        hitProb >= 0.20 ? COL_GREEN : (hitProb >= 0.05 ? COL_AMBER : COL_TEXT_SECONDARY));
                int mrw = this.font.width(metricRight);
                if (cx + 8 + this.font.width(metricLeft) + 4 < cx + cardW - mrw - 4) {
                    drawString(poseStack, this.font, metricRight, cx + cardW - mrw - 4, cy + 17, COL_TEXT_SECONDARY);
                }

                // Line 3: Crisp visual probability progress bar
                int barX = cx + 8;
                int barY = cy + cardH - 7;
                int barW = cardW - 13;
                fill(poseStack, barX, barY, barX + barW, barY + 3, COL_BAR_BG);
                int fillW = Math.max(hitProb > 0 ? 2 : 0, (int) Math.round(barW * Math.min(1.0, hitProb)));
                int barCol = hitProb >= 0.25 ? COL_GREEN : (hitProb >= 0.08 ? COL_AMBER : themeCol);
                fill(poseStack, barX, barY, barX + fillW, barY + 3, barCol);

                if (hovered) {
                    scheduleThemeTooltip(report, hitProb, expSlot, matchRooms, mouseX, mouseY);
                }
            }
        } finally {
            disableScissor();
        }

        if (scrollBarW > 0) {
            drawScrollbar(poseStack, col2X + col2W - 5, themeListY + 2, 3, themeListH - 4, themeScroll, contentH, themeListH);
        }
    }

    private void renderRoomsColumn(PoseStack poseStack, int mouseX, int mouseY) {
        drawFramedBox(poseStack, col3X, bodyY, col3W, bodyH, COL_PANEL, COL_BORDER);

        // Header showing selected theme
        fill(poseStack, col3X + 1, bodyY + 1, col3X + col3W - 1, bodyY + 25, COL_HEADER);
        fill(poseStack, col3X + 1, bodyY + 25, col3X + col3W - 1, bodyY + 26, COL_BORDER);

        ThemeItemReport themeReport = getSelectedThemeReport();
        if (themeReport != null) {
            int tCol = VaultNameHelper.ensureVisibleThemeColor(themeReport.theme().color());
            fill(poseStack, col3X + 6, bodyY + 8, col3X + 10, bodyY + 18, tCol);
            String hdr = I18n.get("vrf.rooms.header",
                    VaultNameHelper.getThemeShortName(themeReport.theme()), filteredRooms.size());
            drawString(poseStack, this.font, VaultNameHelper.truncate(this.font, hdr, col3W - 20),
                    col3X + 14, bodyY + 9, COL_TEXT_PRIMARY);
        } else {
            drawString(poseStack, this.font, I18n.get("vrf.rooms.header_empty"), col3X + 8, bodyY + 9, COL_TEXT_MUTED);
        }

        // Scrollable room cards
        if (filteredRooms.isEmpty()) {
            drawCenteredString(poseStack, this.font, I18n.get("vrf.empty.rooms"),
                    col3X + col3W / 2, roomListY + 24, COL_TEXT_MUTED);
        } else {
            int contentH = filteredRooms.size() * ROOM_ROW_H + 4;
            roomScroll = clampScroll(roomScroll, contentH, roomListH);
            int scrollBarW = contentH > roomListH ? 5 : 0;
            int cardW = col3W - 8 - scrollBarW;

            enableScissor(col3X + 1, roomListY, col3W - 2, roomListH);
            try {
                int firstIdx = Math.max(0, (int) (roomScroll / ROOM_ROW_H));
                int lastIdx = Math.min(filteredRooms.size() - 1, (int) ((roomScroll + roomListH) / ROOM_ROW_H) + 1);
                for (int i = firstIdx; i <= lastIdx; i++) {
                    RoomItemMatch room = filteredRooms.get(i);
                    int cy = roomListY + 3 + i * ROOM_ROW_H - (int) roomScroll;
                    int cx = col3X + 4;
                    int cardH = ROOM_ROW_H - 4;
                    boolean selected = room.templateId().equals(selectedRoomTemplateId);
                    boolean hovered = mouseX >= cx && mouseX < cx + cardW
                            && mouseY >= Math.max(roomListY, cy) && mouseY < Math.min(roomListY + roomListH, cy + cardH);

                    int bg = selected ? COL_CARD_SELECTED : (hovered ? COL_CARD_HOVER : COL_CARD);
                    fill(poseStack, cx, cy, cx + cardW, cy + cardH, bg);
                    drawOutline(poseStack, cx, cy, cardW, cardH, selected ? COL_CYAN : COL_BORDER);

                    // Line 1: [Category Pill] Room Display Name ... Weight %
                    String catLbl = VaultNameHelper.getCategoryLabel(room.category());
                    int catCol = VaultNameHelper.getCategoryColor(room.category());
                    int catW = this.font.width(catLbl) + 6;
                    fill(poseStack, cx + 5, cy + 4, cx + 5 + catW, cy + 14, (catCol & 0x00FFFFFF) | 0x3A000000);
                    drawString(poseStack, this.font, catLbl, cx + 8, cy + 5, catCol);

                    String weightStr = I18n.get("vrf.room.weight", VaultNameHelper.formatPercent(room.roomWeight()));
                    int ww = this.font.width(weightStr);
                    drawString(poseStack, this.font, weightStr, cx + cardW - ww - 5, cy + 5, COL_TEXT_SECONDARY);

                    String rName = VaultNameHelper.getRoomDisplayName(room.templateId(), room.templateName());
                    if (room.minLevelRequired() > 0) {
                        rName += " [Lv." + room.minLevelRequired() + "+]";
                    }
                    int nameX = cx + 9 + catW;
                    int maxNameW = Math.max(20, (cx + cardW - ww - 9) - nameX);
                    drawString(poseStack, this.font, VaultNameHelper.truncate(this.font, rName, maxNameW),
                            nameX, cy + 5, COL_TEXT_PRIMARY);

                    // Line 2: Clear yield breakdown (direct raw * retention, jigsaw, chest, or block drop)
                    String detail = buildRoomSummaryLine(room);
                    drawString(poseStack, this.font, VaultNameHelper.truncate(this.font, detail, cardW - 12),
                            cx + 6, cy + 18, COL_TEXT_SECONDARY);

                    // Line 3: Compact source badges & short code
                    int bx = cx + 6;
                    int by = cy + 29;
                    for (SourceKind sk : room.sources()) {
                        if (!sourceFilter.kinds.contains(sk)) continue;
                        String sl = VaultNameHelper.getSourceLabel(sk);
                        int sc = VaultNameHelper.getSourceColor(sk);
                        int sw = this.font.width(sl) + 4;
                        if (bx + sw > cx + cardW - 40) break;
                        fill(poseStack, bx, by - 1, bx + sw, by + 9, (sc & 0x00FFFFFF) | 0x2E000000);
                        drawString(poseStack, this.font, sl, bx + 2, by, sc);
                        bx += sw + 3;
                    }
                    String rightMeta = (room.minY() >= 0 && room.maxY() >= 0)
                            ? I18n.get("vrf.room.y_short", room.minY(), room.maxY())
                            : "";
                    if (!rightMeta.isEmpty()) {
                        int cw = this.font.width(rightMeta);
                        if (bx + 6 < cx + cardW - cw - 4) {
                            drawString(poseStack, this.font, rightMeta, cx + cardW - cw - 5, by, COL_TEXT_MUTED);
                        }
                    }

                    if (hovered) {
                        scheduleRoomTooltip(room, mouseX, mouseY);
                    }
                }
            } finally {
                disableScissor();
            }

            if (scrollBarW > 0) {
                drawScrollbar(poseStack, col3X + col3W - 5, roomListY + 2, 3, roomListH - 4, roomScroll, contentH, roomListH);
            }
        }

        // Bottom Interactive Room Preview Minimap + Rules Panel
        renderRoomPreviewPanel(poseStack);
    }

    private void renderRoomPreviewPanel(PoseStack poseStack) {
        fill(poseStack, col3X + 1, previewY - 2, col3X + col3W - 1, previewY - 1, COL_BORDER_BRIGHT);
        fill(poseStack, col3X + 1, previewY, col3X + col3W - 1, bodyY + bodyH - 1, 0xFF141822);

        RoomItemMatch room = getSelectedRoomMatch();
        StructureLayout layout = previewWidget.getCurrentLayout();
        if (room == null || layout == null) {
            drawCenteredString(poseStack, this.font, I18n.get("vrf.preview.none"),
                    col3X + col3W / 2, previewY + previewH / 2 - 4, COL_TEXT_MUTED);
            return;
        }

        int mapSize = Math.min(previewH - 12, Math.max(68, col3W / 2 - 12));
        int mapX = col3X + 8;
        int mapY = previewY + (previewH - mapSize) / 2;
        drawOutline(poseStack, mapX - 1, mapY - 1, mapSize + 2, mapSize + 2, COL_BORDER_BRIGHT);
        previewWidget.render(poseStack, mapX, mapY, mapSize);

        // Info panel to the right of minimap
        int infoX = mapX + mapSize + 8;
        int infoW = Math.max(40, (col3X + col3W - 6) - infoX);
        int iy = previewY + 25;

        String dimStr = I18n.get("vrf.preview.size", layout.sizeX(), layout.sizeY(), layout.sizeZ());
        drawString(poseStack, this.font, VaultNameHelper.truncate(this.font, dimStr, infoW), infoX, iy, COL_TEXT_SECONDARY);
        iy += 11;

        int hits = layout.hitPositions().size();
        String hitStr = hits > 0
                ? I18n.get("vrf.preview.hits", hits)
                : I18n.get("vrf.preview.hits_indirect");
        drawString(poseStack, this.font, VaultNameHelper.truncate(this.font, hitStr, infoW),
                infoX, iy, hits > 0 ? 0xFFFF66D9 : COL_TEXT_MUTED);
        iy += 11;

        if (layout.minHitY() >= 0 && layout.maxHitY() >= 0) {
            String yStr = I18n.get("vrf.preview.y_range", layout.minHitY(), layout.maxHitY());
            drawString(poseStack, this.font, VaultNameHelper.truncate(this.font, yStr, infoW), infoX, iy, COL_CYAN);
            iy += 11;
        }

        // Show up to 2 concise localized rule notes explaining retention / placeholder / loot source
        int maxBottom = bodyY + bodyH - 10;
        for (String rawNote : room.ruleNotes()) {
            if (iy > maxBottom) break;
            String note = VaultNameHelper.formatRuleNote(rawNote);
            if (note.isEmpty()) continue;
            drawString(poseStack, this.font, VaultNameHelper.truncate(this.font, "• " + note, infoW),
                    infoX, iy, COL_TEXT_MUTED);
            iy += 10;
        }
    }

    private String buildRoomSummaryLine(RoomItemMatch room) {
        List<String> parts = new ArrayList<>();
        if (sourceFilter.kinds.contains(SourceKind.ROOM_BLOCK) && room.directExpectedCount() > 0) {
            String raw = VaultNameHelper.formatExpected(room.directRawCount());
            String ret = VaultNameHelper.formatPercent(room.directRetentionRate());
            String exp = VaultNameHelper.formatExpected(room.directExpectedCount());
            if (room.directRetentionRate() >= 0.999) {
                parts.add(I18n.get("vrf.room.direct_full", exp));
            } else {
                parts.add(I18n.get("vrf.room.direct_partial", exp, raw, ret));
            }
        }
        if (sourceFilter.kinds.contains(SourceKind.JIGSAW_DECOR) && room.jigsawExpectedCount() > 0) {
            parts.add(I18n.get("vrf.room.jigsaw_exp", VaultNameHelper.formatExpected(room.jigsawExpectedCount())));
        }
        if (sourceFilter.kinds.contains(SourceKind.CHEST_LOOT) && room.chestExpectedCount() > 0) {
            parts.add(I18n.get("vrf.room.chest_exp", VaultNameHelper.formatExpected(room.chestExpectedCount())));
        }
        if (sourceFilter.kinds.contains(SourceKind.BLOCK_DROP) && room.dropExpectedCount() > 0) {
            String via = room.viaDropBlocks().isEmpty() ? ""
                    : VaultNameHelper.getItemDisplayName(room.viaDropBlocks().iterator().next());
            parts.add(I18n.get("vrf.room.drop_exp", via, VaultNameHelper.formatExpected(room.dropExpectedCount())));
        }
        return String.join(" · ", parts);
    }

    private void renderTab(PoseStack poseStack, PillRect p, int mouseX, int mouseY) {
        boolean hovered = p.hit(mouseX, mouseY);
        int x1 = p.x();
        int y1 = p.y();
        int x2 = x1 + p.w();
        int y2 = y1 + p.h();
        if (p.active()) {
            // Connected active tab seamlessly merges with the filter/control strip below
            fill(poseStack, x1, y1, x2, y2, COL_FILTER_BAR);
            fill(poseStack, x1, y1, x2, y1 + 2, p.accentColor());
            fill(poseStack, x1, y1 + 2, x1 + 1, y2, COL_BORDER_BRIGHT);
            fill(poseStack, x2 - 1, y1 + 2, x2, y2, COL_BORDER_BRIGHT);
        } else {
            int bg = hovered ? COL_CARD_HOVER : 0xFF141822;
            fill(poseStack, x1, y1 + 2, x2, y2 - 1, bg);
            drawOutline(poseStack, x1, y1 + 2, p.w(), p.h() - 3, hovered ? COL_BORDER_BRIGHT : COL_BORDER);
        }
        int txtCol = p.active() ? COL_GOLD : (hovered ? COL_TEXT_PRIMARY : COL_TEXT_SECONDARY);
        int tx = x1 + (p.w() - this.font.width(p.label())) / 2;
        int ty = y1 + (p.h() - 7) / 2;
        drawString(poseStack, this.font, p.label(), tx, ty, txtCol);

        if (hovered && p.tooltip() != null && !p.tooltip().isEmpty()) {
            pendingTooltip = List.of(new TextComponent(p.tooltip()));
            tooltipX = mouseX;
            tooltipY = mouseY;
        }
    }

    private void renderTrackedTabHeaderStrip(PoseStack poseStack) {
        int trackedCnt = VaultTrackerManager.getInstance().getTrackedCount();
        int maxW = Math.max(40, trackedStripControlsLeftX - (panelX + 12));
        String leftText;
        int leftColor = COL_TEXT_SECONDARY;
        if (autoLevelContext.source() == LevelSource.VAULT) {
            String themeName = resolveThemeDisplayName(autoLevelContext.activeThemeId());
            leftText = I18n.get("vrf.tracked.strip.in_vault",
                    trackedCnt, VaultTrackerManager.MAX_TRACKED, themeName, autoLevelContext.level());
            leftColor = COL_GREEN;
        } else if (autoLevelContext.source() == LevelSource.PLAYER) {
            leftText = I18n.get("vrf.tracked.strip.outside_player",
                    trackedCnt, VaultTrackerManager.MAX_TRACKED, autoLevelContext.level());
        } else {
            leftText = I18n.get("vrf.tracked.strip.outside",
                    trackedCnt, VaultTrackerManager.MAX_TRACKED);
        }
        drawString(poseStack, this.font, VaultNameHelper.truncate(this.font, leftText, maxW),
                panelX + 8, panelY + 33, leftColor);
    }

    private void renderTrackedTab(PoseStack poseStack, int mouseX, int mouseY) {
        trackedCardButtons.clear();
        int listX = panelX + 6;
        int listY = bodyY;
        int listW = panelW - 12;
        int listH = bodyH;
        drawFramedBox(poseStack, listX, listY, listW, listH, COL_PANEL, COL_BORDER);

        VaultTrackerManager tm = VaultTrackerManager.getInstance();
        List<String> tracked = tm.getTrackedItems();
        if (tracked.isEmpty()) {
            int cx = listX + listW / 2;
            int cy = listY + listH / 2;
            int maxLineW = Math.max(80, listW - 32);
            drawCenteredString(poseStack, this.font, I18n.get("vrf.tracked.empty.title"), cx, cy - 36, COL_GOLD);
            drawCenteredString(poseStack, this.font,
                    VaultNameHelper.truncate(this.font, I18n.get("vrf.tracked.empty.desc1"), maxLineW),
                    cx, cy - 18, COL_TEXT_PRIMARY);
            drawCenteredString(poseStack, this.font,
                    VaultNameHelper.truncate(this.font, I18n.get("vrf.tracked.empty.desc2"), maxLineW),
                    cx, cy - 4, COL_TEXT_SECONDARY);
            drawCenteredString(poseStack, this.font,
                    VaultNameHelper.truncate(this.font, I18n.get("vrf.tracked.empty.desc3"), maxLineW),
                    cx, cy + 10, COL_TEXT_MUTED);
            return;
        }

        Map<String, ItemRadarStatus> radarMap = new HashMap<>();
        VaultRoomRadar radar = VaultRoomRadar.getInstance();
        if (radar.isActive()) {
            for (ItemRadarStatus st : radar.getLatestStatuses()) {
                radarMap.put(st.itemId(), st);
            }
        }

        int contentH = tracked.size() * TRACKED_ROW_H + 8;
        trackerScroll = clampScroll(trackerScroll, contentH, listH);
        int scrollBarW = contentH > listH ? 5 : 0;
        int cardW = listW - 12 - scrollBarW;

        enableScissor(listX + 1, listY + 1, listW - 2, listH - 2);
        try {
            for (int i = 0; i < tracked.size(); i++) {
                final String itemId = tracked.get(i);
                final int index = i;
                int cx = listX + 6;
                int cy = listY + 5 + i * TRACKED_ROW_H - (int) trackerScroll;
                int cardH = TRACKED_ROW_H - 6;
                if (cy + cardH < listY || cy > listY + listH) continue;

                boolean cardHovered = mouseX >= cx && mouseX < cx + cardW
                        && mouseY >= Math.max(listY + 1, cy) && mouseY < Math.min(listY + listH - 1, cy + cardH);

                // Query current level themes & active vault status
                List<ThemeItemReport> allThemes = currentIndex != null
                        ? currentIndex.getThemesForItem(itemId)
                        : Collections.emptyList();
                ThemeItemReport activeVaultThemeReport = null;
                if (autoLevelContext.source() == LevelSource.VAULT && !autoLevelContext.activeThemeId().isEmpty()) {
                    for (ThemeItemReport r : allThemes) {
                        if (r.theme().id().equals(autoLevelContext.activeThemeId())) {
                            activeVaultThemeReport = r;
                            break;
                        }
                    }
                }
                ItemRadarStatus radarStatus = radarMap.get(itemId);

                // Determine status pill & left accent color
                int accentCol = COL_GOLD;
                String statusBadge = "";
                int statusColor = COL_TEXT_MUTED;
                if (radarStatus != null && radarStatus.currentRoomDirectCount() > 0) {
                    accentCol = COL_GREEN;
                    statusBadge = I18n.get("vrf.hud.badge.here", radarStatus.currentRoomDirectCount());
                    statusColor = COL_GREEN;
                } else if (radarStatus != null && radarStatus.currentRoomChestCount() > 0) {
                    accentCol = COL_GOLD;
                    statusBadge = I18n.get("vrf.hud.badge.chests", radarStatus.currentRoomChestCount());
                    statusColor = COL_GOLD;
                } else if (radarStatus != null && radarStatus.adjacentDirectCount() > 0) {
                    accentCol = COL_CYAN;
                    statusBadge = I18n.get("vrf.hud.badge.nearby", radarStatus.adjacentDirectCount());
                    statusColor = COL_CYAN;
                } else if (autoLevelContext.source() == LevelSource.VAULT && currentIndex != null) {
                    if (activeVaultThemeReport != null && activeVaultThemeReport.allSourcesSlotHitProb() >= 0.01) {
                        accentCol = COL_GREEN;
                        statusBadge = I18n.get("vrf.tracked.status.in_vault_ok",
                                VaultNameHelper.formatPercent(activeVaultThemeReport.allSourcesSlotHitProb()));
                        statusColor = COL_GREEN;
                    } else if (activeVaultThemeReport != null) {
                        accentCol = COL_AMBER;
                        statusBadge = I18n.get("vrf.tracked.status.in_vault_rare");
                        statusColor = COL_AMBER;
                    } else {
                        accentCol = COL_TEXT_MUTED;
                        statusBadge = I18n.get("vrf.tracked.status.in_vault_none");
                        statusColor = COL_TEXT_MUTED;
                    }
                }

                int bg = cardHovered ? COL_CARD_HOVER : COL_CARD;
                fill(poseStack, cx, cy, cx + cardW, cy + cardH, bg);
                drawOutline(poseStack, cx, cy, cardW, cardH, cardHovered ? COL_BORDER_BRIGHT : COL_BORDER);
                fill(poseStack, cx + 1, cy + 1, cx + 4, cy + cardH - 1, accentCol);

                // Priority number + Item icon slot
                int slotX = cx + 10;
                int slotY = cy + 15;
                drawFramedBox(poseStack, slotX, slotY, 26, 26, 0xFF121620, COL_BORDER_BRIGHT);
                ItemStack stack = VaultNameHelper.getItemStack(itemId);
                if (!stack.isEmpty()) {
                    this.itemRenderer.renderGuiItem(stack, slotX + 5, slotY + 5);
                }
                String rankLbl = "#" + (i + 1);
                drawString(poseStack, this.font, rankLbl, cx + 10, cy + 5, COL_TEXT_MUTED);

                // Right-aligned action buttons: [↑] [↓] [查看详情] [移除]
                int btnY = cy + (cardH - 17) / 2;
                int bx = cx + cardW - 6;

                String rmLbl = I18n.get("vrf.tracked.btn.remove");
                int rmW = this.font.width(rmLbl) + 10;
                bx -= rmW;
                PillRect rmBtn = new PillRect(bx, btnY, rmW, 17, rmLbl, false, COL_RED,
                        I18n.get("vrf.tooltip.untrack_item"), () -> {
                    tm.untrack(itemId);
                    VaultRoomRadar.getInstance().invalidateBlockCaches();
                    if (trackedOnly) {
                        rebuildItemList();
                    } else {
                        rebuildPills();
                    }
                });
                trackedCardButtons.add(rmBtn);
                bx -= 4;

                String detailLbl = I18n.get("vrf.tracked.btn.details");
                int detailW = this.font.width(detailLbl) + 10;
                bx -= detailW;
                PillRect detailBtn = new PillRect(bx, btnY, detailW, 17, detailLbl, true, COL_CYAN,
                        I18n.get("vrf.tooltip.tracked_details"), () -> jumpToItemInSearch(itemId));
                trackedCardButtons.add(detailBtn);
                bx -= 4;

                if (tracked.size() > 1) {
                    int arrowW = 15;
                    bx -= arrowW;
                    boolean canDown = index < tracked.size() - 1;
                    PillRect downBtn = new PillRect(bx, btnY, arrowW, 17, "↓", false,
                            canDown ? COL_GOLD : COL_TEXT_MUTED,
                            canDown ? I18n.get("vrf.tooltip.tracked_down") : null,
                            () -> {
                                if (tm.moveTracked(itemId, 1)) rebuildPills();
                            });
                    if (canDown) trackedCardButtons.add(downBtn);
                    renderPill(poseStack, downBtn, canDown ? mouseX : -999, canDown ? mouseY : -999);
                    bx -= 2;

                    bx -= arrowW;
                    boolean canUp = index > 0;
                    PillRect upBtn = new PillRect(bx, btnY, arrowW, 17, "↑", false,
                            canUp ? COL_GOLD : COL_TEXT_MUTED,
                            canUp ? I18n.get("vrf.tooltip.tracked_up") : null,
                            () -> {
                                if (tm.moveTracked(itemId, -1)) rebuildPills();
                            });
                    if (canUp) trackedCardButtons.add(upBtn);
                    renderPill(poseStack, upBtn, canUp ? mouseX : -999, canUp ? mouseY : -999);
                    bx -= 4;
                }

                renderPill(poseStack, detailBtn, mouseX, mouseY);
                renderPill(poseStack, rmBtn, mouseX, mouseY);

                // Middle 3-line item details
                int textX = cx + 44;
                int textMaxW = Math.max(40, bx - 6 - textX);

                // Line 1: Name + Mod + optional live/Vault status badge
                int badgeReserve = 0;
                if (!statusBadge.isEmpty()) {
                    int bw = this.font.width(statusBadge) + 8;
                    if (bw < textMaxW - 50) {
                        badgeReserve = bw + 6;
                        int badgeX = bx - 6 - bw;
                        fill(poseStack, badgeX, cy + 5, badgeX + bw, cy + 15, (statusColor & 0x00FFFFFF) | 0x33000000);
                        drawString(poseStack, this.font, statusBadge, badgeX + 4, cy + 6, statusColor);
                    }
                }
                String dispName = VaultNameHelper.getItemDisplayName(itemId);
                String modName = VaultNameHelper.getModDisplayName(itemId);
                int nameAvailW = Math.max(24, textMaxW - badgeReserve);
                String nameShown = VaultNameHelper.truncate(this.font, dispName, nameAvailW);
                drawString(poseStack, this.font, nameShown, textX, cy + 6, COL_TEXT_PRIMARY);
                int modX = textX + this.font.width(nameShown) + 6;
                int modAvailW = (textX + nameAvailW) - modX;
                if (modAvailW >= 24) {
                    drawString(poseStack, this.font, VaultNameHelper.truncate(this.font, modName, modAvailW),
                            modX, cy + 6, COL_TEXT_MUTED);
                }

                // Line 2: Best Vault themes at current level
                String line2;
                int line2Col = COL_TEXT_SECONDARY;
                if (currentIndex == null) {
                    line2 = I18n.get("vrf.tracked.loading_themes");
                    line2Col = COL_TEXT_MUTED;
                } else if (allThemes.isEmpty()) {
                    line2 = I18n.get("vrf.tracked.no_themes_at_level", vaultLevel);
                    line2Col = COL_AMBER;
                } else {
                    List<ThemeItemReport> sorted = new ArrayList<>(allThemes);
                    sorted.sort((a, b) -> Double.compare(b.allSourcesExpectedPerSlot(), a.allSourcesExpectedPerSlot()));
                    StringBuilder sb = new StringBuilder();
                    int limit = Math.min(3, sorted.size());
                    for (int t = 0; t < limit; t++) {
                        if (t > 0) sb.append(" · ");
                        ThemeItemReport tr = sorted.get(t);
                        sb.append(VaultNameHelper.getThemeDisplayName(tr.theme()))
                                .append(" ")
                                .append(VaultNameHelper.formatPercent(tr.allSourcesSlotHitProb()));
                    }
                    line2 = I18n.get("vrf.tracked.best_themes", vaultLevel, sb.toString());
                }
                drawString(poseStack, this.font, VaultNameHelper.truncate(this.font, line2, textMaxW),
                        textX, cy + 21, line2Col);

                // Line 3: Source badges + concrete radar-watched blocks/chests
                int l3x = textX;
                int l3y = cy + 37;
                EnumSet<SourceKind> itemSources = collectItemSources(allThemes);
                for (SourceKind sk : itemSources) {
                    String sl = VaultNameHelper.getSourceLabel(sk);
                    int sc = VaultNameHelper.getSourceColor(sk);
                    int sw = this.font.width(sl) + 4;
                    if (l3x + sw > textX + textMaxW - 50) break;
                    fill(poseStack, l3x, l3y - 1, l3x + sw, l3y + 9, (sc & 0x00FFFFFF) | 0x2E000000);
                    drawString(poseStack, this.font, sl, l3x + 2, l3y, sc);
                    l3x += sw + 3;
                }
                String watchSummary = buildRadarWatchSummary(itemId);
                if (!watchSummary.isEmpty()) {
                    int remW = (textX + textMaxW) - l3x - 2;
                    if (remW >= 36) {
                        drawString(poseStack, this.font, VaultNameHelper.truncate(this.font, watchSummary, remW),
                                l3x + 2, l3y, COL_TEXT_MUTED);
                    }
                }

                boolean hoveredAnyBtn = rmBtn.hit(mouseX, mouseY) || detailBtn.hit(mouseX, mouseY)
                        || (tracked.size() > 1 && mouseX >= bx && mouseX < cx + cardW - 6
                        && mouseY >= btnY && mouseY < btnY + 17);
                if (cardHovered && !hoveredAnyBtn) {
                    scheduleTrackedItemTooltip(itemId, allThemes, mouseX, mouseY);
                }
            }
        } finally {
            disableScissor();
        }

        if (scrollBarW > 0) {
            drawScrollbar(poseStack, listX + listW - 5, listY + 2, 3, listH - 4, trackerScroll, contentH, listH);
        }
    }

    private EnumSet<SourceKind> collectItemSources(List<ThemeItemReport> themes) {
        EnumSet<SourceKind> out = EnumSet.noneOf(SourceKind.class);
        for (ThemeItemReport tr : themes) {
            for (RoomItemMatch rm : tr.rooms()) {
                out.addAll(rm.sources());
            }
            if (out.size() == SourceKind.values().length) break;
        }
        return out;
    }

    private String buildRadarWatchSummary(String itemId) {
        List<String> directNames = collectRegisteredBlockNames(VaultTrackerManager.resolveDirectAndDropBlockIds(itemId));
        List<String> chestNames = collectRegisteredBlockNames(VaultTrackerManager.resolveChestBlockIds(itemId));
        List<String> parts = new ArrayList<>(2);
        if (!directNames.isEmpty()) {
            parts.add(I18n.get("vrf.tracked.watch_blocks", formatShortNameList(directNames, 3)));
        }
        if (!chestNames.isEmpty()) {
            parts.add(I18n.get("vrf.tracked.watch_chests", formatShortNameList(chestNames, 3)));
        }
        return String.join(" | ", parts);
    }

    private static List<String> collectRegisteredBlockNames(Set<String> blockIds) {
        if (blockIds == null || blockIds.isEmpty()) return Collections.emptyList();
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (String id : blockIds) {
            ResourceLocation rl = ResourceLocation.tryParse(id);
            if (rl == null) continue;
            Block b = ForgeRegistries.BLOCKS.getValue(rl);
            if (b != null && b != Blocks.AIR) {
                names.add(VaultNameHelper.getItemDisplayName(id));
            }
        }
        return new ArrayList<>(names);
    }

    private static String formatShortNameList(List<String> names, int maxShown) {
        if (names.size() <= maxShown) {
            return String.join("、", names);
        }
        return String.join("、", names.subList(0, maxShown))
                + I18n.get("vrf.tracked.watch_more", names.size());
    }

    private String resolveThemeDisplayName(String themeId) {
        if (themeId == null || themeId.isEmpty()) {
            return I18n.get("vrf.tracked.unknown_vault");
        }
        VaultGenRepository repo = VaultIndexManager.getInstance().getRepository();
        if (repo != null) {
            VaultGenRepository.ThemeDefinition td = repo.getThemes().get(themeId);
            if (td != null) {
                return VaultNameHelper.getThemeDisplayName(td.meta());
            }
        }
        String key = "vrf.theme." + VaultNameHelper.stripNamespace(themeId);
        return I18n.exists(key) ? I18n.get(key) : VaultNameHelper.stripNamespace(themeId);
    }

    private void scheduleTrackedItemTooltip(String itemId, List<ThemeItemReport> themes, int mx, int my) {
        List<Component> lines = new ArrayList<>();
        lines.add(new TextComponent(VaultNameHelper.getItemDisplayName(itemId)).withStyle(ChatFormatting.GOLD));
        lines.add(new TranslatableComponent("vrf.tooltip.item_mod", VaultNameHelper.getModDisplayName(itemId))
                .withStyle(ChatFormatting.BLUE));
        if (!themes.isEmpty()) {
            double bestHit = themes.stream().mapToDouble(ThemeItemReport::allSourcesSlotHitProb).max().orElse(0.0);
            Set<String> rooms = new HashSet<>();
            for (ThemeItemReport t : themes) {
                for (RoomItemMatch r : t.rooms()) rooms.add(r.templateId());
            }
            lines.add(new TranslatableComponent("vrf.tooltip.item_summary",
                    themes.size(), rooms.size(), VaultNameHelper.formatPercent(bestHit))
                    .withStyle(ChatFormatting.GRAY));
        }
        List<String> directNames = collectRegisteredBlockNames(VaultTrackerManager.resolveDirectAndDropBlockIds(itemId));
        if (!directNames.isEmpty()) {
            lines.add(new TranslatableComponent("vrf.tracked.watch_blocks", String.join("、", directNames))
                    .withStyle(ChatFormatting.GREEN));
        }
        List<String> chestNames = collectRegisteredBlockNames(VaultTrackerManager.resolveChestBlockIds(itemId));
        if (!chestNames.isEmpty()) {
            lines.add(new TranslatableComponent("vrf.tracked.watch_chests", String.join("、", chestNames))
                    .withStyle(ChatFormatting.YELLOW));
        }
        lines.add(new TextComponent(itemId).withStyle(ChatFormatting.DARK_GRAY));
        pendingTooltip = lines;
        tooltipX = mx;
        tooltipY = my;
    }

    private void renderPill(PoseStack poseStack, PillRect p, int mouseX, int mouseY) {
        boolean hovered = p.hit(mouseX, mouseY);
        int bg;
        int border;
        int txtCol;
        if (p.active()) {
            bg = (p.accentColor() & 0x00FFFFFF) | 0x33000000;
            border = p.accentColor();
            txtCol = COL_TEXT_PRIMARY;
        } else if (hovered) {
            bg = COL_CARD_HOVER;
            border = COL_BORDER_BRIGHT;
            txtCol = COL_TEXT_PRIMARY;
        } else {
            bg = COL_CARD;
            border = COL_BORDER;
            txtCol = COL_TEXT_SECONDARY;
        }
        fill(poseStack, p.x(), p.y(), p.x() + p.w(), p.y() + p.h(), bg);
        drawOutline(poseStack, p.x(), p.y(), p.w(), p.h(), border);
        int tx = p.x() + (p.w() - this.font.width(p.label())) / 2;
        int ty = p.y() + (p.h() - 8) / 2;
        drawString(poseStack, this.font, p.label(), tx, ty, txtCol);

        if (hovered && p.tooltip() != null && !p.tooltip().isEmpty()) {
            pendingTooltip = List.of(new TextComponent(p.tooltip()));
            tooltipX = mouseX;
            tooltipY = mouseY;
        }
    }

    private void scheduleItemRowTooltip(IndexedItemSummary item, ItemStack stack, int mx, int my) {
        List<Component> lines = new ArrayList<>();
        lines.add(new TextComponent(VaultNameHelper.getItemDisplayName(item.itemId())).withStyle(ChatFormatting.WHITE));
        lines.add(new TranslatableComponent("vrf.tooltip.item_mod", VaultNameHelper.getModDisplayName(item.itemId()))
                .withStyle(ChatFormatting.BLUE));
        lines.add(new TranslatableComponent("vrf.tooltip.item_summary",
                item.themeCount(), item.distinctRoomCount(), VaultNameHelper.formatPercent(item.bestThemeSlotHitProb()))
                .withStyle(ChatFormatting.GRAY));
        lines.add(new TextComponent(item.itemId()).withStyle(ChatFormatting.DARK_GRAY));
        pendingTooltip = lines;
        tooltipX = mx;
        tooltipY = my;
    }

    private void scheduleThemeTooltip(ThemeItemReport report, double hitProb, double expSlot, int matchRooms, int mx, int my) {
        List<Component> lines = new ArrayList<>();
        String cnName = VaultNameHelper.getThemeDisplayName(report.theme());
        lines.add(new TextComponent(cnName).withStyle(ChatFormatting.GOLD));
        if (!cnName.equalsIgnoreCase(report.theme().name())) {
            lines.add(new TranslatableComponent("vrf.tooltip.theme_en_name", report.theme().name())
                    .withStyle(ChatFormatting.GRAY));
        }
        lines.add(new TranslatableComponent("vrf.tooltip.theme_stats",
                VaultNameHelper.formatPercent(hitProb),
                VaultNameHelper.formatExpected(expSlot)).withStyle(ChatFormatting.GREEN));
        lines.add(new TranslatableComponent("vrf.tooltip.theme_rooms_count",
                matchRooms, report.totalPoolEntries()).withStyle(ChatFormatting.GRAY));
        if (report.theme().series() != null && !report.theme().series().isEmpty()) {
            lines.add(new TranslatableComponent("vrf.tooltip.theme_series",
                    VaultNameHelper.getSeriesDisplayName(report.theme().series()))
                    .withStyle(ChatFormatting.AQUA));
        }
        String perkText = VaultNameHelper.getSeriesPerkDisplay(report.theme().series(), report.theme().perk());
        if (!perkText.isEmpty()) {
            lines.add(new TranslatableComponent("vrf.tooltip.theme_perk", perkText).withStyle(ChatFormatting.YELLOW));
        }
        pendingTooltip = lines;
        tooltipX = mx;
        tooltipY = my;
    }

    private void scheduleRoomTooltip(RoomItemMatch room, int mx, int my) {
        List<Component> lines = new ArrayList<>();
        lines.add(new TextComponent(VaultNameHelper.getRoomDisplayName(room.templateId(), room.templateName()))
                .withStyle(ChatFormatting.AQUA));
        lines.add(new TranslatableComponent("vrf.tooltip.room_weight",
                VaultNameHelper.formatPercent(room.roomWeight()),
                VaultNameHelper.formatPercent(room.presentProbFor(sourceFilter.kinds)))
                .withStyle(ChatFormatting.WHITE));
        if (room.directExpectedCount() > 0) {
            lines.add(new TranslatableComponent("vrf.tooltip.room_direct",
                    VaultNameHelper.formatExpected(room.directRawCount()),
                    VaultNameHelper.formatPercent(room.directRetentionRate()),
                    VaultNameHelper.formatExpected(room.directExpectedCount()))
                    .withStyle(ChatFormatting.GREEN));
        }
        if (room.jigsawExpectedCount() > 0) {
            lines.add(new TranslatableComponent("vrf.tooltip.room_jigsaw",
                    VaultNameHelper.formatExpected(room.jigsawExpectedCount()))
                    .withStyle(ChatFormatting.LIGHT_PURPLE));
        }
        if (room.chestExpectedCount() > 0) {
            lines.add(new TranslatableComponent("vrf.tooltip.room_chest",
                    VaultNameHelper.formatExpected(room.chestExpectedCount()))
                    .withStyle(ChatFormatting.GOLD));
        }
        if (room.dropExpectedCount() > 0) {
            lines.add(new TranslatableComponent("vrf.tooltip.room_drop",
                    VaultNameHelper.formatExpected(room.dropExpectedCount()))
                    .withStyle(ChatFormatting.AQUA));
        }
        if (room.minY() >= 0 && room.maxY() >= 0) {
            lines.add(new TranslatableComponent("vrf.preview.y_range", room.minY(), room.maxY())
                    .withStyle(ChatFormatting.GRAY));
        }
        for (String rawNote : room.ruleNotes()) {
            String note = VaultNameHelper.formatRuleNote(rawNote);
            if (!note.isEmpty()) {
                lines.add(new TextComponent("• " + note).withStyle(ChatFormatting.GRAY));
            }
        }
        lines.add(new TranslatableComponent("vrf.tooltip.room_code",
                VaultNameHelper.getRoomShortCode(room.templateId())).withStyle(ChatFormatting.DARK_GRAY));
        pendingTooltip = lines;
        tooltipX = mx;
        tooltipY = my;
    }

    private void renderPendingTooltip(PoseStack poseStack) {
        if (!pendingItemTooltip.isEmpty()) {
            renderTooltip(poseStack, pendingItemTooltip, tooltipX, tooltipY);
        } else if (pendingTooltip != null && !pendingTooltip.isEmpty()) {
            renderComponentTooltip(poseStack, pendingTooltip, tooltipX, tooltipY);
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != 0) return super.mouseClicked(mouseX, mouseY, button);

        // 0. Check top-level Tabs first (always clickable)
        for (PillRect tab : new ArrayList<>(tabPills)) {
            if (tab.hit(mouseX, mouseY)) {
                tab.action().run();
                return true;
            }
        }

        boolean bodyReady = activeTab == ScreenTab.TRACKED
                || (VaultIndexManager.getInstance().getState() == VaultIndexManager.State.READY && currentIndex != null);

        // 1. Check pills (header/strip + active body pills)
        for (PillRect p : new ArrayList<>(pills)) {
            if (!bodyReady && p.y() >= bodyY) continue;
            if (p.hit(mouseX, mouseY)) {
                p.action().run();
                return true;
            }
        }

        // 1b. Tracked Manager Tab card action buttons (clipped to body bounds)
        if (activeTab == ScreenTab.TRACKED) {
            if (mouseY >= bodyY + 1 && mouseY < bodyY + bodyH - 1) {
                for (PillRect p : new ArrayList<>(trackedCardButtons)) {
                    if (p.hit(mouseX, mouseY)) {
                        p.action().run();
                        return true;
                    }
                }
            }
            return super.mouseClicked(mouseX, mouseY, button);
        }

        if (!bodyReady) return super.mouseClicked(mouseX, mouseY, button);

        // 2. Check search box click (clamp into EditBox bounds so clicking frame margins always focuses)
        int sx = col1X + 5;
        int sy = bodyY + 6;
        int sw = col1W - 10;
        if (mouseX >= sx && mouseX < sx + sw && mouseY >= sy && mouseY < sy + 18) {
            if (searchBox != null) {
                double cx = Math.max(searchBox.x + 1, Math.min(searchBox.x + searchBox.getWidth() - 1, mouseX));
                double cy = Math.max(searchBox.y + 1, Math.min(searchBox.y + searchBox.getHeight() - 1, mouseY));
                setFocused(searchBox);
                searchBox.mouseClicked(cx, cy, button);
                searchBox.setFocus(true);
                return true;
            }
        } else if (searchBox != null) {
            searchBox.setFocus(false);
        }

        // 3. Check Item list click
        if (mouseX >= col1X && mouseX < col1X + col1W && mouseY >= itemListY && mouseY < itemListY + itemListH) {
            int idx = (int) ((mouseY - itemListY + itemScroll - 2) / ITEM_ROW_H);
            if (idx >= 0 && idx < filteredItems.size()) {
                String clickedId = filteredItems.get(idx).itemId();
                if (!clickedId.equals(selectedItemId)) {
                    selectedItemId = clickedId;
                    persistedItemId = clickedId;
                    themeScroll = 0;
                    roomScroll = 0;
                    rebuildThemeList();
                }
                return true;
            }
        }

        // 4. Check Theme list click
        if (mouseX >= col2X && mouseX < col2X + col2W && mouseY >= themeListY && mouseY < themeListY + themeListH) {
            int idx = (int) ((mouseY - themeListY + themeScroll - 3) / THEME_ROW_H);
            if (idx >= 0 && idx < filteredThemes.size()) {
                String clickedTheme = filteredThemes.get(idx).theme().id();
                if (!clickedTheme.equals(selectedThemeId)) {
                    selectedThemeId = clickedTheme;
                    roomScroll = 0;
                    rebuildRoomList();
                }
                return true;
            }
        }

        // 5. Check Room list click
        if (mouseX >= col3X && mouseX < col3X + col3W && mouseY >= roomListY && mouseY < roomListY + roomListH) {
            int idx = (int) ((mouseY - roomListY + roomScroll - 3) / ROOM_ROW_H);
            if (idx >= 0 && idx < filteredRooms.size()) {
                String clickedRoom = filteredRooms.get(idx).templateId();
                if (!clickedRoom.equals(selectedRoomTemplateId)) {
                    selectedRoomTemplateId = clickedRoom;
                    refreshRoomPreview();
                    rebuildPills();
                }
                return true;
            }
        }

        // 6. Click on minimap toggles Top-Down / Side Cross-Section
        if (mouseX >= col3X + 4 && mouseX < col3X + col3W - 4 && mouseY >= previewY && mouseY < previewY + previewH) {
            if (previewWidget.getCurrentLayout() != null) {
                previewWidget.toggleViewMode();
                rebuildPills();
                return true;
            }
        }

        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        double step = -delta * 26.0;
        if (activeTab == ScreenTab.TRACKED) {
            if (mouseX >= panelX + 6 && mouseX < panelX + panelW - 6
                    && mouseY >= bodyY && mouseY < bodyY + bodyH) {
                int contentH = VaultTrackerManager.getInstance().getTrackedCount() * TRACKED_ROW_H + 8;
                trackerScroll = clampScroll(trackerScroll + step, contentH, bodyH);
                return true;
            }
            return super.mouseScrolled(mouseX, mouseY, delta);
        }
        if (mouseX >= col1X && mouseX < col1X + col1W && mouseY >= itemListY && mouseY < itemListY + itemListH) {
            itemScroll = clampScroll(itemScroll + step, filteredItems.size() * ITEM_ROW_H, itemListH);
            return true;
        }
        if (mouseX >= col2X && mouseX < col2X + col2W && mouseY >= themeListY && mouseY < themeListY + themeListH) {
            themeScroll = clampScroll(themeScroll + step, filteredThemes.size() * THEME_ROW_H + 4, themeListH);
            return true;
        }
        if (mouseX >= col3X && mouseX < col3X + col3W && mouseY >= roomListY && mouseY < roomListY + roomListH) {
            roomScroll = clampScroll(roomScroll + step, filteredRooms.size() * ROOM_ROW_H + 4, roomListH);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // Ctrl+F switches to Search tab & focuses search bar
        if (keyCode == GLFW.GLFW_KEY_F && Screen.hasControlDown() && searchBox != null) {
            if (activeTab != ScreenTab.SEARCH) {
                switchTab(ScreenTab.SEARCH);
            }
            setFocused(searchBox);
            searchBox.setFocus(true);
            searchBox.setHighlightPos(0);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (activeTab == ScreenTab.SEARCH
                && (keyCode == GLFW.GLFW_KEY_DOWN || keyCode == GLFW.GLFW_KEY_UP)
                && !filteredItems.isEmpty()) {
            int curIdx = -1;
            for (int i = 0; i < filteredItems.size(); i++) {
                if (filteredItems.get(i).itemId().equals(selectedItemId)) {
                    curIdx = i;
                    break;
                }
            }
            int nextIdx = keyCode == GLFW.GLFW_KEY_DOWN
                    ? Math.min(filteredItems.size() - 1, curIdx + 1)
                    : Math.max(0, curIdx - 1);
            if (nextIdx >= 0 && nextIdx < filteredItems.size()) {
                selectedItemId = filteredItems.get(nextIdx).itemId();
                persistedItemId = selectedItemId;
                int rowTop = nextIdx * ITEM_ROW_H;
                if (rowTop < itemScroll) itemScroll = rowTop;
                else if (rowTop + ITEM_ROW_H > itemScroll + itemListH) itemScroll = rowTop + ITEM_ROW_H - itemListH;
                themeScroll = 0;
                roomScroll = 0;
                rebuildThemeList();
            }
            return true;
        }
        if (activeTab == ScreenTab.SEARCH && searchBox != null && searchBox.isFocused()) {
            if (searchBox.keyPressed(keyCode, scanCode, modifiers)) {
                return true;
            }
            // Prevent inventory key (E) from closing screen while typing
            if (this.minecraft != null && this.minecraft.options.keyInventory.matches(keyCode, scanCode)) {
                return true;
            }
        } else if (ClientSetup.KEY_OPEN_FINDER.matches(keyCode, scanCode)) {
            onClose();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        if (activeTab == ScreenTab.SEARCH && searchBox != null && searchBox.isFocused()) {
            return searchBox.charTyped(codePoint, modifiers);
        }
        return super.charTyped(codePoint, modifiers);
    }

    @Override
    public void onClose() {
        previewWidget.dispose();
        if (this.minecraft != null) {
            this.minecraft.setScreen(parentScreen);
        }
    }

    @Override
    public void removed() {
        super.removed();
        previewWidget.dispose();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // --- Helpers ---

    private static boolean hasAnySource(Set<SourceKind> itemSources, Set<SourceKind> allowed) {
        for (SourceKind k : allowed) {
            if (itemSources.contains(k)) return true;
        }
        return false;
    }

    private static Set<String> collectPlayerInventoryItemIds() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return Collections.emptySet();
        Set<String> ids = new HashSet<>();
        Inventory inv = mc.player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty()) {
                ResourceLocation rl = ForgeRegistries.ITEMS.getKey(st.getItem());
                if (rl != null) ids.add(rl.toString());
            }
        }
        return ids;
    }

    private static int computeSearchScore(String itemId, String query) {
        if (query.startsWith("@")) {
            String modQ = query.substring(1);
            if (modQ.isEmpty()) return 50;
            String ns = VaultNameHelper.getNamespace(itemId).toLowerCase(Locale.ROOT);
            int nsScore = ns.equals(modQ) ? 95 : (ns.startsWith(modQ) ? 75 : (ns.contains(modQ) ? 50 : 0));
            int modPyScore = PinyinMatcher.matchScore(VaultNameHelper.getModDisplayName(itemId), modQ);
            return Math.max(nsScore, modPyScore);
        }
        String disp = VaultNameHelper.getItemDisplayName(itemId);
        int pyScore = PinyinMatcher.matchScore(disp, query);
        String lowerId = itemId.toLowerCase(Locale.ROOT);
        String path = VaultNameHelper.stripNamespace(lowerId);
        int idScore = 0;
        if (path.equals(query) || lowerId.equals(query)) idScore = 95;
        else if (path.startsWith(query)) idScore = 70;
        else if (lowerId.contains(query) || lowerId.replace('_', ' ').contains(query)) idScore = 35;
        return Math.max(pyScore, idScore);
    }

    private int countDistinctRooms(List<ThemeItemReport> themes) {
        Set<String> set = new HashSet<>();
        for (ThemeItemReport t : themes) {
            for (RoomItemMatch r : t.roomsFor(sourceFilter.kinds)) {
                set.add(r.templateId());
            }
        }
        return set.size();
    }

    private static double clampScroll(double val, int contentH, int viewH) {
        int max = Math.max(0, contentH - viewH);
        return Math.max(0.0, Math.min(max, val));
    }

    private static void drawFramedBox(PoseStack ps, int x, int y, int w, int h, int bg, int border) {
        fill(ps, x, y, x + w, y + h, bg);
        drawOutline(ps, x, y, w, h, border);
    }

    private static void drawOutline(PoseStack ps, int x, int y, int w, int h, int color) {
        fill(ps, x, y, x + w, y + 1, color);
        fill(ps, x, y + h - 1, x + w, y + h, color);
        fill(ps, x, y + 1, x + 1, y + h - 1, color);
        fill(ps, x + w - 1, y + 1, x + w, y + h - 1, color);
    }

    private static void drawScrollbar(PoseStack ps, int x, int y, int w, int h, double scroll, int contentH, int viewH) {
        fill(ps, x, y, x + w, y + h, 0xFF0E1017);
        int maxScroll = Math.max(1, contentH - viewH);
        int thumbH = Math.max(16, (int) Math.round(h * ((double) viewH / contentH)));
        int thumbY = y + (int) Math.round((h - thumbH) * (scroll / maxScroll));
        fill(ps, x, thumbY, x + w, thumbY + thumbH, 0xFF495470);
    }

    private static void enableScissor(int guiX, int guiY, int guiW, int guiH) {
        Window win = Minecraft.getInstance().getWindow();
        double scale = win.getGuiScale();
        int sx = (int) Math.floor(guiX * scale);
        int sy = (int) Math.floor(win.getHeight() - (guiY + guiH) * scale);
        int sw = Math.max(0, (int) Math.ceil(guiW * scale));
        int sh = Math.max(0, (int) Math.ceil(guiH * scale));
        RenderSystem.enableScissor(sx, sy, sw, sh);
    }

    private static void disableScissor() {
        RenderSystem.disableScissor();
    }
}
