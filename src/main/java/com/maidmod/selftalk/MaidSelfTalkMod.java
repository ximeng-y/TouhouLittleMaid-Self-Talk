package com.maidmod.selftalk;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.loading.FMLEnvironment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.maidmod.selftalk.client.SelfTalkClientConfig;
import com.maidmod.selftalk.network.SelfTalkPackets;

/**
 * 女仆 AI 自言自语与互相对话（重写版）入口。
 */
@Mod(MaidSelfTalkMod.MODID)
public class MaidSelfTalkMod {

    public static final String MODID = "maid_self_talk";
    public static final Logger LOGGER = LoggerFactory.getLogger(MaidSelfTalkMod.class);

    public MaidSelfTalkMod() {
        // Forge 1.20.1 FMLModContainer 只支持无参构造器
        // COMMON 配置（服务端权威）
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, Config.SPEC);
        // 网络包（SimpleChannel 注册无需事件时机，构造期直接注册，与 TLM NetworkHandler 同构）
        SelfTalkPackets.register();
        // 服务端状态机
        MinecraftForge.EVENT_BUS.register(SelfTalkHandler.class);

        if (FMLEnvironment.dist.isClient()) {
            // 本地显示开关：独立的 CLIENT 配置
            ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, SelfTalkClientConfig.SPEC);
        }
    }
}
