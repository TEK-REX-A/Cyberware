package com.dsh.cyberware.client;

import com.dsh.cyberware.Cyberware;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/**
 * 圆角 SDF 着色器管线 —— <b>1.21.1 上暂未移植</b>（本类只剩「不可用」这个结论，
 * 真圆角由 {@link StationPaint} 的 32×32 贴图九宫格承担，那是完整可用的实现）。
 *
 * <h3>为什么 26.1.2 的写法在 1.21.1 一行都留不下</h3>
 * 26.x 用的是新的「渲染管线」体系：{@code com.mojang.blaze3d.pipeline.RenderPipeline} /
 * {@code BlendFunction} / {@code ColorTargetState} / {@code UniformType} +
 * {@code RenderPipeline.builder().withShaderDefine(...)}，再配合
 * {@code GuiGraphics#blit(RenderPipeline, ...)} 这个带 color 的重载。
 * 这几样在 <b>1.21.1 全部不存在</b>（javap 核实：1.21.1 的 {@code GuiGraphics} 只有
 * {@code blit(ResourceLocation, ...)}；{@code com.mojang.blaze3d.pipeline} 包里只有
 * RenderTarget / RenderCall 之类，没有 RenderPipeline）。
 *
 * <h3>移植到 1.21.1 需要的活（留给后续，别硬猜）</h3>
 * <ol>
 *   <li>shader 文件要换成 1.21.1 的 core shader 格式（26.x 的 .vsh/.fsh 走 DynamicTransforms UBO，
 *       1.21.1 的 GUI 通道只有 ModelViewMat / ProjMat / ColorModulator 那套 uniform），
 *       现在 {@code assets/cyberware/shaders/core/cyber_round.vsh|.fsh} 是 26.x 格式，直接用会编译失败；</li>
 *   <li>在 {@code RegisterShadersEvent}（NeoForge）里注册 {@code ShaderInstance}；</li>
 *   <li>用 {@code RenderType.create(name, DefaultVertexFormat.POSITION_TEX_COLOR, QUADS, bufSize,
 *       false, false, RenderType.CompositeState.builder()...setShaderState(new ShaderStateShard(supplier))
 *       .setTextureState(new TextureStateShard(WHITE, false, false))
 *       .setTransparencyState(TRANSLUCENT_TRANSPARENCY).createCompositeState(false))} 造一条 RenderType；</li>
 *   <li>自己在 {@code Tesselator}/{@code BufferBuilder} 里画 quad（GUI 里要先 {@code g.flush()}，
 *       画完再恢复 GUI 的 shader/texture 状态），因为 1.21.1 没有「带自定义 RenderType 的 blit」。</li>
 * </ol>
 * 这套东西要动 assets 且必须实机验，属于「需要重新设计渲染」那一类，本轮只保留接口、不硬写。
 *
 * <p><b>因此 {@link #draw} 永远返回 false</b> → {@link StationPaint} 走它的 ② 号兜底
 * （32×32 圆角贴图九宫格：角切片降采样，弧仍然顺），界面观感与 v0.5.4 之后一致，
 * 不会白底、不会棋盘格、不会崩渲染线程。
 *
 * <p>⚠ 静态初始化顺序的教训（26.x 时代的血泪，移植时别忘）：
 * 日志开关 {@link #LOGGED} 必须声明在其它静态字段之前，catch 里要用它，
 * 且 catch 里必须 {@code printStackTrace()}，别再让异常消失。
 */
final class RoundPipelines {

    /** 日志开关：必须在所有静态字段之前初始化。 */
    private static final AtomicBoolean LOGGED = new AtomicBoolean(false);

    /** 只借 UV 用，不采样颜色（纯白 1×1）——移植时要用。 */
    private static final ResourceLocation WHITE =
            ResourceLocation.fromNamespaceAndPath(Cyberware.MODID, "textures/gui/white1.png");

    /** shader 路径：文件在 assets/cyberware/shaders/core/cyber_round.vsh|.fsh（26.x 格式，需重写）。 */
    private static final ResourceLocation SHADER =
            ResourceLocation.fromNamespaceAndPath(Cyberware.MODID, "core/cyber_round");

    /** 着色器通道是否可用：1.21.1 上固定为 false，直到上面的移植清单做完。 */
    private static final boolean AVAILABLE = false;

    /** 半径档位（移植时给 withShaderDefine("CY_RADIUS", r) 用；现在只用来写日志）。 */
    private static final float[] RADIUS_STEPS = {2.0F, 4.0F, 8.0F, 16.0F, 32.0F};

    private RoundPipelines() {
    }

    /** 诊断用：拿到管线与可用性的快照。 */
    static String describe() {
        return "available=" + AVAILABLE + "（1.21.1：SDF 管线未移植，走贴图九宫格）";
    }

    static boolean isAvailable() {
        return AVAILABLE;
    }

    /**
     * 画一个圆角矩形。
     *
     * @return 恒为 {@code false}（1.21.1 未移植 SDF 管线）→ 调用方走 {@link StationPaint} 的贴图实现
     */
    static boolean draw(GuiGraphics g, int x, int y, int w, int h, int radius, int color,
                        boolean stroke) {
        if (LOGGED.compareAndSet(false, true)) {
            System.out.println("[cyberware] 1.21.1 未移植圆角 SDF 管线（shader=" + SHADER
                    + " white=" + WHITE + " 半径档位=" + RADIUS_STEPS.length
                    + "），圆角改用贴图九宫格：" + (stroke ? "描边" : "填充")
                    + " x=" + x + " y=" + y + " " + w + "x" + h + " r=" + radius);
        }
        return false;
    }
}
