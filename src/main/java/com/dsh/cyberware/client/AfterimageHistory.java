package com.dsh.cyberware.client;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/**
 * 残影历史 —— 每 {@link #INTERVAL} tick 存一份**动画快照**。
 *
 * <h3>1.21.1 为什么整类换了实现</h3>
 * 26.x 有 {@code LivingEntityRenderState}（渲染状态对象），所以当时的做法是
 * 「每 tick 用 VarHandle 把整份 state 反射复制一份存进环里」。1.21.1 <b>没有这套东西</b>：
 * {@code net.minecraft.client.renderer.entity.state} 包不存在，
 * {@code LivingEntityRenderer.render(T, float, float, PoseStack, MultiBufferSource, int)}
 * 直接拿实体本身 + 几个标量做动画。所以这里的快照从「一整份 state」退成
 * 「重跑 {@code model.setupAnim(...)} 所需的那几个标量」—— 这已经足够让残影**定格**：
 * <ul>
 *   <li>{@code limbSwing / limbAmount}（{@code walkAnimation.position/speed}）、{@code ageTicks}、
 *       {@code headYaw / headPitch} 全存下来 → 四肢与头部的姿势冻结在采样那一刻；</li>
 *   <li>{@code x/y/z} → 位置冻结；{@code bodyRot} → 身体的朝向冻结。</li>
 * </ul>
 * 反射 / VarHandle / 环形对象复用全部删掉不是「砍功能」，而是**平台没有可复制的对象了**：
 * 现在每份快照是一个不可变 record，写在预分配数组里，采样路径依然是零分配（只 new 一个 record 落到数组槽）。
 *
 * <p>⚠ 与 26.x 的差别（已知、可接受）：{@code setupAnim} 仍然要传**实体实例**（1.21.1 的
 * {@code EntityModel#setupAnim(T entity, float, float, float, float, float)} 没有别的签名），
 * 所以「蹲下/游泳/挥手/坐骑」这类**布尔状态标志**读的是当前值，不是快照值。
 * 跑步时的四肢摆动（最常见的场景）是快照值，观感与 26.x 一致。
 *
 * <h3>「动作定格」的关键仍是 {@link #INTERVAL}</h3>
 * 每 tick 都落盘的话，{@link #get(int)} 每 tick 指向不同快照 —— 残影看起来在「滞后地播放本体的动画」，
 * 正是主人说的「位置定格了、四肢还在甩」。隔 {@code INTERVAL} tick 才落一次盘，
 * 两次采样之间读的是同一份快照，姿势完全冻结，每 0.1 秒跳一帧（定格动画）。
 */
public final class AfterimageHistory {

    /** 保留多少份快照 */
    public static final int CAPACITY = 48;

    /** 采样间隔（tick）—— 「动作定格」的关键，见类注释。 */
    public static final int INTERVAL = 2;

    /**
     * 一份动画快照（不可变）。
     *
     * @param x         世界坐标
     * @param y         世界坐标
     * @param z         世界坐标
     * @param bodyRot   身体朝向（已按 partialTick 插值）
     * @param headYaw   头部相对身体的偏转（{@code yHeadRot - yBodyRot}）
     * @param headPitch 俯仰
     * @param limbSwing 四肢摆动相位（{@code walkAnimation.position}）
     * @param limbAmount 四肢摆动速度（{@code walkAnimation.speed}）
     * @param ageTicks  存活 tick（含 partialTick）
     * @param scale     实体缩放
     */
    public record Ghost(double x, double y, double z, float bodyRot, float headYaw, float headPitch,
                        float limbSwing, float limbAmount, float ageTicks, float scale) {
    }

    private static final Ghost[] RING = new Ghost[CAPACITY];

    /** 最新一份的下标 */
    private static int head = 0;
    /** 已填充数量（最多 CAPACITY） */
    private static int count = 0;
    /** 诊断用：只打一次 */
    private static final java.util.concurrent.atomic.AtomicBoolean LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** 上次采样的 tick —— 一 tick 可能渲染多帧，别重复存 */
    private static int lastSampleTick = Integer.MIN_VALUE;

    private AfterimageHistory() {
    }

    /**
     * 每帧调一次；同一个 tick 内只有第一次会真正落盘。
     *
     * @param entity     要采样的实体（本地玩家）
     * @param partialTick 当前帧的插值
     * @param gameTime    {@code level.getGameTime()}
     */
    public static void sample(LivingEntity entity, float partialTick, int gameTime) {
        if (gameTime == lastSampleTick) {
            return;
        }
        lastSampleTick = gameTime;
        // ★ 定格：只有采样帧才让 head 前进。两次采样之间 head 不动，
        //   残影读到的永远是同一份快照 —— 姿势冻结，不再跟着本体甩。
        if (Math.floorMod(gameTime, INTERVAL) != 0) {
            return;
        }

        Vec3 pos = entity.getPosition(partialTick);
        float bodyRot = Mth.rotLerp(partialTick, entity.yBodyRotO, entity.yBodyRot);
        float headRot = Mth.rotLerp(partialTick, entity.yHeadRotO, entity.yHeadRot);
        float headPitch = Mth.lerp(partialTick, entity.xRotO, entity.getXRot());
        Ghost ghost = new Ghost(
                pos.x, pos.y, pos.z,
                bodyRot,
                Mth.wrapDegrees(headRot - bodyRot),
                headPitch,
                entity.walkAnimation.position(partialTick),
                entity.walkAnimation.speed(partialTick),
                (float) entity.tickCount + partialTick,
                entity.getScale());

        int slot = head;
        head = (head + 1) % CAPACITY;
        if (count < CAPACITY) {
            count++;
        }
        RING[slot] = ghost;

        if (LOGGED.compareAndSet(false, true)) {
            System.out.println("[cyberware] 残影采样(1.21.1 标量快照): limbSwing=" + ghost.limbSwing()
                    + " limbAmount=" + ghost.limbAmount() + " x=" + ghost.x()
                    + " bodyRot=" + ghost.bodyRot());
        }
    }

    /** index = 0 表示最近的一份；越界返回 null。 */
    public static Ghost get(int index) {
        if (index < 0 || index >= count) {
            return null;
        }
        // head 指向「下一份要写的位置」，所以最新一份在 head-1
        int pos = ((head - 1 - index) % CAPACITY + CAPACITY) % CAPACITY;
        return RING[pos];
    }

    public static int size() {
        return count;
    }

    public static void clear() {
        count = 0;
        head = 0;
        lastSampleTick = Integer.MIN_VALUE;
    }
}
