package com.dsh.cyberware.event;

import com.dsh.cyberware.core.CombatEffects;
import com.dsh.cyberware.core.HackSystem;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

/**
 * 破解状态的生命周期与兜底（t24）。
 *
 * <p>本类只做四件事，注册方式见 {@link com.dsh.cyberware.Cyberware} 构造器（显式注册，不用注解扫描）：
 * <ol>
 *   <li>{@code EntityTickEvent.Post} → 每刻让 {@link CombatEffects#tick} 检查到期/实体消失
 *       （护甲减益、武器故障标记、系统重置的 NoAI 都靠它恢复）；</li>
 *   <li>{@code EntityJoinLevelEvent} → <b>武器故障</b>：来源实体处于故障状态的投掷物直接取消
 *       （不改 AI 状态，最干净）；</li>
 *   <li>{@code ServerStoppedEvent} → 还原所有临时状态（防「永久 noAi / 永久负护甲」进存档）+ 清上传；</li>
 *   <li>{@code PlayerLoggedOutEvent} → 清掉该玩家的上传。</li>
 * </ol>
 *
 * <p><b>1.21.1 迁移</b>：从 Fabric 的「每刻遍历维度实体 / ALLOW_LOAD 返回 false / SERVER_STOPPED 回调」
 * 回到 NeoForge 原生事件对象签名 —— 逐字等价，且逐实体事件比全维度迭代更省。
 */
public final class CombatEffectsHandler {

    private CombatEffectsHandler() {
    }

    /** 每刻：到期恢复（服务端）。 */
    public static void onEntityTick(EntityTickEvent.Post event) {
        Entity entity = event.getEntity();
        if (entity.level() == null || entity.level().isClientSide()) {
            return;
        }
        CombatEffects.tick(entity);
    }

    /** 武器故障：拦「来源实体正在故障」的投掷物（EntityJoinLevelEvent 可取消）。 */
    public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) {
            return;
        }
        if (!(event.getEntity() instanceof Projectile projectile)) {
            return;
        }
        Entity owner = projectile.getOwner();
        if (owner != null && CombatEffects.isWeaponGlitched(owner)) {
            event.setCanceled(true);
        }
    }

    /** 服务器停止：把临时状态全部还原，并清掉上传（不留跨会话残留）。 */
    public static void onServerStopped(ServerStoppedEvent event) {
        CombatEffects.restoreAll();
        HackSystem.clear();
    }

    /** 玩家登出：丢掉他的上传。 */
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        HackSystem.cancelFor(event.getEntity());
    }
}
