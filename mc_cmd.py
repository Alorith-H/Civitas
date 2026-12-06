# -*- coding: utf-8 -*-
"""Send Minecraft chat commands only when the game window is foreground.

Before any keystrokes, force an English (non-Chinese) IME so `t` / paste / enter
are not swallowed by 中文输入法.
"""
from __future__ import annotations

import ctypes
import sys
import time
from ctypes import wintypes

import pyautogui
import pyperclip

user32 = ctypes.windll.user32
kernel32 = ctypes.windll.kernel32
imm32 = ctypes.windll.imm32

EnumWindows = user32.EnumWindows
EnumWindowsProc = ctypes.WINFUNCTYPE(ctypes.c_bool, wintypes.HWND, wintypes.LPARAM)
GetWindowTextW = user32.GetWindowTextW
GetWindowTextLengthW = user32.GetWindowTextLengthW
IsWindowVisible = user32.IsWindowVisible
GetForegroundWindow = user32.GetForegroundWindow
SetForegroundWindow = user32.SetForegroundWindow
ShowWindow = user32.ShowWindow
BringWindowToTop = user32.BringWindowToTop
GetWindowThreadProcessId = user32.GetWindowThreadProcessId
AttachThreadInput = user32.AttachThreadInput
GetWindowRect = user32.GetWindowRect
SetCursorPos = user32.SetCursorPos
mouse_event = user32.mouse_event
GetKeyboardLayout = user32.GetKeyboardLayout
LoadKeyboardLayoutW = user32.LoadKeyboardLayoutW
ActivateKeyboardLayout = user32.ActivateKeyboardLayout
PostMessageW = user32.PostMessageW

ImmGetContext = imm32.ImmGetContext
ImmReleaseContext = imm32.ImmReleaseContext
ImmGetOpenStatus = imm32.ImmGetOpenStatus
ImmSetOpenStatus = imm32.ImmSetOpenStatus
ImmGetConversionStatus = imm32.ImmGetConversionStatus
ImmNotifyIME = imm32.ImmNotifyIME

SW_RESTORE = 9
SW_SHOW = 5
MOUSEEVENTF_LEFTDOWN = 0x0002
MOUSEEVENTF_LEFTUP = 0x0004
KLF_ACTIVATE = 0x00000001
WM_INPUTLANGCHANGEREQUEST = 0x0050
INPUTLANGCHANGE_SYSCHARSET = 0x0001
LANG_CHINESE = 0x04
LANG_ENGLISH = 0x09
NI_COMPOSITIONSTR = 0x0015
CPS_CANCEL = 0x0004
IME_CMODE_NATIVE = 0x0001


def window_title(hwnd: int) -> str:
    length = GetWindowTextLengthW(hwnd)
    if length <= 0:
        return ""
    buf = ctypes.create_unicode_buffer(length + 1)
    GetWindowTextW(hwnd, buf, length + 1)
    return buf.value


def find_minecraft_hwnd() -> int | None:
    found: list[int] = []

    def callback(hwnd, _lparam):
        if not IsWindowVisible(hwnd):
            return True
        title = window_title(hwnd)
        if "Minecraft" in title or "NeoForge" in title:
            found.append(int(hwnd))
        return True

    EnumWindows(EnumWindowsProc(callback), 0)
    return found[0] if found else None


def force_foreground(hwnd: int) -> bool:
    fg = GetForegroundWindow()
    if fg == hwnd:
        return True

    current_thread = kernel32.GetCurrentThreadId()
    fg_thread = GetWindowThreadProcessId(fg, None)
    target_thread = GetWindowThreadProcessId(hwnd, None)

    attached_fg = False
    attached_target = False
    try:
        if fg_thread and fg_thread != current_thread:
            attached_fg = bool(AttachThreadInput(current_thread, fg_thread, True))
        if target_thread and target_thread != current_thread and target_thread != fg_thread:
            attached_target = bool(AttachThreadInput(current_thread, target_thread, True))

        ShowWindow(hwnd, SW_RESTORE)
        ShowWindow(hwnd, SW_SHOW)
        BringWindowToTop(hwnd)
        SetForegroundWindow(hwnd)
        time.sleep(0.35)
        return GetForegroundWindow() == hwnd
    finally:
        if attached_target:
            AttachThreadInput(current_thread, target_thread, False)
        if attached_fg:
            AttachThreadInput(current_thread, fg_thread, False)


def click_center(hwnd: int) -> None:
    rect = wintypes.RECT()
    if not GetWindowRect(hwnd, ctypes.byref(rect)):
        return
    x = (rect.left + rect.right) // 2
    y = (rect.top + rect.bottom) // 2
    SetCursorPos(x, y)
    time.sleep(0.05)
    mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, 0)
    mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, 0)


def _primary_lang(hkl: int) -> int:
    return int(hkl) & 0x3FF


def _langid(hkl: int) -> int:
    return int(hkl) & 0xFFFF


def ime_snapshot(hwnd: int) -> dict:
    thread_id = GetWindowThreadProcessId(hwnd, None)
    hkl = int(GetKeyboardLayout(thread_id))
    open_status = False
    native = False
    himc = ImmGetContext(hwnd)
    try:
        if himc:
            open_status = bool(ImmGetOpenStatus(himc))
            conversion = wintypes.DWORD()
            sentence = wintypes.DWORD()
            if ImmGetConversionStatus(himc, ctypes.byref(conversion), ctypes.byref(sentence)):
                native = bool(conversion.value & IME_CMODE_NATIVE)
    finally:
        if himc:
            ImmReleaseContext(hwnd, himc)
    return {
        "hkl": hkl,
        "langid": _langid(hkl),
        "primary": _primary_lang(hkl),
        "open": open_status,
        "native": native,
    }


def is_chinese_ime(snap: dict) -> bool:
    # zh-CN layout is fine in 英 mode (native=0). Block only 中 mode / open native IME.
    if snap["primary"] == LANG_CHINESE:
        return bool(snap["native"])
    return bool(snap["open"] and snap["native"])


def describe_ime(snap: dict) -> str:
    lang = f"0x{snap['langid']:04X}"
    layout = "中文布局" if snap["primary"] == LANG_CHINESE else "英文布局"
    mode = "中模式(拦截)" if is_chinese_ime(snap) else "英模式(可输入)"
    return (
        f"{layout}/{mode} (langid={lang}, open={int(snap['open'])}, "
        f"native={int(snap['native'])})"
    )


def _close_ime(hwnd: int) -> None:
    himc = ImmGetContext(hwnd)
    if not himc:
        return
    try:
        ImmNotifyIME(himc, NI_COMPOSITIONSTR, CPS_CANCEL, 0)
        ImmSetOpenStatus(himc, False)
    finally:
        ImmReleaseContext(hwnd, himc)


def _activate_english_layout(hwnd: int) -> None:
    english = LoadKeyboardLayoutW("00000409", KLF_ACTIVATE)
    if english:
        ActivateKeyboardLayout(english, 0)
        PostMessageW(hwnd, WM_INPUTLANGCHANGEREQUEST, INPUTLANGCHANGE_SYSCHARSET, english)


def ensure_english_ime(hwnd: int) -> None:
    """Refuse to type while 中文输入法 is active; switch to English first."""
    snap = ime_snapshot(hwnd)
    print(f"IME before: {describe_ime(snap)}", flush=True)
    if not is_chinese_ime(snap):
        return

    # 1) Close composition / IME open status.
    _close_ime(hwnd)
    time.sleep(0.1)

    # 2) Switch keyboard layout to en-US.
    _activate_english_layout(hwnd)
    time.sleep(0.15)

    # 3) Microsoft Pinyin etc.: Shift toggles 中/英 without changing layout.
    snap = ime_snapshot(hwnd)
    if is_chinese_ime(snap):
        pyautogui.press("shift")
        time.sleep(0.2)
        _close_ime(hwnd)
        time.sleep(0.1)

    snap = ime_snapshot(hwnd)
    print(f"IME after:  {describe_ime(snap)}", flush=True)
    if is_chinese_ime(snap):
        raise RuntimeError(
            "当前仍是中文输入法，已中止发送指令，避免把按键打成拼音/汉字。"
            "请手动切到英文（Shift 或 En）后再重试。"
        )


def click_resume(hwnd: int) -> None:
    """Click the pause-menu 'Back to game' area without pressing Escape.

    Escape toggles pause and freezes the integrated server, which drops chat
    commands. Only click the resume button in case we are already paused.
    """
    rect = wintypes.RECT()
    GetWindowRect(hwnd, ctypes.byref(rect))
    cx = (rect.left + rect.right) // 2
    cy = rect.top + int((rect.bottom - rect.top) * 0.42)
    SetCursorPos(cx, cy)
    time.sleep(0.05)
    mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, 0)
    mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, 0)
    time.sleep(0.35)


def ensure_game_focus(hwnd: int) -> None:
    if not force_foreground(hwnd):
        raise RuntimeError(
            f"无法把 Minecraft 置于前台 (hwnd={hwnd}, fg={GetForegroundWindow()}). "
            "请先点一下游戏窗口再重试，避免把按键打进 Cursor。"
        )
    title = window_title(hwnd)
    if "单人游戏" not in title and "Multiplayer" not in title:
        print(f"warning: window title is {title!r}", flush=True)

    click_center(hwnd)
    time.sleep(0.2)
    ensure_english_ime(hwnd)
    click_resume(hwnd)
    if not force_foreground(hwnd):
        raise RuntimeError("焦点在回到游戏点击后丢失")
    if GetForegroundWindow() != hwnd:
        raise RuntimeError("回到游戏后焦点仍不在 Minecraft")
    # Focus/resume can restore the previous IME — check again before typing.
    ensure_english_ime(hwnd)


def send_command(hwnd: int, command: str) -> None:
    ensure_game_focus(hwnd)
    ensure_english_ime(hwnd)
    pyautogui.press("t")
    time.sleep(0.55)
    if GetForegroundWindow() != hwnd:
        raise RuntimeError(f"打开聊天前焦点丢失，中止发送 {command!r}")
    ensure_english_ime(hwnd)
    pyperclip.copy(command)
    time.sleep(0.1)
    pyautogui.hotkey("ctrl", "v")
    time.sleep(0.35)
    if GetForegroundWindow() != hwnd:
        raise RuntimeError(f"粘贴后焦点丢失，中止发送 {command!r}")
    pyautogui.press("enter")
    time.sleep(1.2)
    print(f"sent to Minecraft: {command}", flush=True)


def main() -> int:
    commands = sys.argv[1:]
    if not commands:
        print("usage: python mc_cmd.py /civitas status ...", flush=True)
        return 2
    hwnd = find_minecraft_hwnd()
    if not hwnd:
        print("Minecraft window not found", flush=True)
        return 1
    print(f"Minecraft hwnd={hwnd} title={window_title(hwnd)!r}", flush=True)
    for command in commands:
        send_command(hwnd, command)
        time.sleep(0.8)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
