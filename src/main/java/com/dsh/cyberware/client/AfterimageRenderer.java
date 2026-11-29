package com.dsh.cyberware.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.layers.CapeLayer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLivingEvent;

/**
 * 斯安威斯坦 · 洋葱皮残影（A.txt 第 7 步）。
 *
 * <h3>1.21.1 的移植要点（为什么不是简单改包名）</h3>
 * 26.x 用的是新的 {@code LivingEntityRenderState} + {@code SubmitNodeCollector} 体系：
 * 事件给出「渲染状态对象」，{@code submitModel(state, ...)} 延迟提交。1.21.1 完全相反 ——
 * {@link RenderLivingEvent.Pre} 给的是 {@code getEntity()} / {@code getPoseStack()} /
 * {@code getMultiBufferSource()} / {@code getPackedLight()}，渲染是**立即**发生的。
 * 所以本类按 1.21.1 的官方顺序（javap 反编译 {@code LivingEntityRenderer#render} 逐条核对过）手写：
 * <pre>
 *   poseStack.pushPose()
 *   poseStack.translate(ghost.x - cur.x, ...)
 *   poseStack.scale(..., scale)
 *   setupRotations(entity, poseStack, ageInTicks, bodyRot, partialTick, scale)   // 反射调 protected
 *   poseStack.scale(-1, -1, 1)                                                   // 漏了会倒立
 *   scale(entity, poseStack, partialTick)                                        // 反射调 protected
 *   poseStack.translate(0, -1.501, 0)
 *   model.setupAnim(entity, limbSwing, limbAmount, ageTicks, headYaw, headPitch) // 参数来自快照
 *   model.renderToBuffer(poseStack, vc, packedLight, OverlayTexture.NO_OVERLAY, argb)
 *   遍历 layers（白名单）→ layer.render(poseStack, buffer, light, entity, 六个 float)
 *   poseStack.popPose()
 * </pre>
 *
 * <p><b>三个坑，都是主人实测出来的（1.21.1 上照样成立）：</b>
 * <ol>
 *   <li>不能只 {@code renderToBuffer} —— 还要 {@code setupRotations}、{@code scale(-1,-1,1)}、
 *       遍历 {@code layers}（漏了会裸体）。全部照抄原版的顺序。</li>
 *   <li>{@code setupAnim} 的五个 float 必须来自**快照**（{@link AfterimageHistory.Ghost}），
 *       否则 8 个残影会全部跟着本体甩 —— 就是主人说的「位置定格了、四肢还在甩」。</li>
 *   <li>快照要**快**：1.21.1 没有可复制的 render state，{@link AfterimageHistory} 改成
 *       存 10 个标量的 record（零反射、零分配），比 26.x 的 VarHandle 全字段复制更快。</li>
 * </ol>
 *
 * <p><b>为什么 setupRotations / scale / layers 走反射</b>：它们在 1.21.1 仍然是
 * {@code protected}。项目里原本有 {@code LivingEntityRendererAccessor}（mixin）可以借，
 * 但它属于 {@code mixin/} 包（不是本子任务的负责范围，而且那里的签名还是 26.x 的
 * RenderState 版本）。为了不让本文件卡在别人的文件上，这里用一次性的
 * {@link MethodHandle}/{@link Field} 缓存（类加载时解析一次，之后只有 invoke 开销）。
 * 解析失败不会崩：那一步就跳过并打一条日志（实现见 {@link EntityRenderHooks}）。真要收敛，后续可把
 * {@code LivingEntityRendererAccessor} 改成 1.21.1 签名（
 * {@code setupRotations(LivingEntity, PoseStack, float, float, float, float)} /
 * {@code scale(LivingEntity, PoseStack, float)} / {@code layers:List<RenderLayer<LivingEntity,?>>}）
 * 再删掉 {@link EntityRenderHooks} 里的反射。
 *
 * <p>只对**本地玩家**生效 —— 第一人称看不到自己，第三人称（F5）最明显。
 */
@SuppressWarnings({"unchecked", "rawtypes"})
public final class AfterimageRenderer {

    /** 最近处的残影透明度 */
    private static final float MAX_ALPHA = 0.45F;
    /** 透明度随「新旧」衰减的强度 */
    private static final float ALPHA_FALLOFF = 0.80F;
    /**
     * 冷色渐变（A.txt 第 3 条：青绿色 / 青蓝色滤镜）。
     * HSV 里 0.5 上下就是青，往 0.38 偏是青绿、往 0.55 偏是青蓝。
     */
    private static final float HUE_NEAR = 0.55F;
    private static final float HUE_FAR = 0.38F;
    /**
     * 最多画几个残影。
     *
     * <p><b>8 → 4（真机性能）</b>：每个残影都是一次完整的「玩家模型 + 护甲 + 披风」网格重建，
     * 手机上一帧内重建 8 次就是 8 倍的顶点/绘制开销，主人反馈「一开斯安威斯坦就掉帧」。
     * 4 段在视觉上仍然是连续拖影（青绿色半透明下看不出 4 段和 8 段的差别），开销直接减半。
     */
    private static final int MAX_GHOSTS = 4;
    /**
     * 残影之间隔几份快照 —— 配合 {@link AfterimageHistory#INTERVAL} 决定时间跨度。
     *
     * <p>8→4 时同步把 step 从 1 提到 2：4 个残影分别是 4/8/12/16 tick 前，
     * **时间跨度仍然是 0.2~0.8 秒**，观感不变，只是中间稀疏一点。
     */
    private static final int GHOST_STEP = 2;
    /** 性能计数窗口：每这么多帧输出一次「平均每帧画几个残影 / 几次图层回调」 */
    private static final int PERF_WINDOW = 100;
    /** 原版渲染器在模型前的下移量（照抄 LivingEntityRenderer.render） */
    private static final float MODEL_Y_OFFSET = -1.501F;

    /** 诊断用：只打一次 */
    private static final java.util.concurrent.atomic.AtomicBoolean LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 诊断用：图层清单只打一次 */
    private static final java.util.concurrent.atomic.AtomicBoolean LAYER_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 诊断用：因强度不足早退时打一次（区分「没跑到」和「跑到但没强度」） */
    private static final java.util.concurrent.atomic.AtomicBoolean SKIP_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 诊断用：确认「真的在画」以及画的时候是第几人称（第一人称本来就看不出残影） */
    private static final java.util.concurrent.atomic.AtomicBoolean CAMERA_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 保命用：异常日志只打一次 */
    private static final java.util.concurrent.atomic.AtomicBoolean FAIL_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** 渲染残影期间的透明度（0 = 不在渲染残影），护甲 mixin 靠它判断 */
    private static float ghostAlpha;

    // ---- 性能计数（每 PERF_WINDOW 帧打一行，改前/改后可以直接对着数字看） ----
    /** 进入本类渲染入口的次数（≈ 本地玩家被渲染的帧数） */
    private static int perfFrames;
    /** 这些帧里一共画了几个残影（每个 = 1 次模型网格重建） */
    private static int perfGhosts;
    /** 这些帧里一共调了几次图层 render（护甲 + 披风；每残影最多 2 次） */
    private static int perfLayerCalls;

    private AfterimageRenderer() {
    }

    public static float ghostAlpha() {
        return ghostAlpha;
    }

    /**
     * 渲染事件的入口。
     *
     * <p><b>外面这层 try/catch 是保命的。</b>渲染事件里抛出任何异常都会直接崩客户端 ——
     * 0.3.11-Hotfix-6 就因为一个 {@code ClassCastException} 把主人踢出过游戏。
     * 残影只是装饰品，出任何意外都只打一条日志，绝不中断游戏。
     */
    public static void onRenderLiving(RenderLivingEvent.Pre<?, ?> event) {
        try {
            renderAfterimages(event);
        } catch (Throwable t) {
            if (FAIL_LOGGED.compareAndSet(false, true)) {
                System.out.println("[cyberware] 残影渲染异常（已忽略，不影响游戏）: " + t);
                t.printStackTrace();
            }
        } finally {
            ghostAlpha = 0.0F;
        }
    }

    private static void renderAfterimages(RenderLivingEvent.Pre<?, ?> event) {
        perfFrames++;
        // 只跟斯安威斯坦 —— 狂暴是力量型，不拖影
        float intensity = ClientTimeDilation.ratioNow();
        if (intensity <= 0.05F) {
            if (SKIP_LOGGED.compareAndSet(false, true)) {
                System.out.println("[cyberware][diag] 残影早退: 客户端时缓强度不足（未激活时属正常）");
            }
            return;
        }

        LivingEntity entity = event.getEntity();
        float partialTick = event.getPartialTick();
        if (!isLocalPlayer(entity, partialTick)) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        int gameTime = minecraft.level == null ? 0 : (int) minecraft.level.getGameTime();
        // 每 INTERVAL tick 存一份动画快照（同一 tick 内只存一次）
        AfterimageHistory.sample(entity, partialTick, gameTime);

        int available = AfterimageHistory.size() - 2;
        if (available <= 0) {
            return;
        }
        // 固定步长。早先是把 8 个残影摊到整条环上（step = available / wanted），
        // 那会把最老的一份拉到 46*INTERVAL ≈ 3.7 秒前 —— 位置远得没有意义。
        // 改成定步长：残影数量由「攒了多少份历史」决定，不够就少画几个。
        int wanted = Math.min(MAX_GHOSTS, available / GHOST_STEP);
        if (wanted <= 0) {
            return;
        }
        int step = GHOST_STEP;

        if (CAMERA_LOGGED.compareAndSet(false, true)) {
            // 只报视角、计划张数、历史份数 —— 不含坐标与玩家信息，正式环境可留
            System.out.println("[cyberware][diag] 残影绘制: 视角="
                    + Minecraft.getInstance().options.getCameraType()
                    + " 计划张数=" + wanted + " 历史份数=" + AfterimageHistory.size());
        }

        LivingEntityRenderer renderer = (LivingEntityRenderer) event.getRenderer();
        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource buffer = event.getMultiBufferSource();
        int packedLight = event.getPackedLight();

        ResourceLocation texture = renderer.getTextureLocation(entity);
        // 26.x 用的是 RenderTypes.entityTranslucentCullItemTarget（fabulous 的 item target）。
        // 1.21.1 没有那个方法，用等价的可读目标：半透明 + 背面剔除。
        // FIXME-1.21.1: 「fabulous 图形」下残影的混合顺序可能与 26.x 略有差别，需实机确认。
        RenderType renderType = RenderType.entityTranslucentCull(texture);
        EntityModel<LivingEntity> model = renderer.getModel();

        // 图层列表每帧只取一次：旧代码在 ghost 循环里对每个残影都反射 Field.get 一次（纯浪费）。
        // 顺手把白名单过滤也做一次，循环里就只剩真正的 render 调用。
        List<RenderLayer<LivingEntity, EntityModel<LivingEntity>>> allLayers = EntityRenderHooks.layersOf(renderer);
        List<RenderLayer<LivingEntity, EntityModel<LivingEntity>>> ghostLayers = null;
        if (allLayers != null) {
            ghostLayers = new java.util.ArrayList<>(2);
            for (RenderLayer<LivingEntity, EntityModel<LivingEntity>> layer : allLayers) {
                if (isGhostLayer(layer)) {
                    ghostLayers.add(layer);
                }
            }
        }
        if (ghostLayers != null && LAYER_LOGGED.compareAndSet(false, true)) {
            System.out.println("[cyberware] 残影图层: count=" + allLayers.size()
                    + " | 残影保留=" + ghostLayers.stream()
                            .map(l -> l.getClass().getSimpleName()).toList());
        }

        try {
            for (int g = 0; g < wanted; g++) {
                AfterimageHistory.Ghost ghost = AfterimageHistory.get(2 + g * step);
                if (ghost == null) {
                    break;
                }
                if (g == 0 && LOGGED.compareAndSet(false, true)) {
                    int ageTicks = (2 + g * step) * AfterimageHistory.INTERVAL;
                    System.out.println("[cyberware] 残影渲染: index=" + (2 + g * step)
                            + " ageTicks=" + ageTicks
                            + " | ghost limbSwing=" + ghost.limbSwing() + " x=" + ghost.x()
                            + " | current limbSwing=" + entity.walkAnimation.position(partialTick)
                            + " x=" + entity.getX());
                }
                float t = wanted <= 1 ? 1.0F : (float) g / (wanted - 1);
                float alpha = MAX_ALPHA * (1.0F - ALPHA_FALLOFF * t) * intensity;
                if (alpha <= 0.02F) {
                    continue;
                }
                int rgb = Mth.hsvToRgb(Mth.lerp(t, HUE_NEAR, HUE_FAR), 0.85F, 1.0F);
                // 1.21.1 的 renderToBuffer 吃 ARGB int（javap 确认描述符是 ...IIII)V）
                int color = (Math.round(alpha * 255.0F) << 24) | (rgb & 0x00FFFFFF);

                ghostAlpha = alpha;

                poseStack.pushPose();
                poseStack.translate(ghost.x() - entity.getX(),
                        ghost.y() - entity.getY(),
                        ghost.z() - entity.getZ());

                // ---- 一比一复刻 LivingEntityRenderer#render 的变换 ----
                float scale = ghost.scale();
                poseStack.scale(scale, scale, scale);
                EntityRenderHooks.setupRotations(renderer, entity, poseStack, ghost.ageTicks(),
                        ghost.bodyRot(), partialTick, scale);
                poseStack.scale(-1.0F, -1.0F, 1.0F);
                EntityRenderHooks.scale(renderer, entity, poseStack, partialTick);
                poseStack.translate(0.0F, MODEL_Y_OFFSET, 0.0F);

                // 五个 float 全来自快照 → 四肢与头部姿势定格在采样那一刻
                model.setupAnim(entity, ghost.limbSwing(), ghost.limbAmount(),
                        ghost.ageTicks(), ghost.headYaw(), ghost.headPitch());
                VertexConsumer vc = buffer.getBuffer(renderType);
                model.renderToBuffer(poseStack, vc, packedLight, OverlayTexture.NO_OVERLAY, color);
                perfGhosts++;

                // 只跑白名单图层（护甲 / 披风）—— 逐条理由见 GHOST-PERF.md §2
                if (ghostLayers != null) {
                    for (RenderLayer<LivingEntity, EntityModel<LivingEntity>> layer : ghostLayers) {
                        layer.render(poseStack, buffer, packedLight, entity,
                                ghost.limbSwing(), ghost.limbAmount(), ghost.ageTicks(),
                                ghost.ageTicks(), ghost.headYaw(), ghost.headPitch());
                        perfLayerCalls++;
                    }
                }

                poseStack.popPose();
            }
        } finally {
            ghostAlpha = 0.0F;
            flushPerf();
        }
    }

    /**
     * 每 {@link #PERF_WINDOW} 帧输出一次性能计数。
     *
     * <p>算法（就是「每帧 ghost 绘制次数」这个指标）：
     * <pre>
     *   平均每帧残影数   = perfGhosts / perfFrames          （每帧画的 ghost 数之和 / 帧数）
     *   平均每帧图层回调 = perfLayerCalls / perfFrames      （每个 ghost 最多 2 次：护甲 + 披风）
     *   单帧峰值         = MAX_GHOSTS（4，改前是 8）
     * </pre>
     * 只有本类渲染入口真的被调到（= 本地玩家在画面里）才计数，所以数字反映真实开销。
     */
    private static void flushPerf() {
        if (perfFrames < PERF_WINDOW) {
            return;
        }
        float frames = perfFrames;
        System.out.println("[cyberware][perf] 残影: 帧数=" + perfFrames
                + " 平均每帧残影=" + String.format(java.util.Locale.ROOT, "%.2f", perfGhosts / frames)
                + " 平均每帧图层回调=" + String.format(java.util.Locale.ROOT, "%.2f", perfLayerCalls / frames)
                + " 上限=" + MAX_GHOSTS + " step=" + GHOST_STEP);
        perfFrames = 0;
        perfGhosts = 0;
        perfLayerCalls = 0;
    }

    /**
     * <b>残影图层白名单</b>（t19 性能裁剪）—— 只有返回 true 的图层会进残影。
     *
     * <p>玩家渲染器实测挂着 10 个图层（真机日志 {@code AfterimageRenderer:191}）：
     * {@code HumanoidArmorLayer, PlayerItemInHandLayer, ArrowLayer, Deadmau5EarsLayer, CapeLayer,
     * CustomHeadLayer, WingsLayer, ParrotOnShoulderLayer, SpinAttackEffectLayer, BeeStingerLayer}。
     * 每次残影渲染原本要把这 10 个全跑一遍，8 段残影就是 80 次图层回调。
     *
     * <p>保留下来的两个，判据是「**半透明确实生效** 且 **几乎所有玩家身上都有**」：
     * <ul>
     *   <li>{@link HumanoidArmorLayer} —— 护甲。走 {@code EquipmentLayerRenderer.renderLayers}，
     *       已经被 {@code EquipmentLayerRendererMixin} 换成 {@code armorTranslucent} 并染上
     *       {@code ghostAlpha}，是残影轮廓的视觉大头。</li>
     *   <li>{@link CapeLayer} —— 披风。已经被 {@code CapeLayerMixin} 专门处理成半透明；
     *       没披风的玩家在它内部第一行就 return，等于白拿。</li>
     * </ul>
     *
     * <p>其余 8 个跳过。它们<b>不走</b>上面两条半透明通路（用物品/实体自己的渲染类型），
     * 在半透明残影里会以**不透明的实心块**出现 —— 既是穿帮，又白付渲染成本；
     * 而且都是「少数玩家才有 / 瞬时状态」：手持物品、头顶方块、身上的箭与蜂刺、
     * deadmau5 耳朵、鹦鹉、鞘翅、三叉戟旋转特效。
     *
     * <p><b>要调整白名单就改这一个方法。</b>例如以后想让鞘翅也进残影
     * （{@code WingsLayer} 确实走 {@code renderLayers}，半透明是生效的，只是只有鞘翅玩家才有）：
     * 在此处 or 上 {@code || layer instanceof WingsLayer} 即可，其它地方不用动。
     */
    private static boolean isGhostLayer(RenderLayer<?, ?> layer) {
        return layer instanceof HumanoidArmorLayer || layer instanceof CapeLayer;
    }

    /**
     * 判断这个实体是不是本地玩家。
     *
     * <p><b>坐标只能说明「离得近」，说明不了「他是谁」。</b>1.21.1 事件给的是实体本身，
     * 所以身份可以直接用类型 + 实例判断（比 26.x 靠 {@code AvatarRenderState} 认类型还稳）：
     * 监守者站到主人身上时，它既不是 {@link LocalPlayer} 也不是本地玩家实例，直接被挡在这里。
     */
    private static boolean isLocalPlayer(LivingEntity entity, float partialTick) {
        LocalPlayer self = Minecraft.getInstance().player;
        if (self == null || entity != self) {
            return false;
        }
        // 再复核一次位置（防止某些渲染器把本体的位置传错）
        Vec3 pos = self.getPosition(partialTick);
        return Math.abs(entity.getX() - pos.x) < 0.08D
                && Math.abs(entity.getY() - pos.y) < 0.08D
                && Math.abs(entity.getZ() - pos.z) < 0.08D;
    }
}
