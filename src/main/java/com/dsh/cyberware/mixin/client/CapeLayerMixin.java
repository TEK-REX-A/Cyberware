package com.dsh.cyberware.mixin.client;

import com.dsh.cyberware.client.AfterimageRenderer;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.layers.CapeLayer;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 让**披风**跟着残影一起半透明。
 *
 * <p>披风在原版走 {@code RenderType.entitySolid(...)} —— <b>实体不透明类型</b>
 * （{@code NO_TRANSPARENCY}，一点混合都没有）。所以会出现「身体是透的、披风还是实心的」。
 *
 * <p>更麻烦的是 26.x 的 {@code submitModel} 8 参数重载把 {@code tintedColor}
 * <b>硬编码成了 -1</b>（纯不透明白）—— 也就是说<b>光换渲染类型没用</b>，
 * 顶点色里的 alpha 依然是 1.0。
 *
 * <p><b>1.21.1 改为</b>：1.21.1 没有 {@code SubmitNodeCollector}/{@code submitModel}，
 * 披风由 {@code CapeLayer#render} 直接走
 * {@code MultiBufferSource.getBuffer(RenderType.entitySolid(capeTexture))}
 * → {@code PlayerModel#renderCloak(PoseStack, VertexConsumer, int, int)}
 * （{@code renderCloak} 只有 4 参、<b>没有颜色参数</b>，内部就是
 * {@code cloak.render(poseStack, buffer, light, overlay)}，顶点色恒为 -1）。
 * 所以这里换成两处 {@code @WrapOperation}：
 * <ol>
 *   <li>拦 {@code RenderType.entitySolid(tex)}，残影上下文里换成
 *       {@code RenderType.entityTranslucentCull(tex)}（带 {@code TRANSLUCENT_TRANSPARENCY}）；</li>
 *   <li>拦 {@code PlayerModel.renderCloak(...)}，把传进去的 {@code VertexConsumer}
 *       包一层 {@link GhostAlphaConsumer}，在 {@code setColor(int,int,int,int)} 上把 alpha 乘掉 ——
 *       这样即使 {@code renderCloak} 没有颜色参数，顶点色也能带上残影 alpha。</li>
 * </ol>
 *
 * <p>披风纹理直接从 {@code PlayerSkin#capeTexture()} 取（原版 {@code CapeLayer} 自己也算过一遍），
 * 不需要额外传参。
 *
 * <p><b>★ 2026-10-22 改：{@code @Redirect} → MixinExtras {@code @WrapOperation}。</b>
 * 原因见 {@code /sdcard/DSH/MIXIN-CCE-ROOTCAUSE.md}：运行时的 MixinExtras <b>0.5.4</b>
 * 在 {@code FactoryRedirectWrapperMixinTransformer.transform:18} 把 {@code @Redirect} 的
 * {@code at} 当单值强转成 {@code AnnotationNode}，而 sponge-mixin 0.8.7 把
 * {@code Redirect.at()} 改成了 {@code At[]} —— javac 总会把数组型注解成员写成
 * {@code at=[@At(...)]}，于是<b>任何</b> {@code @Redirect} 都会让所属类 transform 时抛
 * {@code ClassCastException: ArrayList cannot be cast to AnnotationNode} → 渲染线程死亡 → 黑屏。
 * 那个 transformer 只扫 {@code @Redirect}，{@code @WrapOperation} 天然绕过。
 * <b>1.21.1 沿用这条铁律：本文件不出现任何 {@code @Redirect}。</b>
 *
 * <p>匹配不到就安静跳过（{@code require = 0}，配合 {@code defaultRequire = 1} 的教训），
 * 最坏只是「披风没半透明」，绝不会因为注入失败把游戏拖黑。
 * 非残影上下文（{@code ghostAlpha <= 0}）原样走原版调用，本体渲染一个像素都不动。
 *
 * <p>注入目标的描述符逐字符来自 {@code javap -p -s}（
 * {@code /sdcard/FCL/.minecraft/libraries/net/minecraft/client/1.21.1-20240808.144430/client-1.21.1-20240808.144430-srg.jar}）：
 * <pre>
 * CapeLayer#render(PoseStack, MultiBufferSource, int, AbstractClientPlayer, float x6)
 *   descriptor: (Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/player/AbstractClientPlayer;FFFFFF)V
 * 体内两次调用：
 *   net.minecraft.client.renderer.RenderType.entitySolid(ResourceLocation)RenderType   （invokestatic）
 *   net.minecraft.client.model.PlayerModel.renderCloak(PoseStack, VertexConsumer, int, int)   （invokevirtual）
 * </pre>
 */
@Mixin(CapeLayer.class)
public class CapeLayerMixin {

    /**
     * 披风渲染主体（{@code AbstractClientPlayer} 重载是真身，{@code Entity} 那个只是桥接方法）。
     */
    @WrapOperation(
        // 方法名与左括号之间绝对不能有冒号（javap 显示用的冒号不是描述符的一部分）
        method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/player/AbstractClientPlayer;FFFFFF)V",
        require = 0,
        at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderType;entitySolid(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/client/renderer/RenderType;")
    )
    private static RenderType cyberware$ghostCapeRenderType(ResourceLocation capeTexture, Operation<RenderType> original) {
        float alpha = AfterimageRenderer.ghostAlpha();
        if (alpha > 0.0F && alpha < 1.0F && capeTexture != null) {
            // 半透明类型：透明混合 + 背面剔除（原版 entitySolid 也剔背面，几何没变，不会翻面）
            return RenderType.entityTranslucentCull(capeTexture);
        }
        return original.call(capeTexture);
    }

    /**
     * {@code renderCloak} 是 {@code invokevirtual}，所以处理函数第一个参数是接收者 {@code PlayerModel}，
     * 后面才是 4 个实参 + {@code Operation}
     * （依据 MixinExtras 的 {@code getEffectiveArgTypes}：INVOKEINTERFACE/VIRTUAL 会把
     * owner 类型插到 args[0]，INVOKESTATIC 则不插）。
     */
    @WrapOperation(
        method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/player/AbstractClientPlayer;FFFFFF)V",
        require = 0,
        at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/model/PlayerModel;renderCloak(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;II)V")
    )
    @SuppressWarnings("rawtypes")
    private static void cyberware$ghostCapeColor(
            PlayerModel model,
            PoseStack poseStack,
            VertexConsumer consumer,
            int lightCoords,
            int overlayCoords,
            Operation<Void> original) {
        float alpha = AfterimageRenderer.ghostAlpha();
        if (alpha > 0.0F && alpha < 1.0F) {
            // 顶点色带 alpha：renderCloak 写死 -1，这里在 setColor 上乘掉
            original.call(model, poseStack, new GhostAlphaConsumer(consumer, alpha), lightCoords, overlayCoords);
            return;
        }
        // 非残影上下文：原样走原版调用（就是被包住的那次调用本身）
        original.call(model, poseStack, consumer, lightCoords, overlayCoords);
    }

    /**
     * 只改写顶点色的 {@link VertexConsumer} 包装。
     *
     * <p>为什么需要它：1.21.1 的 {@code PlayerModel#renderCloak} 只有 4 参数、顶点色恒为
     * {@code -1}（{@code setColor(-1)} → 由接口默认方法拆成 {@code setColor(255,255,255,255)}），
     * 没有任何地方能把 alpha 传进去。{@code ModelPart.Cube#compile} 最终是通过
     * {@code VertexConsumer.addVertex(FFF I FF II FFF)} 这个<b>接口默认方法</b>写顶点的，
     * 它内部调 {@code this.setColor(int)} → 默认实现再调 {@code setColor(int,int,int,int)}，
     * 所以只要覆写 4 参 {@code setColor}，顶点色一定会经过我们。
     *
     * <p>其余方法一律原样转发（{@code addVertex}/{@code setUv}/{@code setNormal} 返回 {@code this}
     * 而不是 {@code delegate}，保证链式调用继续经过包装）。
     */
    static final class GhostAlphaConsumer implements VertexConsumer {

        private final VertexConsumer delegate;
        private final float alpha;

        GhostAlphaConsumer(VertexConsumer delegate, float alpha) {
            this.delegate = delegate;
            this.alpha = Math.max(0.0F, Math.min(1.0F, alpha));
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            this.delegate.addVertex(x, y, z);
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            int scaled = Math.round(alpha * this.alpha);
            this.delegate.setColor(red, green, blue, Math.max(0, Math.min(255, scaled)));
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            this.delegate.setUv(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            this.delegate.setUv1(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            this.delegate.setUv2(u, v);
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            this.delegate.setNormal(x, y, z);
            return this;
        }
    }
}
