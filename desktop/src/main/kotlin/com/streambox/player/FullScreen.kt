package com.streambox.player

import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinUser
import java.awt.Window

/** Fits the window to its monitor exactly. Java's own sizes are rounded, which can leave a thin line at the edge. */
internal fun fillScreen(window: Window) {
    if (MAC) return // Asked for when the window is made.
    if (!WINDOWS) return linuxFullScreen(window)
    val user = User32.INSTANCE
    val handle = HWND(Native.getComponentPointer(window))
    val monitor = WinUser.MONITORINFO()
    if (!user.GetMonitorInfo(user.MonitorFromWindow(handle, WinUser.MONITOR_DEFAULTTONEAREST), monitor).booleanValue()) return
    val r = monitor.rcMonitor
    user.SetWindowPos(handle, null, r.left, r.top, r.right - r.left, r.bottom - r.top, WinUser.SWP_NOZORDER or WinUser.SWP_NOACTIVATE)
}
