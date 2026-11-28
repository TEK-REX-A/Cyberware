package com.dsh.cyberware.core;

import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.attachment.AttachmentType;

/**
 * Attachment 访问的编译期适配层（1.21.1 / NeoForge 21.1）。
 *
 * <p>1.21.1 的 NeoForge <b>原生</b>就有 {@code AttachmentType}：{@code Entity} 实现了
 * {@code IAttachmentHolder}，直接 {@code entity.getData(..) / setData(..) / hasData(..)}。
 * 之前那一版（Fabric 26.1.2）为了绕开「原版类编译期看不到 Fabric 注入的 default 方法」
 * 才需要这里做一次 cast —— 现在没有这个问题了，本类只保留<b>原方法名</b>作为薄封装，
 * 这样 {@code RamState / OverclockState / ShieldState / CyberwareInstallation /
 * menu.CyberwareStationService} 的调用点一行都不用动。
 *
 * <p>{@link #get} 与 NeoForge 的 {@code getExistingDataOrNull} 对齐：附件不存在时返回
 * {@code null}（<b>不创建</b>），调用方据此区分「空值」与「还没初始化」。
 */
public final class Attachments {

    private Attachments() {
    }

    /** 读附件；不存在返回 {@code null}（不创建）。 */
    public static <A> A get(Entity target, AttachmentType<A> type) {
        return target.getExistingDataOrNull(type);
    }

    /** 写附件，返回被替换掉的旧值。 */
    public static <A> A set(Entity target, AttachmentType<A> type, A value) {
        return target.setData(type, value);
    }

    /** 附件是否已经建立（区分「存了一个空值」与「从没写过」）。 */
    public static boolean has(Entity target, AttachmentType<?> type) {
        return target.hasData(type);
    }

    /**
     * 兼容旧调用点的窄化入口：所有调用点传进来的都是玩家（{@code Player} / {@code ServerPlayer}），
     * 这里统一收成 {@link Entity}。
     */
    public static Entity of(Object target) {
        return (Entity) target;
    }
}
