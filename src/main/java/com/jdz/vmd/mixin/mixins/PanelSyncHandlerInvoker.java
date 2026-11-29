package com.jdz.vmd.mixin.mixins;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import com.cleanroommc.modularui.value.sync.PanelSyncHandler;

/**
 * 暴露 MUI2 {@link PanelSyncHandler} 的私有 {@code disposePanel()}（private void 无参，运行时 2.3.92 已核实）。
 * 动机：公开 API deleteCachedPanel 在面板仍打开时空操作，无法满足"关闭后强制丢弃弹窗缓存"的刷新流程。
 */
@Mixin(value = PanelSyncHandler.class, remap = false)
public interface PanelSyncHandlerInvoker {

    /** 调用私有 disposePanel()：清空 panelName/syncManager/openedPanel 缓存。 */
    @Invoker("disposePanel")
    void invokeDisposePanel();
}
