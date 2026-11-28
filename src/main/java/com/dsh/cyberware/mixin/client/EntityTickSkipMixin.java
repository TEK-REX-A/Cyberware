package com.dsh.cyberware.mixin.client;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;

/**
 * 投射物时间减缓的「每刻跳过」注入点 —— <b>1.21.1/NeoForge 上改由事件实现，本 Mixin 是空壳</b>。
 *
 * <p>来龙去脉：26.x 那套跑在 Fabric 上，Fabric 没有「实体 tick 前」事件，所以只能注入原版
 * {@code Entity#tick()} 的 HEAD 并 {@code ci.cancel()} 来实现「相位对齐地跳过这一 tick」。
 * 迁到 NeoForge 21.1.267 后有了正式事件，所以逻辑搬到了
 * {@code client/ClientProjectileDilation#onEntityTickPre(EntityTickEvent.Pre)}——
 * 内部用 {@code DilationTickGate.shouldSkip(...)} 判相位，命中就 {@code event.setCanceled(true)}；
 * 注册点在 {@code client/CyberwareClient.java:54}
 * （{@code NeoForge.EVENT_BUS.addListener(ClientProjectileDilation::onEntityTickPre)}）。
 *
 * <pre>
 * // FIXME-1.21.1: 旧的注入体调用 ClientProjectileDilation.shouldCancelTick(Entity)，
 * // 该方法在本分支已改造成事件处理器、不再存在（编译错误来源）。功能没有失效：
 * // 等价且更精确的钩子是 EntityTickEvent.Pre，已在 CyberwareClient:54 注册。
 * // 本类保留为空壳，只为不动 cyberware.mixins.json 里的 "client.EntityTickSkipMixin" 条目；
 * // 若将来需要再注入原版 Entity#tick()，把 @Inject 加回来即可（目标方法
 * // net.minecraft.world.entity.Entity#tick()V 在 1.21.1 仍存在）。
 * </pre>
 */
@Mixin(Entity.class)
public abstract class EntityTickSkipMixin {
}
