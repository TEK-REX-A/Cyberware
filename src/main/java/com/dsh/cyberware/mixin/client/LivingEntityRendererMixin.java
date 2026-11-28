package com.dsh.cyberware.mixin.client;

import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import org.spongepowered.asm.mixin.Mixin;

/**
 * <b>本类在 1.21.1 上已经不再注入任何东西</b>（保留空占位，见下）。
 *
 * <h2>它原本在做什么（26.1.2 / Fabric）</h2>
 * <ol>
 *   <li>{@code @Inject(method = "submit(...)", at = @At("HEAD"))} ——
 *       在 {@code LivingEntityRenderer#submit} 开头调
 *       {@code AfterimageRenderer.onSubmit(state, poseStack, collector, renderer, partialTick)}
 *       画斯安威斯坦（时间减速）残影；</li>
 *   <li>{@code @Inject(method = "submit(...)", at = @At("RETURN"))} ——
 *       结尾调 {@code OverclockWireframe.onSubmitPost(...)} 画超频生物荧光轮廓；</li>
 *   <li>{@code partialTick} 用 {@code Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false)} 取，
 *       两段都包在 {@code try/catch(Throwable)} 里、异常只记一次日志
 *       （渲染线程抛异常 = 当场崩客户端，装饰性功能不该让玩家买单）。</li>
 * </ol>
 * 类注释当年写明：它本身就是「Fabric 版 {@code RenderLivingEvent} 的替代品」，
 * 另有一条注释说 {@code ClientTimeDilation.onSubmit} 是<b>故意不复活</b>的死代码。
 *
 * <h2>1.21.1 改为：彻底不需要它（不是「迁不过去」，是「已经有官方入口」）</h2>
 * <ul>
 *   <li>1.21.1 的 {@code LivingEntityRenderer} <b>没有</b> {@code submit(...)} 这个方法，
 *       也没有 {@code RenderState} / {@code SubmitNodeCollector} 体系 —— 注入目标不存在；</li>
 *   <li>真正的原因是：{@code AfterimageRenderer} 与 {@code OverclockWireframe} 这两份功能
 *       <b>已经按 NeoForge 事件迁完了</b>：
 *       <ul>
 *         <li>{@code client/AfterimageRenderer.java} 的入口是
 *             {@code public static void onRenderLiving(RenderLivingEvent.Pre<?,?>) }（文件内注释第 118 行附近），
 *             已无 {@code onSubmit}；</li>
 *         <li>{@code client/OverclockWireframe.java} 的入口是
 *             {@code public static void onRenderLiving(RenderLivingEvent.Post<?,?>) }（第 75 行），
 *             已无 {@code onSubmitPost}；</li>
 *         <li>两者都在 {@code client/CyberwareClient.java}（第 42、51 行附近）注册到 NeoForge 事件总线。</li>
 *       </ul>
 *   </li>
 * </ul>
 * 也就是说：本类当年替代的那个事件，1.21.1 里<b>原生就有</b>。
 *
 * <p><b>为什么不干脆删掉这个文件：</b>{@code cyberware.mixins.json} 里仍然登记着本类名，
 * 删文件会让 mixin 配置指向不存在的类（启动直接报错）。所以保留一个<b>没有任何注入</b>的
 * {@code @Mixin} 类——Mixin 对它只做一次空合并，零副作用。
 *
 * <p><b>为什么绝不能照原样把注入「修好」：</b>如果在这里再手工触发一次 {@code RenderLivingEvent}
 * （或直接调那两个 {@code onRenderLiving}），而事件总线上已经注册过一遍，结果就是
 * <b>同一帧残影/轮廓画两遍</b>——alpha 叠加后残影变实、轮廓发白，比不修更糟。
 *
 * <p>此文件<b>不含</b>任何 {@code @Inject} / {@code @Redirect} / {@code @WrapOperation}，
 * 因此不存在「描述符写错导致静默不注入」的风险；也没有留下 {@code require} 相关的坑。
 * {@code ClientTimeDilation.onSubmit}（以及它对应的 26.x 入口）继续保持不复活。
 */
@Mixin(LivingEntityRenderer.class)
public class LivingEntityRendererMixin {
    // 故意为空：功能已由 NeoForge RenderLivingEvent.Pre / Post 接管（见上方类注释）。
    // 若将来确实需要在 render 内部插一手，1.21.1 的正确入口是
    // render(T, float entityYaw, float partialTicks, PoseStack, MultiBufferSource, int packedLight)
    // —— 但请先确认它不会与已注册的 RenderLivingEvent 重复触发。
}
