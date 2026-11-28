package com.dsh.cyberware.network;

import com.dsh.cyberware.core.CyberwareAbilities;
import com.dsh.cyberware.core.CyberwareInstallation;
import com.dsh.cyberware.core.HackSystem;
import com.dsh.cyberware.core.ShieldState;
import com.dsh.cyberware.core.ShieldSystem;
import com.dsh.cyberware.core.OverclockSystem;
import com.dsh.cyberware.menu.CyberwareStationService;
import com.dsh.cyberware.registry.ModAttachments;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.DirectionalPayloadHandler;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 网络包注册与（服务端侧）收发处理 —— NeoForge 1.21.1 写法。
 *
 * <p><b>1.21.1 与 26.x 的差别（迁移说明）</b>
 * <ol>
 *   <li>{@code PayloadRegistrar} 在 1.21.1 <b>只有三参方法</b>：{@code playToClient/playToServer/playBidirectional}
 *       都必须给 handler，没有「只登记类型、handler 在客户端另注册」的两参版本。于是<b>全部</b> payload
 *       都在这一个 {@code RegisterPayloadHandlersEvent} 里登记，客户端 handler 也在这里给出
 *       （handler 体才引用 {@code client.*}，专用服务器上永不执行，JVM 惰性解析不会加载客户端类）；</li>
 *   <li>没有 {@code ClientPacketDistributor}：发往服务端一律 {@link PacketDistributor#sendToServer};</li>
 *   <li>双向包用 {@link DirectionalPayloadHandler}(clientSide, serverSide) 合成一个 handler，
 *       由 {@link IPayloadContext#flow()} 分流；</li>
 *   <li>handler 默认在 {@code HandlerThread.MAIN}（{@code PayloadRegistrar} 会自动包
 *       {@code MainThreadPayloadHandler}），{@link IPayloadContext#enqueueWork} 仍照写，语义不变。</li>
 * </ol>
 *
 * <p>事件接线（game bus）在 {@link com.dsh.cyberware.Cyberware} 的构造器里统一完成。
 */
public final class CyberwareNetwork {

    private static final Logger LOGGER = LoggerFactory.getLogger("cyberware");

    /** 协议版本号：交给 {@link PayloadRegistrar} 参与 Neo-Neo 连接的版本协商。 */
    public static final String PROTOCOL_VERSION = "4";

    private CyberwareNetwork() {
    }

    /** 由主类构造器挂在 mod bus 上（{@code modEventBus.addListener(CyberwareNetwork::register)}）。 */
    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(PROTOCOL_VERSION);

        // ---- C2S ----
        registrar.playToServer(CyberwareActionPayload.TYPE, CyberwareActionPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) {
                        handleAction(payload, player);
                    }
                }));
        registrar.playToServer(ActivatePayload.TYPE, ActivatePayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) {
                        handleActivate(payload, player);
                    }
                }));

        // ---- 双向：超频切换 / 破解（上行只认请求，下行是服务端权威状态）----
        registrar.playBidirectional(OverclockPayload.TYPE, OverclockPayload.STREAM_CODEC,
                new DirectionalPayloadHandler<OverclockPayload>(
                        (payload, context) -> context.enqueueWork(
                                () -> com.dsh.cyberware.client.RamClientState.onOverclockPayload(payload)),
                        (payload, context) -> context.enqueueWork(() -> {
                            if (context.player() instanceof ServerPlayer player) {
                                handleOverclockToggle(payload, player);
                            }
                        })));
        registrar.playBidirectional(HackPayload.TYPE, HackPayload.STREAM_CODEC,
                new DirectionalPayloadHandler<HackPayload>(
                        (payload, context) -> context.enqueueWork(() -> {
                            // t25 的瘫痪红字 + t29 的锁定/上传进度，各处管各处的显示状态
                            com.dsh.cyberware.client.RamClientState.onHackPayload(payload);
                            com.dsh.cyberware.client.HackClientState.onHackPayload(payload);
                        }),
                        (payload, context) -> context.enqueueWork(() -> {
                            if (context.player() instanceof ServerPlayer player) {
                                handleHackCast(payload, player);
                            }
                        })));

        // ---- S2C：数据镜像（写回同一个附件，handler 全是 common 代码，不碰 client）----
        // 义体安装表：附件本身没有 .sync()，只能自建 S2C（见 ModAttachments / InstallationPayload 注释）
        registrar.playToClient(InstallationPayload.TYPE, InstallationPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> {
                    var target = context.player();
                    if (target != null) {
                        com.dsh.cyberware.core.Attachments.set(
                                com.dsh.cyberware.core.Attachments.of(target),
                                ModAttachments.INSTALLATION.get(),
                                payload.installation());
                    }
                }));
        // 护盾：同一个理由，服务端算完推给本人（HUD 读这份镜像）
        registrar.playToClient(ShieldPayload.TYPE, ShieldPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> {
                    var target = context.player();
                    if (target != null) {
                        ShieldState.set(target, payload.current(), payload.lastHurtGameTime());
                    }
                }));

        // FIXME-1.21.1: 登记归属必须唯一。1.21.1 的 PayloadRegistrar 三参强制带 handler，所以这里把
        // clientbound 的客户端 handler 也一并登记了；client/CyberwareClient 里若仍用
        // RegisterPayloadHandlersEvent / RegisterClientPayloadHandlersEvent 重复登记同一批 TYPE，
        // 启动就会报 "payload type already registered"。由 client 子代理删掉重复那几行（见交付报告）。
        // ---- S2C：客户端显示状态（handler 体引用 client.*，专用服务器上不会被调用）----
        registrar.playToClient(RamPayload.TYPE, RamPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.dsh.cyberware.client.RamClientState.onRamPayload(payload)));
        registrar.playToClient(TimeDilationPayload.TYPE, TimeDilationPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.dsh.cyberware.client.ClientTimeDilation.applyOnClient(
                                payload.durationTicks(), payload.ratio(),
                                payload.x(), payload.y(), payload.z(),
                                payload.radius(), payload.owner())));
        registrar.playToClient(BerserkPayload.TYPE, BerserkPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.dsh.cyberware.client.BerserkClientState.onPayload(
                                payload.remainingTicks(), payload.totalTicks(),
                                payload.damageMultiplier(), payload.active())));
    }

    /**
     * 每个维度 tick 末：安装表与护盾的低频兜底同步。
     *
     * <p>时缓 / 破解效果 / 狂暴的逐刻推进已各自挂到 {@code EntityTickEvent.Post}（1.21.1 的
     * NeoForge 事件是逐实体的，不再需要「遍历 level 里所有实体」这一层），这里只剩兜底同步。
     *
     * <p>挂在 {@code NeoForge.EVENT_BUS}（{@link LevelTickEvent.Post}），见 {@code Cyberware} 构造器。
     */
    public static void onLevelTickEnd(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }

        // 兜底：安装表每 2 秒重推一次（payload 只有几十字节，代价可以忽略）。
        // 存在的理由：附件不自带同步，客户端实体在重生 / 跨维度 / 重连等时机都会重建，
        // 漏一次就是「界面显示没装」。有了这条，任何漏发最多 2 秒自愈。
        if (level.getGameTime() % SYNC_INTERVAL_TICKS == 0L) {
            for (ServerPlayer player : level.players()) {
                syncInstallation(player);
                ShieldSystem.sync(player);   // 护盾镜像同样自愈（HUD 任务会读它）
            }
        }
    }

    /** 安装表兜底同步周期（刻）。 */
    private static final long SYNC_INTERVAL_TICKS = 40L;

    /**
     * 把玩家身上的<b>权威</b>义体表推给该玩家的客户端。
     *
     * <p>任何写入 {@code ModAttachments.INSTALLATION} 之后都必须调一次，否则客户端读到的
     * 还是旧表（甚至空表）—— 这就是 0.5.3 真机「吞义体」的直接原因。
     * 客户端收到后会把这份表写回<b>同一个</b>附件，因此操作台界面、轮盘、
     * 被动效果三处读到的一定是同一份数据。
     */
    public static void syncInstallation(ServerPlayer player) {
        if (player == null || player.connection == null) {
            return;
        }
        try {
            PacketDistributor.sendToPlayer(player, new InstallationPayload(CyberwareInstallation.of(player)));
        } catch (Throwable t) {
            // 发包失败绝不能影响服务端主循环（玩家正在断线时会走到这里）
            LOGGER.warn("[cyberware] 安装表同步失败（{}）", player.getName().getString(), t);
        }
    }

    /** 超频切换请求（C2S）：客户端只表达意图，能不能开由服务端裁决。 */
    private static void handleOverclockToggle(OverclockPayload payload, ServerPlayer player) {
        if (payload.action() != OverclockPayload.Action.TOGGLE) {
            return;
        }
        OverclockSystem.toggle(player);
    }

    /** 破解上位请求（C2S）：按 action 分流，全部在服务端执行。 */
    private static void handleHackCast(HackPayload payload, ServerPlayer player) {
        switch (payload.action()) {
            case CAST -> HackSystem.request(player, payload.targetEntityId(), payload.hackId());
            case SCAN -> HackSystem.scan(player);
            default -> {
                // 下行 action 不该来自客户端
            }
        }
    }

    /** 激活请求：空串=手持激活，非空=按 defId 激活已安装义体（服务端自己查已安装表）。 */
    private static void handleActivate(ActivatePayload payload, ServerPlayer player) {
        if (payload.defId().isEmpty()) {
            CyberwareAbilities.activateHeld(player);
            return;
        }
        CyberwareAbilities.activateInstalled(player, payload.defId());
    }

    /** 操作台动作（安装 / 卸载 / 升级）。 */
    private static void handleAction(CyberwareActionPayload payload, ServerPlayer player) {
        LOGGER.debug("[cyberware] station action: {} slot={} def={} player={}",
                payload.action(), payload.slotIndex(), payload.defId(),
                player.getName().getString());
        switch (payload.action()) {
            case INSTALL -> CyberwareStationService.install(player, payload.containerId(), payload.defId());
            case UNINSTALL -> CyberwareStationService.uninstall(
                    player, payload.containerId(), payload.defId(), payload.slotIndex());
            case UPGRADE -> CyberwareStationService.upgrade(player, payload.containerId(), payload.slotIndex());
        }
    }
}
