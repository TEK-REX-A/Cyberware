package com.dsh.cyberware.client;

import com.dsh.cyberware.Cyberware;
import com.dsh.cyberware.core.CyberwareStats;
import com.dsh.cyberware.core.ShieldState;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.client.event.RenderGuiEvent;

/**
 * 护盾 HUD —— 屏幕<b>右下角</b>一条青蓝色的细横条（主人点名要的那条）。
 *
 * <p><b>数据只读两处，客户端不自己算护盾</b>：
 * <ul>
 *   <li>{@link ShieldState#of(Player)} —— 服务端推 {@code ShieldPayload}、客户端写回<b>同一个</b>附件，
 *       这里读到的是权威镜像；</li>
 *   <li>{@link CyberwareStats#maxShield(Player)} —— 上限是<b>派生值</b>（Σ 已装义体的 shield），
 *       装卸义体后立刻跟着变，不需要服务端再推一个「上限」下来。</li>
 * </ul>
 *
 * <p><b>什么时候整条不画</b>：上限 ≤ 0（没装任何给护盾的义体）→ 直接返回，
 * 没护盾的人不该看见一条空轨道。
 *
 * <p>画法沿用 {@link VerticalBar}：半透明轨道 + 渐变填充 + 顶端高光 + 刻度，
 * 与斯安威斯坦/狂暴那两根竖条是同一套观感，只是这里躺平了。
 *
 * <p>渲染整体 try/catch：渲染线程抛异常 = 当场崩客户端，装饰性 HUD 不该让玩家买单。
 */
public final class ShieldHud {

    // ── 布局：右下角，与左下角 RAM 条（x=12 / bottomGap=22）左右对称 ──
    private static final int BAR_W = 112;
    private static final int BAR_H = 5;
    private static final int RIGHT_GAP = 12;
    private static final int BOTTOM_GAP = 22;
    /** 数字离条子上沿的间隙 */
    private static final int LABEL_GAP = 6;

    /** 轨道 / 描边 / 顶端高光：与 RAM 条同一套灰阶，HUD 才不会花花绿绿 */
    private static final int TRACK = 0x6E12161B;
    private static final int OUTLINE = 0x8C3A424C;
    private static final int TIP = 0xAAFFFFFF;

    /** 青蓝：左低 → 右高 */
    private static final int FILL_LOW = 0xC02E9BD0;
    private static final int FILL_HIGH = 0xFF7BF7FF;
    /** 低护盾 / 破盾：转红 */
    private static final int FILL_LOW_WARN = 0xC0B3221B;
    private static final int FILL_HIGH_WARN = 0xFFFF6B60;

    /** 文字：正常 / 警告 */
    private static final int TEXT = 0xD8BFE9F5;
    private static final int TEXT_WARN = 0xFFFF6B60;

    /** 低护盾阈值：比例低于它开始闪红 */
    private static final float WARN_RATIO = 0.25F;
    /** 闪红周期（毫秒） */
    private static final long WARN_PERIOD_MS = 600L;
    /** 渐变分段数（同 VerticalBar：够顺滑，又不至于每帧几百次 fill） */
    private static final int SEGMENTS = 8;

    /** 渲染异常只记一次日志（每帧回调，刷屏会拖垮日志） */
    private static final AtomicBoolean FAIL_LOGGED = new AtomicBoolean(false);

    private ShieldHud() {
    }

    /**
     * HUD 入口 —— 1.21.1 走 NeoForge 的 {@code RenderGuiEvent.Post}。
     *
     * <p>26.x 的等价物是 {@code Screen#extractRenderState(GuiGraphics, DeltaTracker)}，
     * Fabric 时代是 {@code HudElement#extractRenderState(GuiGraphics, DeltaTracker)}；
     * 1.21.1 上其它 HUD（{@code RamHud} 等）都是同一个形状：拿 {@code event.getGuiGraphics()}
     * 交给一个纯 {@code render(GuiGraphics)}，这里照办。
     *
     * <p>注册由 {@code CyberwareClient#initClient()} 负责：
     * {@code NeoForge.EVENT_BUS.addListener(ShieldHud::onRenderGui)}。
     */
    public static void onRenderGui(RenderGuiEvent.Post event) {
        try {
            GuiGraphics g = event.getGuiGraphics();
            if (g == null) {
                return;
            }
            Minecraft minecraft = Minecraft.getInstance();
            Player player = minecraft == null ? null : minecraft.player;
            if (player == null) {
                return;
            }
            double max = CyberwareStats.maxShield(player);
            if (max <= 0.0D) {
                return;                                   // 没装护盾义体：整条不出现
            }
            ShieldState state = ShieldState.of(player);
            double current = Math.max(0.0D, Math.min(max, state.current()));
            draw(g, minecraft.font, current, max, (float) (current / max));
        } catch (Throwable t) {
            if (FAIL_LOGGED.compareAndSet(false, true)) {
                Cyberware.LOGGER.warn("[cyberware] 护盾 HUD 渲染异常（已忽略，不影响游戏）", t);
            }
        }
    }

    private static void draw(GuiGraphics g, Font font,
                             double current, double max, float progress) {
        int right = g.guiWidth() - RIGHT_GAP;
        int left = right - BAR_W;
        int bottom = g.guiHeight() - BOTTOM_GAP;
        int top = bottom - BAR_H;

        // 低护盾 → 闪红（用系统毫秒，不看游戏刻：暂停时不该继续闪）
        boolean low = progress <= WARN_RATIO;
        boolean blink = low && (System.currentTimeMillis() % WARN_PERIOD_MS) < WARN_PERIOD_MS / 2L;
        int fillLow = low ? FILL_LOW_WARN : FILL_LOW;
        int fillHigh = low ? FILL_HIGH_WARN : FILL_HIGH;
        int textColor = low ? TEXT_WARN : TEXT;

        // 轨道
        g.fill(left, top, right, bottom, TRACK);

        // 填充：从左往右长
        int filled = Math.round(BAR_W * Math.max(0.0F, Math.min(1.0F, progress)));
        if (filled > 0) {
            int segments = Math.min(SEGMENTS, filled);
            for (int s = 0; s < segments; s++) {
                int x0 = left + filled * s / segments;
                int x1 = left + filled * (s + 1) / segments;
                float t = segments <= 1 ? 1.0F : (float) s / (segments - 1);
                g.fill(x0, top + 1, x1, bottom - 1, blink ? fillHigh : VerticalBar.lerp(fillLow, fillHigh, t));
            }
            // 右端高光：充能到哪亮到哪
            g.fill(left + filled - 1, top + 1, left + filled, bottom - 1, TIP);
        }

        // 25% / 50% / 75% 刻度：静止时也能看出还剩几格
        for (int i = 1; i <= 3; i++) {
            int x = left + BAR_W * i / 4;
            g.fill(x, top + 1, x + 1, bottom - 1, OUTLINE);
        }

        // 描边
        g.fill(left, top, right, top + 1, OUTLINE);
        g.fill(left, bottom - 1, right, bottom, OUTLINE);
        g.fill(left, top, left + 1, bottom, OUTLINE);
        g.fill(right - 1, top, right, bottom, OUTLINE);

        // 数字：条子上方，右对齐贴着条子的右端
        Component label = Component.literal(String.format(Locale.ROOT, "SHIELD %.0f / %.0f", current, max));
        g.drawString(font, label, right - font.width(label), top - LABEL_GAP - 8, textColor);
    }
}
