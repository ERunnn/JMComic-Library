"""JMshuku 桌面版入口。

双击 exe 会开一个独立窗口（Edge WebView2 内核），不弹浏览器。
加 --browser 参数可以退回用系统浏览器打开。
"""
import argparse
import os
import sys
import tempfile
import traceback


def _report(exc_text: str):
    """无控制台时崩溃会完全静默，至少留日志 + 弹框。"""
    path = os.path.join(tempfile.gettempdir(), 'jmlib-error.log')
    try:
        with open(path, 'a', encoding='utf-8') as f:
            f.write(exc_text + '\n' + '-' * 60 + '\n')
    except OSError:
        pass
    try:
        import ctypes
        ctypes.windll.user32.MessageBoxW(
            None,
            f'启动失败：\n\n{exc_text[-600:]}\n\n完整日志：{path}',
            'JMshuku', 0x10,
        )
    except Exception:
        pass


def parse_args(argv):
    ap = argparse.ArgumentParser(prog='JMshuku')
    ap.add_argument('--port', type=int, default=8765, help='本地服务端口')
    ap.add_argument('--library', help='书库目录，默认是 exe 同级的 downloads')
    ap.add_argument('--option', help='jmcomic 配置文件，默认是 exe 同级的 option.yml')
    ap.add_argument('--browser', action='store_true', help='用系统浏览器打开，不建独立窗口')
    return ap.parse_args(argv)


def _keep_alive():
    import time
    while True:
        time.sleep(3600)


class _Api:
    """暴露给前端的原生能力。目前只有一个：选文件夹。"""

    def pick_folder(self, current=''):
        try:
            import webview
        except Exception:
            return ''
        try:
            wins = webview.windows
            if not wins:
                return ''
            cur = str(current or '').strip()
            result = wins[0].create_file_dialog(
                webview.FOLDER_DIALOG,
                directory=cur if cur and os.path.isdir(cur) else '',
                allow_multiple=False,
            )
        except Exception:
            return ''
        if not result:
            return ''
        if isinstance(result, (list, tuple)):
            return str(result[0]) if result else ''
        return str(result)


def _screen_work_area():
    """取主屏工作区（不含任务栏），失败返回 None。"""
    try:
        import ctypes
        from ctypes import wintypes
        r = wintypes.RECT()
        # SPI_GETWORKAREA = 0x0030
        if ctypes.windll.user32.SystemParametersInfoW(0x0030, 0, ctypes.byref(r), 0):
            return r.left, r.top, r.right, r.bottom
    except Exception:
        pass
    return None


def _center_xy(width: int, height: int):
    """算出居中坐标。创建窗口时直接传，比开完再搬稳。"""
    area = _screen_work_area()
    if not area:
        return None, None
    left, top, right, bottom = area
    sw, sh = right - left, bottom - top
    return (left + max(0, (sw - width) // 2),
            top + max(0, (sh - height) // 2))


def _center_window(w):
    """兜底：万一创建时的坐标没生效，开完再搬一次。

    注意要等窗体拿到真实尺寸——刚建好时 Width/Height 还可能是默认值，
    这时候算出来的位置会偏。
    """
    try:
        import System.Windows.Forms as WinForms
        form = w.native
        area = WinForms.Screen.PrimaryScreen.WorkingArea
        if form.WindowState != WinForms.FormWindowState.Normal:
            form.WindowState = WinForms.FormWindowState.Normal
        form.StartPosition = WinForms.FormStartPosition.Manual
        form.Location = WinForms.Point(
            area.X + max(0, (area.Width - form.Width) // 2),
            area.Y + max(0, (area.Height - form.Height) // 2),
        )
    except Exception:
        pass


def _dark_frame_worker(title: str, tries: int = 40):
    """把窗口外框钉成黑色：不跟系统主题走，浅色系统下也是黑标题栏。

    Win10 1809+ 用 DWMWA_USE_IMMERSIVE_DARK_MODE（20，旧版是 19）；
    Win11 22621+ 再用 CAPTION_COLOR(35) / BORDER_COLOR(34) 直接刷成纯黑。

    两点经验：
    - 同名顶层窗口不止一个（WebView 宿主、隐藏的 Form 都可能是），所以枚举全部
      匹配的 hwnd 一起刷，不能只 FindWindow 抓第一个；
    - WinForms 显示窗口时会重画非客户区，所以建出来之后要补刷几次。
    """
    import ctypes
    import time
    from ctypes import wintypes

    user32 = ctypes.windll.user32
    try:
        dwm = ctypes.windll.dwmapi
    except OSError:
        return []

    dwm.DwmSetWindowAttribute.argtypes = [wintypes.HWND, ctypes.c_uint,
                                          ctypes.c_void_p, ctypes.c_uint]
    dwm.DwmSetWindowAttribute.restype = ctypes.c_long
    user32.GetWindowTextLengthW.argtypes = [wintypes.HWND]
    user32.GetWindowTextLengthW.restype = ctypes.c_int
    user32.GetWindowTextW.argtypes = [wintypes.HWND, wintypes.LPWSTR, ctypes.c_int]
    user32.GetWindowTextW.restype = ctypes.c_int
    user32.EnumWindows.argtypes = [ctypes.c_void_p, wintypes.LPARAM]
    user32.EnumWindows.restype = wintypes.BOOL

    one = ctypes.c_int(1)
    zero = ctypes.c_int(0)      # COLORREF = 0x00BBGGRR，全黑就是 0

    def paint(hwnd) -> bool:
        ok = False
        for attr in (20, 19):
            if dwm.DwmSetWindowAttribute(hwnd, attr, ctypes.byref(one), 4) == 0:
                ok = True
        for attr in (35, 34):
            if dwm.DwmSetWindowAttribute(hwnd, attr, ctypes.byref(zero), 4) == 0:
                ok = True
        return ok

    def find_all():
        found = []
        proc = ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, wintypes.LPARAM)

        def _cb(hwnd, _):
            n = user32.GetWindowTextLengthW(hwnd)
            if n > 0:
                buf = ctypes.create_unicode_buffer(n + 2)
                user32.GetWindowTextW(hwnd, buf, n + 2)
                if buf.value.strip() == title:
                    found.append(hwnd)
            return True

        cb = proc(_cb)
        user32.EnumWindows(cb, 0)
        return found

    hwnds = []
    for _ in range(tries):
        hwnds = find_all()
        if hwnds and all(paint(h) for h in hwnds):
            break
        time.sleep(0.25)

    for delay in (0.4, 1.2, 2.6, 5.0):
        time.sleep(delay)
        for h in find_all():
            paint(h)
    return hwnds


def main():
    args = parse_args(sys.argv[1:])

    from jmlib import server

    library = args.library or os.path.join(server.APP_DIR, 'downloads')
    option = args.option or os.path.join(server.APP_DIR, 'option.yml')
    url = f'http://127.0.0.1:{args.port}'

    # 已有实例在跑就复用它，只开窗口
    if not server.port_in_use(args.port):
        srv = server.build_server(args.port, library, option)
        server.serve_in_thread(srv)

    if args.browser:
        import webbrowser
        webbrowser.open(url)
        _keep_alive()

    try:
        import webview
    except Exception:
        # 没有 WebView2 运行时，退回系统浏览器，至少能用
        import webbrowser
        webbrowser.open(url)
        _keep_alive()

    WIN_W, WIN_H = 1320, 880
    cx, cy = _center_xy(WIN_W, WIN_H)

    window = webview.create_window(
        'JMshuku', url,
        width=WIN_W, height=WIN_H,
        x=cx, y=cy,
        min_size=(940, 620),
        text_select=True,
        background_color='#000000',
        js_api=_Api(),
    )

    def _after_start(w):
        """GUI 起来之后才能碰到原生窗口。"""
        # 窗口显示后再兜底居中一次（尺寸这时才确定）
        try:
            import time
            time.sleep(0.15)
        except Exception:
            pass
        _center_window(w)
        try:
            from System.Drawing import Color  # pythonnet，pywebview 自带依赖
            w.native.BackColor = Color.Black
        except Exception:
            pass
        _dark_frame_worker('JMshuku')

    webview.start(_after_start, window)
    # 窗口关掉后结束进程（服务线程是 daemon，不主动退出会残留）
    os._exit(0)


if __name__ == '__main__':
    try:
        main()
    except SystemExit:
        raise
    except BaseException:
        _report(traceback.format_exc())
        sys.exit(1)
