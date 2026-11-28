package com.dsh.cyberware.mixin.client;

import com.dsh.cyberware.client.AfterimageRenderer;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FastColor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 让**护甲**跟着残影一起半透明 + 让**盔甲纹饰（trim）**一起半透明。
 *
 * <p>问题出在渲染类型：主模型走我们指定的半透明类型（吃 alpha），
 * 护甲走的却是 {@code RenderType.armorCutoutNoCull} —— <b>镂空</b>类型
 * （{@code NO_TRANSPARENCY}，alpha 只有 0/1 两档），给多少透明度都当不透明处理。
 * 所以「身体透、盔甲实」，整体看着像没生效。
 *
 * <h2>1.21.1 改为（26.x 的目标类整类不存在）</h2>
 * 26.x 的 {@code EquipmentLayerRenderer} / {@code EquipmentClientInfo} /
 * {@code RenderTypes.armorTranslucent} / {@code submitModel} 在 1.21.1 <b>一个都没有</b>。
 * 1.21.1 的等价物是 {@code HumanoidArmorLayer}，它的渲染链是：
 * <pre>
 * render(PoseStack, MultiBufferSource, int, T, float x6)
 *   └─ renderArmorPiece(PoseStack, MultiBufferSource, T, EquipmentSlot, int, A)      ← 私有
 *        ├─ renderModel(PoseStack, MultiBufferSource, int light, A model, int color, ResourceLocation tex)  ← 私有
 *        │     ├─ RenderType.armorCutoutNoCull(tex)              ← ① 换渲染类型
 *        │     └─ buffer.getBuffer(...) → model.renderToBuffer(...)               ← ② 顶点色乘 alpha（包 VertexConsumer）
 *        ├─ renderTrim(Holder&lt;ArmorMaterial&gt;, PoseStack, MultiBufferSource, int, ArmorTrim, A, boolean)  ← 私有
 *        │     ├─ Sheets.armorTrimsSheet(boolean)                 ← ③ 换图集渲染类型
 *        │     └─ buffer.getBuffer(...) → model.renderToBuffer(...II)             ← ④ 顶点色（4 参重载，恒 -1）
 *        └─ renderGlint(...)（附魔光效，不动）
 * </pre>
 * 所以四处注入一一对应原来的四处：
 * <ol>
 *   <li><b>①</b> 拦 {@code RenderType.armorCutoutNoCull(tex)} → 换 {@code RenderType.entityTranslucentCull(tex)}
 *       （1.21.1 没有 {@code armorTranslucent}，见下面 FIXME 注释）</li>
 *   <li><b>②</b> 拦 {@code renderModel} 里的 {@code MultiBufferSource.getBuffer(...)}，
 *       把返回的 {@code VertexConsumer} 包一层、在 {@code setColor} 上乘残影 alpha。
 *       26.x 拦的是 NeoForge 扩展点 {@code IClientItemExtensions.getArmorLayerTintColor}，
 *       1.21.1 的 {@code HumanoidArmorLayer} 里没有这个调用（染色来自染料 {@code DyedItemColor}），
 *       改在最终顶点色上乘 alpha：染料 RGB 原样保留，效果等价。</li>
 *   <li><b>③</b> 拦 {@code Sheets.armorTrimsSheet(decal)} → 换 {@code RenderType.entityTranslucentCull(Sheets.ARMOR_TRIMS_SHEET)}。
 *       纹饰走的是 {@code Sheets} 静态初始化造好的常量，跟 renderModel 里那个调用点不是同一处，
 *       所以必须单独拦返回值。</li>
 *   <li><b>④</b> 纹饰的 {@code renderToBuffer} 是 <b>4 参</b>重载（顶点色恒 -1）—— 光换渲染类型没用，
 *       顶点 alpha 还是 1.0。同样在 {@code renderTrim} 里拦 {@code getBuffer} 包顶点色。</li>
 * </ol>
 *
 * <p><b>★ 一律 {@code @WrapOperation}，不用 {@code @Redirect}。</b>
 * 2026-10-22 黑屏根因见 {@code /sdcard/DSH/MIXIN-CCE-ROOTCAUSE.md}：运行时 MixinExtras 0.5.4 的
 * {@code FactoryRedirectWrapperMixinTransformer.transform:18} 把 {@code @Redirect.at} 当单值强转
 * {@code AnnotationNode}，而 sponge-mixin 0.8.7 把它改成 {@code At[]} → 任何 {@code @Redirect}
 * 都 ClassCastException → 渲染线程死 → 黑屏。{@code @WrapOperation} 天然绕过。
 *
 * <p>所有注入都 {@code require = 0}：匹配不到就安静跳过（{@code injectors.defaultRequire = 1} 的教训），
 * 最坏情况只是「护甲没半透明」，绝不会再把游戏拖黑。
 * 只在残影渲染上下文生效（{@code ghostAlpha > 0}），本体一切照旧。
 *
 * <p>注入目标的描述符逐字符来自 {@code javap -p -s}（
 * {@code /sdcard/FCL/.minecraft/libraries/net/minecraft/client/1.21.1-20240808.144430/client-1.21.1-20240808.144430-srg.jar}）。
 */
@Mixin(HumanoidArmorLayer.class)
public class EquipmentLayerRendererMixin {

    /** {@code HumanoidArmorLayer#renderModel} 的描述符（私有方法，仍可注入） */
    private static final String RENDER_MODEL =
            "renderModel(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/model/HumanoidModel;ILnet/minecraft/resources/ResourceLocation;)V";

    /** {@code HumanoidArmorLayer#renderTrim} 的描述符（私有方法，泛型已擦除成 Holder/ArmorTrim/HumanoidModel） */
    private static final String RENDER_TRIM =
            "renderTrim(Lnet/minecraft/core/Holder;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/world/item/armortrim/ArmorTrim;Lnet/minecraft/client/model/HumanoidModel;Z)V";

    /** 诊断日志去重：每种贴图只打印一次，免得每帧 4 条刷爆日志 */
    private static final java.util.Set<String> RT_LOGGED = new java.util.HashSet<>();
    /** 诊断日志去重：纹饰顶点色只打印一次 */
    private static final java.util.concurrent.atomic.AtomicBoolean TRIM_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * ① 护甲的镂空渲染类型 → 残影上下文换成半透明版本。
     *
     * <p>FIXME-1.21.1: 1.21.1 <b>没有</b> {@code RenderTypes.armorTranslucent}（那是 26.x 才有的护甲半透明类型），
     * 这里退而用 {@code RenderType.entityTranslucentCull}。两处代价：
     * <ul>
     *   <li>丢了 {@code VIEW_OFFSET_Z_LAYERING}（原版 {@code createArmorCutoutNoCull} 里有，
     *       护甲靠它浮在皮肤上面）→ 极少数贴身护甲可能轻微 z-fighting；</li>
     *   <li>丢了 {@code PER_FACE_LIGHTING} → 护甲光照从逐面变成逐顶点，观感略软。</li>
     * </ul>
     * 两者都只在<b>残影</b>上出现（本体仍走原版类型），本体重伤没有。若将来要完美复刻，
     * 需要自建一个 {@code CompositeRenderType}（{@code RenderStateShard.NO_CULL}/
     * {@code VIEW_OFFSET_Z_LAYERING} 是 protected，得靠 AT 或自己拼 shard）。
     */
    @WrapOperation(
        // 方法名与左括号之间绝对不能有冒号（javap 显示用的冒号不是描述符的一部分）
        method = RENDER_MODEL,
        require = 0,
        at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderType;armorCutoutNoCull(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/client/renderer/RenderType;")
    )
    private static RenderType cyberware$ghostArmorRenderType(ResourceLocation texture, Operation<RenderType> original) {
        float alpha = AfterimageRenderer.ghostAlpha();
        if (alpha > 0.0F && alpha < 1.0F) {
            RenderType replaced = RenderType.entityTranslucentCull(texture);
            if (RT_LOGGED.add(texture.toString())) {
                System.out.println("[cyberware] 护甲渲染类型已替换: " + texture
                        + " | alpha=" + alpha
                        + " | 原类型=" + original.call(texture));
            }
            return replaced;
        }
        return original.call(texture);
    }

    /**
     * ② 护甲的顶点色乘上残影 alpha。
     *
     * <p><b>为什么拦 {@code MultiBufferSource.getBuffer} 而不是 {@code renderToBuffer}：</b>
     * {@code renderToBuffer} 声明在 {@code net.minecraft.client.model.Model} 上、
     * 字节码里的 owner 却是子类 {@code HumanoidModel}（{@code javap -c} 已核对）。
     * 拿子类当 owner 去写 {@code @At target} 在开发环境能匹配，但 remap 阶段
     * 目标类并不「声明」这个成员，refmap 有可能给不出映射 → 运行时<b>静默不注入</b>
     * （正是本项目 2026-10-22 踩过的坑）。{@code getBuffer} 是
     * {@code MultiBufferSource} 自己声明的接口方法，owner 与声明类一致，没有这个风险。
     *
     * <p>做法和披风那条一样：把 {@code getBuffer} 返回的 {@link VertexConsumer} 包一层，
     * 只覆写 {@code setColor(int,int,int,int)} 把 alpha 乘掉 —— 染色（染料色）的 RGB 原样保留，
     * 语义比「替换 color 实参」更准（原来的 26.x 做法是拦 NeoForge 扩展点
     * {@code IClientItemExtensions.getArmorLayerTintColor}，1.21.1 的 {@code HumanoidArmorLayer}
     * 里没有这个调用，染色来自 {@code DyedItemColor}）。
     */
    @WrapOperation(
        method = RENDER_MODEL,
        require = 0,
        at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/MultiBufferSource;getBuffer(Lnet/minecraft/client/renderer/RenderType;)Lcom/mojang/blaze3d/vertex/VertexConsumer;")
    )
    private static VertexConsumer cyberware$ghostArmorColor(
            MultiBufferSource bufferSource,
            RenderType renderType,
            Operation<VertexConsumer> original) {
        VertexConsumer consumer = original.call(bufferSource, renderType);
        float alpha = AfterimageRenderer.ghostAlpha();
        if (alpha <= 0.0F || alpha >= 1.0F) {
            return consumer;
        }
        return new ArmorAlphaConsumer(consumer, alpha);
    }

    /**
     * ③ 盔甲纹饰（armor trim）的图集类型 → 残影上下文换成半透明的那个。
     *
     * <p>纹饰走的是 {@code Sheets.armorTrimsSheet(boolean)}，它返回的是两个<b>静态常量</b>
     * （{@code ARMOR_TRIMS_SHEET_TYPE = armorCutoutNoCull(ARMOR_TRIMS_SHEET)}）——
     * 虽然也叫 armorCutoutNoCull，却是在 {@code Sheets} 的静态初始化里造好的，
     * 跟 {@code renderModel} 里那个调用点不是同一处，所以 ① 够不着它。
     */
    @WrapOperation(
        method = RENDER_TRIM,
        require = 0,
        at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/Sheets;armorTrimsSheet(Z)Lnet/minecraft/client/renderer/RenderType;")
    )
    private static RenderType cyberware$ghostTrimRenderType(boolean decal, Operation<RenderType> original) {
        float alpha = AfterimageRenderer.ghostAlpha();
        if (alpha > 0.0F && alpha < 1.0F) {
            // 同样吃图集纹理，等于「半透明版的 trim 类型」；图集位置用公开常量，不碰私有字段
            return RenderType.entityTranslucentCull(Sheets.ARMOR_TRIMS_SHEET);
        }
        return original.call(decal);
    }

    /**
     * ④ 纹饰的顶点色原本是<b>硬编码的 -1</b>（纯不透明白：{@code renderTrim} 调的是
     * {@code Model#renderToBuffer(PoseStack, VertexConsumer, int, int)} 那个 final 便捷重载，
     * 它内部再转 5 参并传 -1）—— 光换渲染类型没用，顶点 alpha 还是 1.0。
     *
     * <p>同样走 {@code getBuffer} 包一层顶点色（理由见 ②）：比「把 4 参重载改写成 5 参」稳，
     * 恰好也只覆盖 {@code renderTrim} 里唯一那次 {@code getBuffer}
     * （{@code renderGlint} 里的那次在别的方法里，注入点按方法限定，不会误伤）。
     */
    @WrapOperation(
        method = RENDER_TRIM,
        require = 0,
        at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/MultiBufferSource;getBuffer(Lnet/minecraft/client/renderer/RenderType;)Lcom/mojang/blaze3d/vertex/VertexConsumer;")
    )
    private static VertexConsumer cyberware$ghostTrimColor(
            MultiBufferSource bufferSource,
            RenderType renderType,
            Operation<VertexConsumer> original) {
        VertexConsumer consumer = original.call(bufferSource, renderType);
        float alpha = AfterimageRenderer.ghostAlpha();
        if (alpha <= 0.0F || alpha >= 1.0F) {
            return consumer;
        }
        if (TRIM_LOGGED.compareAndSet(false, true)) {
            System.out.println("[cyberware] 纹饰顶点色已乘 alpha: alpha=" + alpha);
        }
        return new ArmorAlphaConsumer(consumer, alpha);
    }

    /** 把 ARGB 的 alpha 乘进 {@code alpha}（0..1），RGB 不动 —— 保留给未来按 color 实参注入用。 */
    @SuppressWarnings("unused")
    private static int cyberware$multiplyAlpha(int color, float alpha) {
        int baseAlpha = FastColor.ARGB32.alpha(color);
        int scaled = Math.round(baseAlpha * Math.min(1.0F, alpha));
        return FastColor.ARGB32.color(
                Math.max(0, Math.min(255, scaled)),
                FastColor.ARGB32.red(color),
                FastColor.ARGB32.green(color),
                FastColor.ARGB32.blue(color));
    }

    /**
     * 只改写顶点色 alpha 的 {@link VertexConsumer} 包装（护甲主体与纹饰共用）。
     *
     * <p>为什么只需要覆写 4 参 {@code setColor}：{@code ModelPart.Cube#compile} 写顶点走的是
     * 接口默认方法 {@code addVertex(FFF I FF II FFF)}，它内部
     * {@code this.setColor(int)} → 默认实现再拆成 {@code setColor(int,int,int,int)}，
     * 所以顶点色一定经过这里（{@code javap -p -c} 核对了默认方法体）。
     *
     * <p>本包装<b>原样转发</b>其余方法；{@code addVertex}/{@code setUv}/{@code setNormal}
     * 返回 {@code this} 而不是 {@code delegate}，保证链式调用继续经过包装。
     */
    static final class ArmorAlphaConsumer implements VertexConsumer {

        private final VertexConsumer delegate;
        private final float alpha;

        ArmorAlphaConsumer(VertexConsumer delegate, float alpha) {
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
