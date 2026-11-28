package com.dsh.cyberware;

import com.dsh.cyberware.client.CyberwareClient;
import com.dsh.cyberware.event.BerserkHandler;
import com.dsh.cyberware.event.CombatEffectsHandler;
import com.dsh.cyberware.event.RamKillHandler;
import com.dsh.cyberware.event.TimeDilationHandler;
import com.dsh.cyberware.config.CyberwareConfig;
import com.dsh.cyberware.core.ShieldSystem;
import com.dsh.cyberware.network.CyberwareNetwork;
import com.dsh.cyberware.registry.ModAttachments;
import com.dsh.cyberware.registry.ModBlockEntities;
import com.dsh.cyberware.registry.ModBlocks;
import com.dsh.cyberware.registry.ModComponents;
import com.dsh.cyberware.registry.ModCreativeTabs;
import com.dsh.cyberware.registry.ModItems;
import com.dsh.cyberware.registry.ModMenus;
import com.dsh.cyberware.registry.ModSounds;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Cyberware —— 赛博朋克风格义体植入系统。
 *
 * <p>目标平台：Minecraft 26.1.2 + NeoForge 26.1.2.109 + Java 25。
 */
@Mod(Cyberware.MODID)
public class Cyberware {

    public static final String MODID = "cyberware";
    public static final Logger LOGGER = LoggerFactory.getLogger("Cyberware");

    public Cyberware(IEventBus modEventBus, ModContainer modContainer) {
        // ---- 注册表 ----
        ModBlocks.BLOCKS.register(modEventBus);
        ModItems.ITEMS.register(modEventBus);
        ModBlockEntities.BLOCK_ENTITIES.register(modEventBus);
        ModMenus.MENUS.register(modEventBus);
        ModComponents.COMPONENTS.register(modEventBus);
        ModAttachments.ATTACHMENTS.register(modEventBus);
        ModCreativeTabs.TABS.register(modEventBus);
        // 音效（t38）：斯安威斯坦开启音效 —— 必须挂 mod 事件总线，挂错会静默不注册
        ModSounds.SOUNDS.register(modEventBus);

        // ---- 网络包 ----
        modEventBus.addListener(CyberwareNetwork::register);

        // 时间减缓 · 生物：位置回拉 —— 照常 tick、刻末把位移按倍率缩回
        NeoForge.EVENT_BUS.addListener(TimeDilationHandler::onEntityTick);
        // 时间减缓 · 投射物：跳 tick —— 时间真·不流逝（位置回拉对箭矢的碰撞/落点不成立）
        NeoForge.EVENT_BUS.addListener(TimeDilationHandler::onEntityTickPre);
        // 子弹时间：激活期间免疫弹射物伤害
        NeoForge.EVENT_BUS.addListener(TimeDilationHandler::onIncomingDamage);
        // 击杀延长：减速期间击杀敌人 → 持续时间往后推
        NeoForge.EVENT_BUS.addListener(TimeDilationHandler::onLivingDeath);
        // 狂暴：无敌 + 伤害翻倍 + 击杀延长 + 击杀治疗
        NeoForge.EVENT_BUS.addListener(BerserkHandler::onIncomingDamage);
        // 狂暴：攻击速度加快（每 tick 校核属性修饰符）
        NeoForge.EVENT_BUS.addListener(BerserkHandler::onEntityTick);
        NeoForge.EVENT_BUS.addListener(BerserkHandler::onLivingDeath);
        // 拉姆：击杀回 RAM（含「归谁」的归因规则，见 RamKillHandler）
        NeoForge.EVENT_BUS.addListener(RamKillHandler::onLivingDeath);
        // 护盾：死亡清零（附件不 copyOnDeath，这里再显式清一次，管住「不死图腾」与 HUD 残留）
        NeoForge.EVENT_BUS.addListener((LivingDeathEvent event) -> ShieldSystem.onDeath(event.getEntity()));
        // 护盾：每刻推进（脱战恢复 + 夹上限 + 初始化灌满）
        NeoForge.EVENT_BUS.addListener(ShieldSystem::onServerTick);
        // 破解武器故障 / 残影等临时效果：逐实体推进、投掷物拦截、停服清理、退出清理
        NeoForge.EVENT_BUS.addListener(CombatEffectsHandler::onEntityTick);
        NeoForge.EVENT_BUS.addListener(CombatEffectsHandler::onEntityJoinLevel);
        NeoForge.EVENT_BUS.addListener(CombatEffectsHandler::onServerStopped);
        NeoForge.EVENT_BUS.addListener(CombatEffectsHandler::onPlayerLoggedOut);
        // 安装表 / 护盾镜像：进服与重生各补推一次（另有 40 刻兜底，见 CyberwareNetwork）
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) {
                CyberwareNetwork.syncInstallation(player);
                ShieldSystem.sync(player);
            }
        });
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerRespawnEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) {
                CyberwareNetwork.syncInstallation(player);
                ShieldSystem.sync(player);
            }
        });
        NeoForge.EVENT_BUS.addListener(CyberwareNetwork::onLevelTickEnd);
        // 调试命令：/cyberware sandevistan —— 直接触发一次减速，方便验证
        NeoForge.EVENT_BUS.addListener(CyberwareCommands::register);

        // ---- 配置 ----
        modContainer.registerConfig(ModConfig.Type.COMMON, CyberwareConfig.SPEC);

        // ---- 客户端专属（专用服务器上绝不能碰客户端类）----
        // FIXME-1.21.1: 客户端入口由 client/ 子代理维护；这里假定其签名为 CyberwareClient.init(IEventBus)。
            // 若 client 侧最终改成 @Mod(dist = Dist.CLIENT) 独立主类，删掉这一行即可（两者择一，别都留）。
            if (FMLEnvironment.dist == Dist.CLIENT) {
            CyberwareClient.init(modEventBus);
        }

        LOGGER.info("[cyberware] 义体系统已初始化（MC 1.21.1 / NeoForge 21.1.267）");
    }
}
