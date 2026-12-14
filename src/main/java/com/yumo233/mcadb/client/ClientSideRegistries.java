package com.yumo233.mcadb.client;

import net.minecraft.client.Minecraft;
import net.minecraft.core.RegistryAccess;

/**
 * 客户端侧的注册表访问器。
 *
 * <p>单独一个类，只被 {@code DiscoveryFunctions} 在
 * {@code FMLEnvironment.dist.isClient()} 分支里引用 —— 这样专用服务器永远不会
 * 加载 {@code net.minecraft.client.Minecraft}（几个平台模组都吃过这个
 * {@code NoClassDefFoundError}）。
 *
 * <p><b>不碰</b> {@code Minecraft.getSingleplayerServer()}：标题界面上它是
 * {@code null}，v1 正是在这上面 NPE 过。
 */
public final class ClientSideRegistries {

    private ClientSideRegistries() {
    }

    /** 当前客户端世界的注册表快照；标题界面（没有 level）返回 {@code null}。 */
    public static RegistryAccess currentAccess() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.level == null) {
            return null;
        }
        return minecraft.level.registryAccess();
    }
}