package com.maidmod.selftalk;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModLoadingContext;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.maidmod.selftalk.client.SelfTalkClientConfig;
import com.maidmod.selftalk.network.SelfTalkPackets;

/**
 * 女仆 AI 自言自语（重写版）入口。
 */
@Mod(MaidSelfTalkMod.MODID)
public class MaidSelfTalkMod {

    public static final String MODID = "maid_self_talk";
    public static final Logger LOGGER = LoggerFactory.getLogger(MaidSelfTalkMod.class);

    public MaidSelfTalkMod(IEventBus modEventBus) {
        // COMMON 配置（服务端权威）
        ModLoadingContext.get().getActiveContainer().registerConfig(ModConfig.Type.COMMON, Config.SPEC);
        // 玩家独立设置附件
        SelfTalkAttachments.ATTACHMENT_TYPES.register(modEventBus);
        // 网络包
        modEventBus.addListener(SelfTalkPackets::register);
        // 服务端状态机
        NeoForge.EVENT_BUS.register(SelfTalkHandler.class);

        if (FMLEnvironment.dist.isClient()) {
            // 本地显示开关：独立的 CLIENT 配置
            ModLoadingContext.get().getActiveContainer()
                    .registerConfig(ModConfig.Type.CLIENT, SelfTalkClientConfig.SPEC);
        }
    }
}
