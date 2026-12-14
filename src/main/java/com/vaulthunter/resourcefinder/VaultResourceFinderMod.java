package com.vaulthunter.resourcefinder;

import com.vaulthunter.resourcefinder.client.ClientSetup;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.NetworkConstants;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Vault Resource Finder (宝库资源查询助手) — client-side only Forge 1.18.2 mod for Vault Hunters 3.
 */
@Mod(VaultResourceFinderMod.MOD_ID)
public final class VaultResourceFinderMod {

    public static final String MOD_ID = "vaultresourcefinder";
    public static final Logger LOGGER = LogManager.getLogger(MOD_ID);

    public VaultResourceFinderMod() {
        // Pure client-side mod: ignore version check when connecting to multiplayer servers.
        ModLoadingContext.get().registerExtensionPoint(
                IExtensionPoint.DisplayTest.class,
                () -> new IExtensionPoint.DisplayTest(
                        () -> NetworkConstants.IGNORESERVERONLY,
                        (remoteVersion, isFromServer) -> true
                )
        );

        DistExecutor.safeRunWhenOn(Dist.CLIENT, () -> ClientSetup::init);
    }
}
