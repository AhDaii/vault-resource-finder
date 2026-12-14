package com.vaulthunter.resourcefinder.data;

import com.vaulthunter.resourcefinder.data.VaultGenModels.StructureLayout;
import com.vaulthunter.resourcefinder.data.VaultGenModels.TemplateMeta;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Thread-safe manager handling background loading of Vault Hunters gen configs,
 * coalesced cancellable per-level index building & caching, and on-demand room minimap layouts.
 */
public final class VaultIndexManager {

    public enum State {
        IDLE,
        LOADING,
        READY,
        ERROR
    }

    private static final VaultIndexManager INSTANCE = new VaultIndexManager();

    public static VaultIndexManager getInstance() {
        return INSTANCE;
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "VaultResourceFinder-Indexer");
        t.setDaemon(true);
        return t;
    });

    private final Object buildLock = new Object();

    private volatile State state = State.IDLE;
    private volatile String statusMessage = "等待加载宝库配置...";
    private volatile String errorMessage = null;
    private volatile String lastLevelError = null;
    private volatile VaultGenRepository repository = null;
    private volatile int desiredLevel = -1;
    private volatile int buildingLevel = -1;
    private final AtomicBoolean levelWorkerScheduled = new AtomicBoolean(false);

    private final Map<Integer, VaultLevelIndex> levelIndexCache = Collections.synchronizedMap(
            new LinkedHashMap<>(6, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Integer, VaultLevelIndex> eldest) {
                    return size() > 4;
                }
            }
    );
    private final Map<String, StructureLayout> layoutCache = new ConcurrentHashMap<>();

    private Path configuredGenDir;
    private Path configuredCacheFile;

    private VaultIndexManager() {}

    public State getState() {
        return state;
    }

    public String getStatusMessage() {
        return statusMessage;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public String getLastLevelError() {
        return lastLevelError;
    }

    public VaultGenRepository getRepository() {
        return repository;
    }

    public void initializeAsync(Path genDir, Path cacheFile) {
        this.configuredGenDir = genDir;
        this.configuredCacheFile = cacheFile;
        if (state == State.LOADING || state == State.READY) return;
        startLoad(genDir, cacheFile, false);
    }

    public void reloadAsync() {
        if (configuredGenDir == null) return;
        startLoad(configuredGenDir, configuredCacheFile, true);
    }

    /** Package-private test helper to seed an already-loaded repository without duplicating RAM in unit tests. */
    synchronized void seedForTest(VaultGenRepository repo, int initialLevel, VaultLevelIndex initialIndex) {
        this.repository = repo;
        this.errorMessage = null;
        this.lastLevelError = null;
        this.desiredLevel = -1;
        this.buildingLevel = -1;
        synchronized (this.levelIndexCache) {
            this.levelIndexCache.clear();
            this.levelIndexCache.put(initialLevel, initialIndex);
        }
        this.state = State.READY;
    }

    private synchronized void startLoad(Path genDir, Path cacheFile, boolean clearDiskCache) {
        state = State.LOADING;
        errorMessage = null;
        lastLevelError = null;
        desiredLevel = -1;
        buildingLevel = -1;
        statusMessage = "正在初始化宝库配置索引...";
        synchronized (levelIndexCache) {
            levelIndexCache.clear();
        }
        layoutCache.clear();

        executor.submit(() -> {
            try {
                if (clearDiskCache && cacheFile != null) {
                    try {
                        Files.deleteIfExists(cacheFile);
                    } catch (IOException ignored) {
                    }
                }
                long t0 = System.currentTimeMillis();
                VaultGenRepository repo = new VaultGenRepository(genDir);
                repo.loadAll(cacheFile, msg -> this.statusMessage = msg);
                this.statusMessage = "正在整理宝库物品分布 (Lv.25)...";
                VaultLevelIndex lvl25;
                synchronized (buildLock) {
                    lvl25 = VaultLevelIndex.build(repo, 25);
                }
                this.repository = repo;
                synchronized (this.levelIndexCache) {
                    this.levelIndexCache.put(25, lvl25);
                }
                long dt = System.currentTimeMillis() - t0;
                this.statusMessage = "准备就绪，共收录 " + lvl25.getAllItems().size() + " 种可查物品 (" + dt + " ms)";
                this.state = State.READY;
            } catch (Throwable e) {
                System.err.println("[VaultResourceFinder] Failed loading Vault gen configs: " + e);
                e.printStackTrace(System.err);
                this.errorMessage = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                this.statusMessage = "加载失败: " + this.errorMessage;
                this.state = State.ERROR;
            }
        });
    }

    public int getBuildingLevel() {
        return buildingLevel;
    }

    /**
     * Returns the cached index for {@code vaultLevel} without scheduling any build.
     */
    public VaultLevelIndex getCachedLevel(int vaultLevel) {
        if (state != State.READY || this.repository == null) return null;
        int clamped = Math.max(0, Math.min(100, vaultLevel));
        synchronized (levelIndexCache) {
            return levelIndexCache.get(clamped);
        }
    }

    /**
     * Returns the exact cached index if available, otherwise falls back to Lv.25 or any cached level
     * so the UI and in-Vault radar remain immediately searchable while a new level builds.
     */
    public VaultLevelIndex getBestAvailableIndex(int preferredLevel) {
        if (state != State.READY || this.repository == null) return null;
        int clamped = Math.max(0, Math.min(100, preferredLevel));
        synchronized (levelIndexCache) {
            VaultLevelIndex exact = levelIndexCache.get(clamped);
            if (exact != null) return exact;
            VaultLevelIndex lvl25 = levelIndexCache.get(25);
            if (lvl25 != null) return lvl25;
            VaultLevelIndex best = null;
            int bestDiff = Integer.MAX_VALUE;
            for (Map.Entry<Integer, VaultLevelIndex> e : levelIndexCache.entrySet()) {
                int diff = Math.abs(e.getKey() - clamped);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    best = e.getValue();
                }
            }
            return best;
        }
    }

    /**
     * Returns the index for the given Vault level immediately if cached; otherwise coalesces a
     * cancellable background build for the latest requested level and returns null until ready.
     */
    public VaultLevelIndex getOrRequestLevelAsync(int vaultLevel) {
        VaultGenRepository repo = this.repository;
        if (state != State.READY || repo == null) return null;
        int clamped = Math.max(0, Math.min(100, vaultLevel));
        synchronized (levelIndexCache) {
            VaultLevelIndex cached = levelIndexCache.get(clamped);
            if (cached != null) return cached;
        }
        desiredLevel = clamped;
        scheduleLevelWorkerIfNeeded();
        return null;
    }

    private void scheduleLevelWorkerIfNeeded() {
        if (!levelWorkerScheduled.compareAndSet(false, true)) return;
        executor.submit(() -> {
            try {
                while (true) {
                    int target = desiredLevel;
                    if (target < 0 || state != State.READY) break;
                    VaultGenRepository curRepo = this.repository;
                    if (curRepo == null) break;

                    synchronized (levelIndexCache) {
                        if (levelIndexCache.containsKey(target)) {
                            if (desiredLevel == target) desiredLevel = -1;
                            continue;
                        }
                    }

                    buildingLevel = target;
                    lastLevelError = null;
                    try {
                        VaultLevelIndex built;
                        synchronized (buildLock) {
                            built = VaultLevelIndex.build(curRepo, target,
                                    () -> state != State.READY || (desiredLevel >= 0 && desiredLevel != target));
                        }
                        if (built != null) {
                            synchronized (levelIndexCache) {
                                levelIndexCache.put(target, built);
                            }
                            if (desiredLevel == target) {
                                desiredLevel = -1;
                            }
                        }
                    } catch (Throwable t) {
                        System.err.println("[VaultResourceFinder] Failed building Lv." + target + " index: " + t);
                        t.printStackTrace(System.err);
                        lastLevelError = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                        if (desiredLevel == target) {
                            desiredLevel = -1;
                        }
                        break;
                    } finally {
                        if (buildingLevel == target) {
                            buildingLevel = -1;
                        }
                    }
                }
            } finally {
                levelWorkerScheduled.set(false);
                // Handle any new request that arrived just as the worker was exiting
                int pending = desiredLevel;
                if (pending >= 0 && state == State.READY && getCachedLevel(pending) == null) {
                    scheduleLevelWorkerIfNeeded();
                }
            }
        });
    }

    /**
     * Returns the index for the given Vault level, computing synchronously if not yet cached.
     */
    public VaultLevelIndex getIndexForLevel(int vaultLevel) {
        VaultGenRepository repo = this.repository;
        if (state != State.READY || repo == null) return null;
        int clamped = Math.max(0, Math.min(100, vaultLevel));
        synchronized (levelIndexCache) {
            VaultLevelIndex cached = levelIndexCache.get(clamped);
            if (cached != null) return cached;
        }
        VaultLevelIndex built;
        synchronized (buildLock) {
            synchronized (levelIndexCache) {
                VaultLevelIndex cached = levelIndexCache.get(clamped);
                if (cached != null) return cached;
            }
            built = VaultLevelIndex.build(repo, clamped);
        }
        synchronized (levelIndexCache) {
            levelIndexCache.put(clamped, built);
        }
        return built;
    }

    /**
     * Loads a 2D top-down + cross-section layout for a specific room template highlighting target blocks.
     */
    public StructureLayout getRoomLayout(
            String templateId,
            Set<String> highlightBlocks,
            Set<String> highlightPlaceholders
    ) {
        VaultGenRepository repo = this.repository;
        if (repo == null || templateId == null) return null;
        TemplateMeta tm = repo.getTemplate(templateId);
        if (tm == null || tm.nbtPath() == null || !Files.exists(tm.nbtPath())) return null;

        String cacheKey = templateId + "|" + highlightBlocks + "|" + highlightPlaceholders;
        StructureLayout cached = layoutCache.get(cacheKey);
        if (cached != null) return cached;

        try {
            if (layoutCache.size() > 64) {
                layoutCache.clear();
            }
            StructureLayout layout = FastNbtReader.readStructureLayout(
                    tm.nbtPath(),
                    highlightBlocks == null ? Collections.emptySet() : highlightBlocks,
                    highlightPlaceholders == null ? Collections.emptySet() : highlightPlaceholders,
                    Collections.emptySet()
            );
            layoutCache.put(cacheKey, layout);
            return layout;
        } catch (IOException e) {
            return null;
        }
    }
}
