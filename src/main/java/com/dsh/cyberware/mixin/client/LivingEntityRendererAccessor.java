package com.dsh.cyberware.mixin.client;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.List;

/**
 * 把 {@link LivingEntityRenderer} 的三个<b>本来碰不到</b>的东西暴露出来，
 * 供残影（{@code AfterimageRenderer}）按原版顺序复刻一次「立起来 → 转朝向 → 摆姿势 → 画图层」。
 *
 * <p>必须复刻的三件事，顺序不能乱（见 {@code LivingEntityRenderer#render} 的字节码，
 * {@code javap -p -c} 核对于 1.21.1 srg jar）：
 * <ol>
 *   <li>{@code setupRotations(entity, poseStack, ageInTicks, bodyRot, partialTick, scale)} ——
 *       死亡姿态 / 骑乘 / 潜行 / 旋转体（倒立就是靠它），少一次全都不对；</li>
 *   <li>{@code poseStack.scale(-1,-1,1)} 再 {@code scale(entity, poseStack, partialTick)} ——
 *       模型空间是 y 向下、朝向 +z，漏了这一步模型会翻面或比例错；</li>
 *   <li>遍历 {@code layers} 逐个 {@code render(...)} —— 不画图层就是「裸体」：
 *       护甲、披风、手持物品全没有。</li>
 * </ol>
 * 原版 {@code render} 里的真实调用点（偏移量来自 {@code javap -p -c}）：
 * <pre>
 *  316: fstore 12                        // bob = getBob(entity, partialTick)
 *  329: setupRotations(LivingEntity;PoseStack;FFFF)V   // (entity, poseStack, bob, bodyRot, partialTick, scale)
 *  332-339: poseStack.scale(-1,-1,1)
 *  347: scale(LivingEntity;PoseStack;F)V               // (entity, poseStack, partialTick)
 *  352: poseStack.translate(0, -1.501, 0)
 * </pre>
 *
 * <h2>1.21.1 改为（26.x 的 RenderState 体系整类不存在）</h2>
 * <ul>
 *   <li>26.x：{@code @Invoker("setupRotations") void cyberware$setupRotations(LivingEntityRenderState, PoseStack, float bodyRot, float scale)}
 *       → <b>1.21.1</b>：{@code setupRotations(LivingEntity, PoseStack, float, float, float, float)}，
 *       现在<b>接收实体本身</b>，且<b>多两个 float</b>（ageInTicks、partialTick），必须一条不差。</li>
 *   <li>26.x：{@code @Invoker("scale") void cyberware$scale(LivingEntityRenderState, PoseStack)}
 *       → <b>1.21.1</b>：{@code scale(LivingEntity, PoseStack, float partialTick)}。</li>
 *   <li>26.x：{@code @Accessor("layers") List<RenderLayer<LivingEntityRenderState, ?>>}
 *       → <b>1.21.1</b>：{@code List<RenderLayer<LivingEntity, ?>>}（{@code RenderLayer} 的泛型上界是
 *       {@code Entity}、模型是 {@code EntityModel<T>}，通配符 {@code ?} 吸收模型类型）。</li>
 * </ul>
 *
 * <p>描述符逐字符来自 {@code javap -p -s}（
 * {@code /sdcard/FCL/.minecraft/libraries/net/minecraft/client/1.21.1-20240808.144430/client-1.21.1-20240808.144430-srg.jar}）：
 * <pre>
 * protected void setupRotations(T, PoseStack, float, float, float, float);
 *   descriptor: (Lnet/minecraft/world/entity/LivingEntity;Lcom/mojang/blaze3d/vertex/PoseStack;FFFF)V
 * protected void scale(T, PoseStack, float);
 *   descriptor: (Lnet/minecraft/world/entity/LivingEntity;Lcom/mojang/blaze3d/vertex/PoseStack;F)V
 * protected final java.util.List&lt;RenderLayer&lt;T, M&gt;&gt; layers;
 * </pre>
 *
 * <p><b>当前状态</b>：{@code AfterimageRenderer} / {@code OverclockWireframe} 暂时走
 * {@code EntityRenderHooks}（MethodHandle 反射）走同一套语义；本接口是<b>类型安全的等价物</b>，
 * 留着以便把反射换成直接调用（反射在字段/方法被重混淆或版本上调时会静默失效）。
 * 两个 {@code @Invoker} 的目标都是 {@code protected} 方法，接口注入后由 Mixin 生成桥接，不需要 AT。
 */
@Mixin(LivingEntityRenderer.class)
public interface LivingEntityRendererAccessor {

    /**
     * 复刻 {@code setupRotations}（死亡姿态/骑乘/潜行/旋转体）。
     *
     * @param entity      正在画的那只生物（1.21.1 直接传实体，不再是 RenderState）
     * @param poseStack   当前姿势栈
     * @param ageInTicks  原版传的是 {@code getBob(entity, partialTick)} 的结果
     * @param bodyRot     身体朝向（度）
     * @param partialTick 帧插值
     * @param scale       原版传 1.0F（骑乘旋转体时会被它改）
     */
    @Invoker("setupRotations")
    void cyberware$setupRotations(LivingEntity entity, PoseStack poseStack,
                                  float ageInTicks, float bodyRot, float partialTick, float scale);

    /**
     * 复刻 {@code scale}（幼年体缩放、骑乘时的整体缩放等）。
     * 调用前必须先 {@code poseStack.scale(-1,-1,1)}，与 {@code setupRotations} 之间不能插别的东西。
     */
    @Invoker("scale")
    void cyberware$scale(LivingEntity entity, PoseStack poseStack, float partialTick);

    /**
     * 渲染图层（护甲、披风、手持物品……）。{@code protected final} 字段，只能靠 accessor 读。
     *
     * <p>只用 {@code instanceof} 判断 + 调 {@code render(...)}，不写入这个 {@code List}
     * （原版在 {@code buildRenderers} 之后不会再改它，写进去会影响本体渲染）。
     */
    @Accessor("layers")
    List<RenderLayer<LivingEntity, ?>> cyberware$layers();
}
