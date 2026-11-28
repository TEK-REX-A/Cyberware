package com.dsh.cyberware.client;

import com.dsh.cyberware.Cyberware;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.client.event.RenderLivingEvent;

/**
 * 脑机超频持续期：<b>生物荧光轮廓化</b>（t25，P0）。
 *
 * <p><b>实现方式（诚实说明）</b>：把生物自己的模型用<b>纯色半透明渲染类型</b>在
 * {@code RenderLivingEvent.Post} 再画一次 —— 结果是「荧光绿/洋红的发光轮廓覆盖在生物身上」。
 * <b>不是</b>逐边线的真线框：原版 {@code RenderType.lines()} 是 LINE 图元，而实体模型是 QUADS，
 * 两者顶点格式不兼容（拿模型去走 lines 管线画不出东西）。
 * 视觉目标是「怪物在超频里变成荧光色的轮廓」，本实现达到该效果。
 *
 * <h3>1.21.1 的移植要点</h3>
 * 26.x 是在事件里 {@code submitNodeCollector.submitModel(state, ...)}（延迟提交，需要
 * {@code LivingEntityRenderState}）；1.21.1 没有 RenderState 也<b>没有</b> SubmitNodeCollector，
 * 渲染是立即发生的：{@code RenderLivingEvent.Post} 里直接
 * {@code model.renderToBuffer(poseStack, buffer.getBuffer(renderType), packedLight,
 * OverlayTexture.NO_OVERLAY, argb)}。
 * <p>好消息是 <b>Post 事件里模型的姿势已经由原版本帧的 {@code setupAnim} 摆好了</b>
 * （我们只是把同一个 model 再画一遍、换个颜色），所以这里不需要重新 {@code setupAnim} ——
 * 只需要把「位置/朝向/缩放」那几步变换重做一遍，顺序与 {@code LivingEntityRenderer#render}
 * 完全一致（见 {@link EntityRenderHooks}）。
 *
 * <p><b>帧率自保</b>（写进交付文档供主人真机判断）：
 * <ul>
 *   <li>距离：只处理相机 24 格内的生物（{@link #RANGE}）；</li>
 *   <li>数量：单帧最多重绘 {@link #MAX_ENTITIES} 只，超了直接不画；</li>
 *   <li>只画<b>主模型</b>，不遍历图层（护甲/披风等一律不参与，省下最大的一块）；</li>
 *   <li>本地玩家不画（1.21.1 事件直接给实体，用 {@code entity == minecraft.player} 判定，
 *       比 26.x 靠 RenderState 类型 + id 更硬）。</li>
 * </ul>
 *
 * <p>渲染回调整体 try/catch —— 这里抛异常会当场崩客户端。
 */
public final class OverclockWireframe {

    /** 只看这么远的生物（帧率自保） */
    private static final double RANGE = 24.0D;
    /** 单帧最多重绘几只（帧率自保） */
    private static final int MAX_ENTITIES = 16;
    /** 轮廓透明度 */
    private static final int ALPHA = 0x7A;
    /** 荧光绿（普通生物） */
    private static final int GREEN = 0x39FF6A;
    /** 洋红（玩家） */
    private static final int MAGENTA = 0xFF37C8;
    /** 原版渲染器在模型前的下移量（照抄 LivingEntityRenderer.render） */
    private static final float MODEL_Y_OFFSET = -1.501F;

    private static final AtomicBoolean FAIL_LOGGED = new AtomicBoolean(false);
    /** 单帧计数：用毫秒时间戳分辨帧（渲染事件里没有帧号） */
    private static long frameStamp;
    private static int drawnThisFrame;

    private OverclockWireframe() {
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void onRenderLiving(RenderLivingEvent.Post<?, ?> event) {
        try {
            render(event);
        } catch (Throwable t) {
            if (FAIL_LOGGED.compareAndSet(false, true)) {
                Cyberware.LOGGER.warn("[cyberware] 超频轮廓渲染异常（已忽略，不影响游戏）", t);
            }
        }
    }

    private static void render(RenderLivingEvent.Post<?, ?> event) {
        if (!RamClientState.overclockActive()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer self = minecraft.player;
        if (self == null) {
            return;
        }
        LivingEntity entity = event.getEntity();
        if (entity == null || entity.isInvisible()) {
            return;
        }
        // 身份判定走实体实例（铁律：不用坐标比身份）
        if (entity == self) {
            return;
        }
        // 距离剔除（帧率自保）：这是「远近」不是「身份」，用坐标没问题
        double dx = entity.getX() - self.getX();
        double dy = entity.getY() - self.getY();
        double dz = entity.getZ() - self.getZ();
        if (dx * dx + dy * dy + dz * dz > RANGE * RANGE) {
            return;
        }
        // 单帧上限（帧率自保）
        long now = System.currentTimeMillis();
        if (now != frameStamp) {
            frameStamp = now;
            drawnThisFrame = 0;
        }
        if (drawnThisFrame >= MAX_ENTITIES) {
            return;
        }

        boolean isPlayer = entity instanceof Player;
        int rgb = isPlayer ? MAGENTA : GREEN;
        // 1.21.1 的 renderToBuffer 吃 ARGB int（javap 确认描述符 ...IIII)V）
        int color = (ALPHA << 24) | (rgb & 0x00FFFFFF);

        LivingEntityRenderer renderer = (LivingEntityRenderer) event.getRenderer();
        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource buffer = event.getMultiBufferSource();
        if (poseStack == null || buffer == null) {
            return;
        }
        ResourceLocation texture = renderer.getTextureLocation(entity);
        // FIXME-1.21.1: 26.x 用的是 RenderTypes.entityTranslucentCullItemTarget（fabulous 的 item target），
        // 1.21.1 没有；这里换成等价的可读目标 entityTranslucentCull，实机确认轮廓在
        // 「极佳」图形下的混合顺序是否仍正常。
        RenderType renderType = RenderType.entityTranslucentCull(texture);
        EntityModel<LivingEntity> model = renderer.getModel();

        poseStack.pushPose();
        try {
            // —— 一比一复刻原版 LivingEntityRenderer.render 的变换（同 AfterimageRenderer）——
            float scale = entity.getScale();
            poseStack.scale(scale, scale, scale);
            EntityRenderHooks.setupRotations(renderer, entity, poseStack,
                    (float) entity.tickCount + event.getPartialTick(),
                    Mth.rotLerp(event.getPartialTick(), entity.yBodyRotO, entity.yBodyRot),
                    event.getPartialTick(), scale);
            poseStack.scale(-1.0F, -1.0F, 1.0F);
            EntityRenderHooks.scale(renderer, entity, poseStack, event.getPartialTick());
            poseStack.translate(0.0F, MODEL_Y_OFFSET, 0.0F);
            // 只画主模型：不遍历图层（最大的一块开销省掉）
            VertexConsumer vc = buffer.getBuffer(renderType);
            model.renderToBuffer(poseStack, vc, event.getPackedLight(), OverlayTexture.NO_OVERLAY, color);
            drawnThisFrame++;
        } finally {
            poseStack.popPose();
        }
    }
}
