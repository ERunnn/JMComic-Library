"""JMshuku - 本地漫画书库 + 在线阅读器。

零第三方依赖，只用标准库。启动后浏览器打开 http://127.0.0.1:8765
"""
import argparse
import hashlib
import io
import json
import os
import subprocess
import sys
import tempfile
import threading
import time
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs, unquote

from . import scanner

BASE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# PyInstaller 打包后：资源在 _MEIPASS，用户数据（书库/配置）在 exe 同级目录
FROZEN = getattr(sys, 'frozen', False)
if FROZEN:
    RES_DIR = getattr(sys, '_MEIPASS', BASE)
    APP_DIR = os.path.dirname(os.path.abspath(sys.executable))
else:
    RES_DIR = BASE
    APP_DIR = BASE

WEB_DIR = os.path.join(RES_DIR, 'web')


def _cache_dir():
    """缩略图缓存目录，优先放程序目录，不可写则退回临时目录。"""
    for d in (os.path.join(APP_DIR, '.cache', 'thumbs'),
              os.path.join(tempfile.gettempdir(), 'jmlib-thumbs')):
        try:
            os.makedirs(d, exist_ok=True)
            probe = os.path.join(d, '.w')
            with open(probe, 'w') as f:
                f.write('1')
            os.remove(probe)
            return d
        except OSError:
            continue
    return tempfile.gettempdir()


THUMB_DIR = _cache_dir()

STATE = {
    'library': None,      # 书库根目录
    'option': None,       # option.yml 路径
}

JOBS = {}                 # job_id -> dict
JOBS_LOCK = threading.Lock()

SIZE_CACHE = {}           # 目录 -> (时间戳, 字节数)，避免每次进详情都递归统计
SIZE_TTL = 300


def cached_dir_size(path: str, ttl: int = SIZE_TTL) -> int:
    now = time.time()
    hit = SIZE_CACHE.get(path)
    if hit and now - hit[0] < ttl:
        return hit[1]
    n = dir_size(path)
    SIZE_CACHE[path] = (now, n)
    return n

CLIENT_LOCK = threading.Lock()
CLIENT = {'obj': None}

RANK_TIME = {'month': 'm', 'week': 'w', 'day': 't'}
RANK_NAME = {'month': '月榜', 'week': '周榜', 'day': '日榜'}

# 发现页筛选项：值对齐 jmcomic.JmMagicConstants，标签在前端展示
DISC_CATEGORIES = {
    'all': '全部', 'doujin': '同人', 'single': '单本', 'short': '短篇',
    'another': '其他', 'hanman': '韩漫', 'meiman': '美漫',
    'doujin_cosplay': '同人Cos', '3D': '3D', 'english_site': '英文',
}
DISC_ORDERS = {
    'mv': '最多观看', 'mr': '最新', 'tr': '评分',
    'tf': '最多喜欢', 'md': '最多评论', 'mp': '最多图片',
}
DISC_TIMES = {'a': '全部时间', 't': '今天', 'w': '本周', 'm': '本月'}


def get_jm_client():
    """复用一个 client：建一次要拉域名和 setting，挺慢的。"""
    with CLIENT_LOCK:
        if CLIENT['obj'] is None:
            import jmcomic
            option = jmcomic.create_option_by_file(STATE['option'])
            CLIENT['obj'] = option.new_jm_client()
        return CLIENT['obj']

MIME = {
    '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.png': 'image/png',
    '.webp': 'image/webp', '.gif': 'image/gif', '.bmp': 'image/bmp',
    '.avif': 'image/avif',
    '.html': 'text/html; charset=utf-8',
    '.css': 'text/css; charset=utf-8',
    '.js': 'application/javascript; charset=utf-8',
    '.svg': 'image/svg+xml',
    '.ico': 'image/x-icon',
}


def json_bytes(obj) -> bytes:
    return json.dumps(obj, ensure_ascii=False).encode('utf-8')


def public_album(album: dict, library: str = '') -> dict:
    """对外暴露的字段，去掉内部的文件名列表。"""
    d = {
        'uid': album['uid'],
        'title': album['title'],
        'album_id': album['album_id'],
        'chapter_count': album['chapter_count'],
        'page_count': album['page_count'],
        'mtime': album['mtime'],
    }
    # 绝对路径给前端「复制路径」用
    if library:
        d['path'] = os.path.join(library, album['dirname'])
    return d


try:
    import yaml
except Exception:  # PyYAML 是 jmcomic 的依赖，正常情况一定有
    yaml = None


# ---------------- 设置项 ----------------
# 界面上能改的 8 项，其余配置（impl/domain/dir_rule.rule 等）保留手改
SETTINGS_DEFAULT = {
    'library': '',
    'proxy_enabled': True,
    'proxy': 'http://127.0.0.1:7890',
    'thread_photo': 4,
    'thread_image': 8,
    'image_suffix': '.png',   # 空字符串 = 保留原格式
    'retry_times': 3,
    'zip_after': True,
    'api_domains': [],        # 空 = 用 jmcomic 内置域名
}

SUFFIX_CHOICES = ('', '.png', '.jpg')

# ---------------- 界面偏好 ----------------
# 跟 jmcomic 的 option.yml 分开存，避免污染下载器的配置
UI_DEFAULT = {
    'theme': 'dark',          # dark | light
    'cover': 'md',            # sm | md | lg
    'badges': True,
    'fit': 'height',          # height | width | origin
    'reader_mode': 'page',    # page | scroll
    'page_pad': 0,            # 0 | 16 | 32
    'preload': 2,             # 1 | 2 | 4
    'resume': False,
    'confirm_delete': True,
    'auto_check': True,       # 启动时自动检查追更
    'auto_download': True,    # 检查到新章节自动下载
}
UI_CHOICES = {
    'theme': ('dark', 'light'),
    'cover': ('sm', 'md', 'lg'),
    'fit': ('height', 'width', 'origin'),
    'reader_mode': ('page', 'scroll'),
}


def ui_path() -> str:
    return os.path.join(APP_DIR, 'ui.json')


def sanitize_ui(d: dict) -> dict:
    out = dict(UI_DEFAULT)
    for k in out:
        if k not in d:
            continue
        v = d[k]
        if k in UI_CHOICES:
            out[k] = v if v in UI_CHOICES[k] else UI_DEFAULT[k]
        elif k == 'page_pad':
            try:
                out[k] = int(v)
            except (TypeError, ValueError):
                out[k] = 0
            if out[k] not in (0, 16, 32):
                out[k] = 0
        elif k == 'preload':
            try:
                out[k] = int(v)
            except (TypeError, ValueError):
                out[k] = 2
            if out[k] not in (1, 2, 4):
                out[k] = 2
        else:
            out[k] = bool(v)
    return out


def load_ui() -> dict:
    try:
        with open(ui_path(), 'r', encoding='utf-8') as f:
            raw = json.load(f)
    except Exception:
        return dict(UI_DEFAULT)
    if not isinstance(raw, dict):
        return dict(UI_DEFAULT)
    return sanitize_ui(raw)


def save_ui(ui: dict) -> None:
    tmp = ui_path() + '.tmp'
    try:
        with open(tmp, 'w', encoding='utf-8') as f:
            json.dump(ui, f, ensure_ascii=False, indent=2)
        os.replace(tmp, ui_path())
    except OSError:
        pass


DEFAULT_RULE = 'Bd / [JM{Aalbum_id}]{Atitle} / {Pname}'


def _read_option(path: str) -> dict:
    if not yaml or not os.path.isfile(path):
        return {}
    try:
        with open(path, 'r', encoding='utf-8') as f:
            d = yaml.safe_load(f)
        return d if isinstance(d, dict) else {}
    except Exception:
        return {}


def load_settings(path: str) -> dict:
    """把 option.yml 摊平成界面用的 8 个字段。代理默认开。"""
    d = _read_option(path)
    s = dict(SETTINGS_DEFAULT)

    dir_rule = d.get('dir_rule') or {}
    if dir_rule.get('base_dir'):
        s['library'] = str(dir_rule['base_dir'])

    dl = d.get('download') or {}
    th = dl.get('threading') or {}
    try:
        if th.get('photo'):
            s['thread_photo'] = int(th['photo'])
        if th.get('image'):
            s['thread_image'] = int(th['image'])
        if dl.get('retry_times'):
            s['retry_times'] = int(dl['retry_times'])
    except (TypeError, ValueError):
        pass

    img = dl.get('image') or {}
    suffix = img.get('suffix')
    s['image_suffix'] = str(suffix) if suffix else ''

    cli = d.get('client') or {}
    pm = (cli.get('postman') or {}).get('meta_data') or {}
    proxies = pm.get('proxies')
    if proxies:
        s['proxy_enabled'] = True
        if isinstance(proxies, dict):
            s['proxy'] = str(proxies.get('http') or proxies.get('https') or s['proxy'])
        else:
            s['proxy'] = str(proxies)
    # 配置里没代理时保持默认开（用户要求代理默认开）

    # API 域名：可能是 list、多行字符串，或 {retry_times, api: [...]} 这样的 dict
    dom = cli.get('domain')
    if isinstance(dom, dict):
        raw = dom.get('api')
        if isinstance(raw, list):
            s['api_domains'] = [str(x).strip() for x in raw if str(x).strip()]
        elif isinstance(raw, str):
            s['api_domains'] = [x.strip() for x in raw.splitlines() if x.strip()]
    elif isinstance(dom, list):
        s['api_domains'] = [str(x).strip() for x in dom if str(x).strip()]
    elif isinstance(dom, str):
        s['api_domains'] = [x.strip() for x in dom.splitlines() if x.strip()]

    plugins = d.get('plugins') or {}
    after = plugins.get('after_album') or []
    s['zip_after'] = any(
        isinstance(p, dict) and p.get('plugin') == 'zip' for p in after
    )
    return s


def normalize_domain(d: str) -> str:
    """jmcomic 的 domain 列表不带协议，这里统一去掉。"""
    d = str(d or '').strip()
    for p in ('https://', 'http://'):
        if d.lower().startswith(p):
            d = d[len(p):]
    return d.rstrip('/').strip()


def build_option(s: dict, old: dict) -> dict:
    """把界面设置合并进原配置，模板外的键原样保留。"""
    d = dict(old or {})

    dir_rule = dict(d.get('dir_rule') or {})
    dir_rule['rule'] = dir_rule.get('rule') or DEFAULT_RULE
    dir_rule['base_dir'] = str(s['library']).replace('\\', '/')
    d['dir_rule'] = dir_rule

    dl = dict(d.get('download') or {})
    th = dict(dl.get('threading') or {})
    th['photo'] = int(s['thread_photo'])
    th['image'] = int(s['thread_image'])
    dl['threading'] = th

    img = dict(dl.get('image') or {})
    if s['image_suffix']:
        img['suffix'] = s['image_suffix']
    else:
        img.pop('suffix', None)
    dl['image'] = img
    dl['retry_times'] = int(s['retry_times'])
    d['download'] = dl

    cli = dict(d.get('client') or {})
    cli['impl'] = cli.get('impl') or 'api'
    if s['proxy_enabled']:
        proxy = str(s['proxy']).strip()
        pm = dict(cli.get('postman') or {})
        md = dict(pm.get('meta_data') or {})
        md['proxies'] = {'http': proxy, 'https': proxy}
        pm['meta_data'] = md
        cli['postman'] = pm
    else:
        cli.pop('postman', None)

    # 域名：保留 domain 下其他键（如 retry_times），只替换 api 列表
    dom = cli.get('domain')
    dom = dict(dom) if isinstance(dom, dict) else {}
    domains = [normalize_domain(x) for x in (s.get('api_domains') or []) if normalize_domain(x)]
    if domains:
        dom['api'] = domains
    else:
        dom.pop('api', None)      # 空列表 = 用内置域名
    if dom:
        cli['domain'] = dom
    else:
        cli.pop('domain', None)

    d['client'] = cli

    plugins = dict(d.get('plugins') or {})
    after = [p for p in (plugins.get('after_album') or []) if isinstance(p, dict)]
    after = [p for p in after if p.get('plugin') != 'zip']
    if s['zip_after']:
        after.append({'plugin': 'zip'})
    if after:
        plugins['after_album'] = after
        d['plugins'] = plugins
    else:
        plugins.pop('after_album', None)
        if plugins:
            d['plugins'] = plugins
        else:
            d.pop('plugins', None)
    return d


def write_option(path: str, data: dict) -> None:
    """先备份再写，避免写坏后没法回退。"""
    if os.path.isfile(path) and os.path.getsize(path) > 0:
        try:
            with open(path, 'r', encoding='utf-8') as f:
                old_text = f.read()
            with open(path + '.bak', 'w', encoding='utf-8') as f:
                f.write(old_text)
        except Exception:
            pass
    body = yaml.safe_dump(data, allow_unicode=True, sort_keys=False,
                          default_flow_style=False) if yaml else ''
    header = ('# jmcomic 配置（JMshuku 设置页生成）\n'
              '# 也可以手动修改；从设置页保存会重写本文件\n\n')
    with open(path, 'w', encoding='utf-8') as f:
        f.write(header + body)


def validate_settings(s: dict) -> str:
    """返回错误信息，None 表示通过。"""
    lib = str(s.get('library') or '').strip()
    if not lib:
        return '书库目录不能为空'
    if not os.path.isdir(lib):
        return f'书库目录不存在：{lib}'

    for key, lo, hi, label in (
        ('thread_photo', 1, 16, '章节并发'),
        ('thread_image', 1, 32, '图片并发'),
        ('retry_times', 1, 10, '失败重试'),
    ):
        try:
            v = int(s.get(key))
        except (TypeError, ValueError):
            return f'{label}必须是数字'
        if not (lo <= v <= hi):
            return f'{label}需在 {lo}–{hi} 之间'

    if s.get('image_suffix') not in SUFFIX_CHOICES:
        return '图片格式不合法'

    if s.get('proxy_enabled'):
        proxy = str(s.get('proxy') or '').strip()
        if not proxy:
            return '开启了代理但没填地址'
        if not (proxy.startswith('http://') or proxy.startswith('https://')
                or proxy.startswith('socks5://')):
            return '代理地址需以 http:// 或 socks5:// 开头'

    domains = s.get('api_domains') or []
    if len(domains) > 12:
        return 'API 域名最多 12 个'
    for d in domains:
        nd = normalize_domain(d)
        if not nd:
            continue
        if ' ' in nd or '/' in nd or not nd.count('.'):
            return f'域名格式不对：{d}'
    return None


def probe_proxy(proxy: str, timeout: float = 8.0):
    """通过代理访问 generate_204，通了返回 True。"""
    import urllib.request
    try:
        handler = urllib.request.ProxyHandler({'http': proxy, 'https': proxy})
        opener = urllib.request.build_opener(handler)
        with opener.open('http://www.gstatic.com/generate_204', timeout=timeout) as r:
            return True, f'HTTP {r.status}'
    except Exception as e:
        return False, f'{type(e).__name__}: {e}'


def fill_job_title(job, album_id: str):
    """下载任务没带书名时异步补一次，失败就算了。"""
    try:
        d = get_jm_client().get_album_detail(album_id)
        with JOBS_LOCK:
            if not job.get('title'):
                job['title'] = str(d.title).strip()[:200]
    except Exception:
        pass


def find_album_dir_by_id(album_id: str):
    """按 JM 编号在书库里找目录。只 listdir 一层，比全量扫描快。"""
    lib = STATE['library']
    if not lib or not os.path.isdir(lib):
        return None
    prefix = f'[JM{album_id}]'
    try:
        for name in os.listdir(lib):
            if name.startswith(prefix) and os.path.isdir(os.path.join(lib, name)):
                return os.path.join(lib, name)
    except OSError:
        pass
    return None


# 这些标签太大路货，拿来搜推荐全是无关结果
RELATED_GENERIC_TAGS = {
    '中文', '中文翻譯', '漢化', '汉化', '日文', '英文', '連載中', '连载中',
    '已完結', '已完结', '短篇', '長篇', '长篇', '單行本', '单行本', '同人',
    '黑白', '彩色', '全彩', 'CG', '無修正', '有修正', '一般向', '青年漫',
}


def _pick_related_tag(tags) -> str:
    """挑一个最有辨识度的标签，跳过通用标签。"""
    for t in tags:
        if t and t not in RELATED_GENERIC_TAGS:
            return str(t)
    return str(tags[0]) if tags else ''


def build_related(album_id: str, limit: int = 8):
    """优先用官方 related_list，不够再按同作者/同标签补。"""
    client = get_jm_client()
    d = client.get_album_detail(album_id)
    out, seen = [], {str(album_id)}

    # JM 详情里自带的相关推荐，最贴题，也不用额外发搜索请求
    for item in (getattr(d, 'related_list', None) or []):
        if not isinstance(item, dict):
            continue
        sid = str(item.get('id') or '').strip()
        if not sid or sid in seen:
            continue
        seen.add(sid)
        out.append({
            'id': sid,
            'title': str(item.get('name') or '').strip(),
            'author': str(item.get('author') or '').strip(),
            'category': '',
        })
        if len(out) >= limit:
            return out, '官方推荐'

    author = str(getattr(d, 'author', '') or '').strip()
    tags = list(getattr(d, 'tags', []) or [])
    picked = _pick_related_tag(tags)

    def pull(page) -> bool:
        for item in (page.content or []):
            try:
                sid = str(item[0])
                info = item[1] or {}
            except Exception:
                continue
            if sid in seen:
                continue
            seen.add(sid)
            out.append({
                'id': sid,
                'title': str(info.get('name') or '').strip(),
                'author': str(info.get('author') or '').strip(),
                'category': str((info.get('category') or {}).get('title') or ''),
            })
            if len(out) >= limit:
                return True
        return False

    source = '官方推荐'
    try:
        if author:
            source = f'作者 {author}'
            if pull(client.search_author(author, page=1)):
                return out[:limit], source
        if picked:
            source = f'标签 {picked}'
            if pull(client.search_tag(picked, page=1)):
                return out[:limit], source
    except Exception:
        pass
    return out[:limit], source


def dir_size(path: str) -> int:
    """递归算目录占用。"""
    total = 0
    for root, _dirs, files in os.walk(path):
        for f in files:
            try:
                total += os.path.getsize(os.path.join(root, f))
            except OSError:
                pass
    return total


def fmt_size(n: int) -> str:
    if n >= 1024 ** 3:
        return f'{n / 1024 ** 3:.1f} GB'
    if n >= 1024 ** 2:
        return f'{n / 1024 ** 2:.1f} MB'
    if n >= 1024:
        return f'{n / 1024:.0f} KB'
    return f'{n} B'


def follow_path() -> str:
    return os.path.join(APP_DIR, 'follow.json')


def load_follow() -> dict:
    try:
        with open(follow_path(), 'r', encoding='utf-8') as f:
            raw = json.load(f)
        if isinstance(raw, dict) and isinstance(raw.get('items'), dict):
            return raw
    except Exception:
        pass
    return {'items': {}}


def save_follow(data: dict) -> None:
    tmp = follow_path() + '.tmp'
    try:
        with open(tmp, 'w', encoding='utf-8') as f:
            json.dump(data, f, ensure_ascii=False, indent=2)
        os.replace(tmp, follow_path())
    except OSError:
        pass


def check_follow_item(item: dict) -> dict:
    """问一次 JM 详情，比对章节数。网络失败就原样返回。"""
    try:
        d = get_jm_client().get_album_detail(item['album_id'])
        now = len(getattr(d, 'episode_list', []) or [])
        known = int(item.get('chapters') or 0)
        item['checked'] = time.time()
        if now > known:
            item['new_chapters'] = now - known
            item['updated'] = time.time()
        elif now == known:
            item['new_chapters'] = 0
        # now < known：本地记录比线上还多，不动它
        title = str(getattr(d, 'title', '') or '').strip()
        if title:
            item['title'] = title
    except Exception as e:
        item['last_error'] = f'{type(e).__name__}: {e}'
        item['checked'] = time.time()
    return item


def start_download_job(album_id: str, title: str = ''):
    """建任务并起线程，返回 job_id；没配置好返回 None。"""
    option = STATE['option']
    if not option or not os.path.isfile(option):
        return None
    job_id = f'{album_id}-{int(time.time() * 1000)}'
    job = {
        'id': job_id,
        'album_id': album_id,
        'title': str(title or '').strip()[:200],
        'status': 'running',
        'started': time.time(),
        'finished': None,
        'log': [],
        'returncode': None,
        'cancel': False,
    }
    with JOBS_LOCK:
        JOBS[job_id] = job
    if not job['title']:
        threading.Thread(target=fill_job_title, args=(job, album_id), daemon=True).start()
    threading.Thread(target=run_download, args=(job, album_id, option), daemon=True).start()
    return job_id


def send_to_recycle_bin(path: str) -> bool:
    """把目录移到回收站（不是彻底删除，误删还能找回来）。

    用 shell32.SHFileOperationW 的 FOF_ALLOWUNDO，零第三方依赖。
    """
    if os.name != 'nt':
        return False
    import ctypes
    from ctypes import wintypes

    class SHFILEOPSTRUCTW(ctypes.Structure):
        _fields_ = [
            ('hwnd', wintypes.HWND),
            ('wFunc', wintypes.UINT),
            ('pFrom', wintypes.LPCWSTR),
            ('pTo', wintypes.LPCWSTR),
            ('fFlags', ctypes.c_uint16),
            ('fAnyOperationsAborted', wintypes.BOOL),
            ('hNameMappings', ctypes.c_void_p),
            ('lpszProgressTitle', wintypes.LPCWSTR),
        ]

    FO_DELETE = 3
    FOF_SILENT = 0x0004
    FOF_NOCONFIRMATION = 0x0010
    FOF_ALLOWUNDO = 0x0040
    FOF_NOERRORUI = 0x0400

    # pFrom 需要双 null 结尾，多留两个字符
    buf = ctypes.create_unicode_buffer(path, len(path) + 2)
    op = SHFILEOPSTRUCTW()
    op.hwnd = None
    op.wFunc = FO_DELETE
    op.pFrom = ctypes.cast(buf, wintypes.LPCWSTR)
    op.pTo = None
    op.fFlags = FOF_ALLOWUNDO | FOF_NOCONFIRMATION | FOF_SILENT | FOF_NOERRORUI
    op.fAnyOperationsAborted = False
    op.hNameMappings = None
    op.lpszProgressTitle = None
    try:
        res = ctypes.windll.shell32.SHFileOperationW(ctypes.byref(op))
    except Exception:
        return False
    return res == 0 and not op.fAnyOperationsAborted


def reveal_path(path: str) -> bool:
    """在资源管理器里打开父目录并选中该文件夹。"""
    if os.name != 'nt':
        return False
    try:
        subprocess.Popen(['explorer', '/select,' + os.path.normpath(path)])
        return True
    except Exception:
        return False


def make_thumb(src: str, uid: str, width: int) -> bytes:
    """生成缩略图，落盘缓存。"""
    try:
        st = os.stat(src)
    except OSError:
        return b''
    key = hashlib.md5(f'{src}|{st.st_mtime_ns}|{st.st_size}|{width}'.encode('utf-8')).hexdigest()
    cache = os.path.join(THUMB_DIR, key + '.jpg')
    if os.path.exists(cache):
        with open(cache, 'rb') as f:
            return f.read()

    try:
        from PIL import Image
    except ImportError:
        with open(src, 'rb') as f:
            return f.read()

    try:
        im = Image.open(src)
        im = im.convert('RGB')
        w, h = im.size
        if w > width:
            im = im.resize((width, max(1, int(h * width / w))), Image.LANCZOS)
        buf = io.BytesIO()
        im.save(buf, 'JPEG', quality=82)
        data = buf.getvalue()
        os.makedirs(THUMB_DIR, exist_ok=True)
        with open(cache, 'wb') as f:
            f.write(data)
        return data
    except Exception:
        with open(src, 'rb') as f:
            return f.read()


class Handler(BaseHTTPRequestHandler):
    server_version = 'JMLib/1.0'

    def log_message(self, fmt, *args):  # 静音，避免刷屏
        pass

    # ---------- 响应助手 ----------
    def send_body(self, data: bytes, ctype: str, code: int = 200, cache: str = 'no-store'):
        self.send_response(code)
        self.send_header('Content-Type', ctype)
        self.send_header('Content-Length', str(len(data)))
        self.send_header('Cache-Control', cache)
        self.end_headers()
        try:
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def send_json(self, obj, code: int = 200):
        self.send_body(json_bytes(obj), 'application/json; charset=utf-8', code)

    def error_json(self, msg: str, code: int = 400):
        self.send_json({'error': msg}, code)

    # ---------- 路由 ----------
    def do_GET(self):
        parsed = urlparse(self.path)
        path = unquote(parsed.path)
        qs = parse_qs(parsed.query)

        try:
            if path == '/' or path == '/index.html':
                return self.serve_static('index.html')
            if path.startswith('/static/'):
                return self.serve_static(path[len('/static/'):])

            if path == '/api/status':
                return self.api_status()
            if path == '/api/library':
                return self.api_library()
            if path.startswith('/api/album/size/'):
                return self.api_album_size(path[len('/api/album/size/'):])
            if path.startswith('/api/album/'):
                return self.api_album(path[len('/api/album/'):])
            if path.startswith('/api/related/'):
                return self.api_related(path[len('/api/related/'):])
            if path.startswith('/api/cover/'):
                return self.api_cover(path[len('/api/cover/'):], qs)
            if path.startswith('/api/image/'):
                return self.api_image(path[len('/api/image/'):])
            if path == '/api/jobs':
                return self.api_jobs()
            if path == '/api/follow':
                return self.api_follow_get()
            if path == '/api/settings':
                return self.api_settings_get()
            if path == '/api/ui':
                return self.api_ui_get()
            if path == '/api/cache':
                return self.api_cache_info()
            if path == '/api/discover':
                return self.api_discover(qs)
            if path.startswith('/api/discover/cover/'):
                return self.api_discover_cover(path[len('/api/discover/cover/'):])
            if path.startswith('/api/remote/'):
                return self.api_remote(path[len('/api/remote/'):])

            return self.error_json('not found', 404)
        except Exception as e:  # 兜底，别让服务挂掉
            return self.error_json(f'{type(e).__name__}: {e}', 500)

    def do_POST(self):
        parsed = urlparse(self.path)
        length = int(self.headers.get('Content-Length') or 0)
        raw = self.rfile.read(length) if length else b'{}'
        try:
            body = json.loads(raw or b'{}')
        except Exception:
            body = {}

        try:
            if parsed.path == '/api/download':
                return self.api_download(body)
            if parsed.path == '/api/job/cancel':
                return self.api_job_cancel(body)
            if parsed.path == '/api/album/reveal':
                return self.api_album_reveal(body)
            if parsed.path == '/api/album/delete':
                return self.api_album_delete(body)
            if parsed.path == '/api/settings':
                return self.api_settings_save(body)
            if parsed.path == '/api/settings/probe':
                return self.api_settings_probe(body)
            if parsed.path == '/api/settings/open':
                return self.api_settings_open()
            if parsed.path == '/api/job/remove':
                return self.api_job_remove(body)
            if parsed.path == '/api/job/reveal':
                return self.api_job_reveal(body)
            if parsed.path == '/api/job/delete-files':
                return self.api_job_delete_files(body)
            if parsed.path == '/api/follow/toggle':
                return self.api_follow_toggle(body)
            if parsed.path == '/api/follow/check':
                return self.api_follow_check(body)
            if parsed.path == '/api/follow/auto':
                return self.api_follow_auto(body)
            if parsed.path == '/api/ui':
                return self.api_ui_save(body)
            if parsed.path == '/api/cache':
                return self.api_cache_clear()
            if parsed.path == '/api/rescan':
                return self.api_library()
            if parsed.path == '/api/quit':
                self.send_json({'ok': True})
                threading.Timer(0.4, lambda: os._exit(0)).start()
                return
            return self.error_json('not found', 404)
        except Exception as e:
            return self.error_json(f'{type(e).__name__}: {e}', 500)

    # ---------- 静态文件 ----------
    def serve_static(self, rel: str):
        rel = rel.replace('\\', '/').lstrip('/')
        target = os.path.normpath(os.path.join(WEB_DIR, rel))
        if not target.startswith(os.path.normpath(WEB_DIR)):
            return self.error_json('forbidden', 403)
        if not os.path.isfile(target):
            return self.error_json('not found', 404)
        ext = os.path.splitext(target)[1].lower()
        with open(target, 'rb') as f:
            data = f.read()
        self.send_body(data, MIME.get(ext, 'application/octet-stream'), cache='no-cache')

    # ---------- API ----------
    def api_status(self):
        lib = STATE['library']
        try:
            import jmcomic
            jm_ok, jm_ver = True, getattr(jmcomic, '__version__', '?')
        except Exception:
            jm_ok, jm_ver = False, ''
        self.send_json({
            'library': lib,
            'library_exists': os.path.isdir(lib),
            'option': STATE['option'],
            'option_exists': bool(STATE['option']) and os.path.isfile(STATE['option']),
            'jmcomic': jm_ok,
            'jmcomic_version': jm_ver,
            'frozen': FROZEN,
        })

    def api_library(self):
        albums = scanner.scan(STATE['library'])
        self.send_json({
            'count': len(albums),
            'albums': [public_album(a, STATE['library']) for a in albums],
        })

    def api_album(self, uid: str):
        album, _abs = scanner.find(STATE['library'], uid)
        if album is None:
            return self.error_json('album not found', 404)
        self.send_json({
            'uid': album['uid'],
            'title': album['title'],
            'album_id': album['album_id'],
            'chapters': [
                {'name': c['name'], 'pages': len(c['images'])}
                for c in album['chapters']
            ],
            'page_count': album['page_count'],
        })

    def api_album_reveal(self, body):
        uid = str(body.get('uid') or '')
        album, album_abs = scanner.find(STATE['library'], uid)
        if album is None or not album_abs or not os.path.isdir(album_abs):
            return self.error_json('album not found', 404)
        if not reveal_path(album_abs):
            return self.error_json('打开资源管理器失败', 500)
        self.send_json({'ok': True, 'path': album_abs})

    def api_album_delete(self, body):
        uid = str(body.get('uid') or '')
        album, album_abs = scanner.find(STATE['library'], uid)
        if album is None or not album_abs:
            return self.error_json('album not found', 404)

        # 二次校验：只能删书库目录的直接子目录，防止越界
        lib = os.path.normpath(STATE['library'])
        target = os.path.normpath(album_abs)
        if os.path.dirname(target) != lib:
            return self.error_json('拒绝删除书库以外的目录', 403)
        if not os.path.isdir(target):
            return self.error_json('目录已不存在', 404)

        if not send_to_recycle_bin(target):
            return self.error_json('删除失败，可能有文件正被占用', 500)
        self.send_json({'ok': True, 'title': album['title'], 'path': target})

    # ---------- 设置 ----------
    # ---------- 界面偏好 / 缓存 ----------
    def api_ui_get(self):
        self.send_json({'ok': True, 'ui': load_ui()})

    def api_ui_save(self, body):
        cur = load_ui()
        for k, v in (body or {}).items():
            if k in UI_DEFAULT:
                cur[k] = v
        ui = sanitize_ui(cur)
        save_ui(ui)
        self.send_json({'ok': True, 'ui': ui})

    def api_cache_info(self):
        files, total = 0, 0
        try:
            for name in os.listdir(THUMB_DIR):
                p = os.path.join(THUMB_DIR, name)
                if os.path.isfile(p):
                    files += 1
                    try:
                        total += os.path.getsize(p)
                    except OSError:
                        pass
        except OSError:
            pass
        self.send_json({'ok': True, 'files': files, 'bytes': total})

    def api_cache_clear(self):
        files = 0
        try:
            for name in os.listdir(THUMB_DIR):
                p = os.path.join(THUMB_DIR, name)
                if os.path.isfile(p):
                    try:
                        os.remove(p)
                        files += 1
                    except OSError:
                        pass
        except OSError:
            pass
        self.send_json({'ok': True, 'files': files})

    def api_settings_get(self):
        opt = STATE['option']
        s = load_settings(opt)
        # 首次使用或 option.yml 还没生成时，用当前书库目录兜底
        if not s['library']:
            s['library'] = STATE['library']

        # 当前实际在用的 API 域名：配了显示配的，没配显示内置的
        if s['api_domains']:
            effective = s['api_domains']
            domain_source = 'custom'
        else:
            effective = []
            try:
                import jmcomic
                effective = list(jmcomic.JmModuleConfig.DOMAIN_API_LIST)
            except Exception:
                pass
            domain_source = 'builtin'

        self.send_json({
            'settings': s,
            'effective_domains': effective,
            'domain_source': domain_source,
            'option_path': opt,
            'option_exists': bool(opt) and os.path.isfile(opt),
            'library_exists': os.path.isdir(s['library']),
        })

    def api_settings_save(self, body):
        opt = STATE['option']
        if not opt:
            return self.error_json('未配置 option.yml 路径', 400)

        s = {
            'library': str(body.get('library') or '').strip(),
            'proxy_enabled': bool(body.get('proxy_enabled')),
            'proxy': str(body.get('proxy') or '').strip(),
            'thread_photo': body.get('thread_photo'),
            'thread_image': body.get('thread_image'),
            'image_suffix': body.get('image_suffix', ''),
            'retry_times': body.get('retry_times'),
            'zip_after': bool(body.get('zip_after')),
            'api_domains': [str(x).strip() for x in (body.get('api_domains') or [])
                            if str(x).strip()][:12],
        }

        err = validate_settings(s)
        if err:
            return self.error_json(err, 400)

        old = _read_option(opt)
        merged = build_option(s, old)
        try:
            write_option(opt, merged)
        except Exception as e:
            return self.error_json(f'写入配置失败：{e}', 500)

        # 书库目录可能变了
        STATE['library'] = os.path.abspath(s['library'])
        # 代理/域名可能变了，丢掉缓存的客户端，下次请求重建
        with CLIENT_LOCK:
            CLIENT['obj'] = None

        self.send_json({
            'ok': True,
            'settings': load_settings(opt),
            'library': STATE['library'],
        })

    def api_settings_probe(self, body):
        proxy = str(body.get('proxy') or '').strip()
        if not proxy:
            return self.error_json('代理地址为空', 400)
        ok, detail = probe_proxy(proxy)
        self.send_json({'ok': ok, 'detail': detail})

    def api_settings_open(self):
        opt = STATE['option']
        if not opt or not os.path.isfile(opt):
            return self.error_json('option.yml 不存在', 404)
        try:
            os.startfile(opt)
        except Exception as e:
            return self.error_json(f'打开失败：{e}', 500)
        self.send_json({'ok': True, 'path': opt})

    def api_related(self, aid: str):
        if not aid.isdigit():
            return self.error_json('bad id', 400)
        try:
            items, source = build_related(aid)
        except Exception as e:
            return self.error_json(f'推荐获取失败：{type(e).__name__}: {e}', 502)
        self.send_json({'items': items, 'source': source})

    def api_album_size(self, uid: str):
        album, abs_path = scanner.find(STATE['library'], uid)
        if album is None or not abs_path or not os.path.isdir(abs_path):
            return self.error_json('album not found', 404)
        n = cached_dir_size(abs_path)
        self.send_json({'bytes': n, 'human': fmt_size(n)})

    # ---------- 追更 ----------
    def api_follow_get(self):
        data = load_follow()
        items = sorted(data['items'].values(),
                       key=lambda i: (i.get('updated') or 0, i.get('added') or 0),
                       reverse=True)
        updating = sum(1 for i in items if (i.get('new_chapters') or 0) > 0)
        self.send_json({'items': items, 'updates': updating})

    def api_follow_toggle(self, body):
        album_id = str(body.get('album_id') or '').strip()
        if not album_id.isdigit():
            return self.error_json('bad album id', 400)
        data = load_follow()
        if album_id in data['items']:
            data['items'].pop(album_id, None)
            save_follow(data)
            return self.send_json({'ok': True, 'following': False})

        item = {
            'album_id': album_id,
            'title': str(body.get('title') or '').strip()[:200],
            'chapters': int(body.get('chapters') or 0),
            'added': time.time(),
            'checked': 0,
            'updated': 0,
            'new_chapters': 0,
        }
        # 立即问一次，把章节数当基线
        item = check_follow_item(item)
        data['items'][album_id] = item
        save_follow(data)
        self.send_json({'ok': True, 'following': True, 'item': item})

    def api_follow_auto(self, body):
        """启动时用：检查追更，有新章节的就自动排进下载队列。"""
        auto_download = bool(body.get('download', True))
        data = load_follow()
        items = list(data['items'].values())[:30]
        queued = []

        for item in items:
            aid = item['album_id']
            before = int(item.get('chapters') or 0)
            item = check_follow_item(item)
            data['items'][aid] = item
            n = int(item.get('new_chapters') or 0)
            if n <= 0 or not auto_download:
                continue
            if start_download_job(aid, item.get('title', '')):
                queued.append({'album_id': aid, 'title': item.get('title', ''),
                               'chapters': n})
                # 基线前移，避免下次重复提交
                item['chapters'] = before + n
                item['new_chapters'] = 0
                item['updated'] = time.time()

        if items:
            save_follow(data)

        self.send_json({
            'ok': True,
            'checked': len(items),
            'queued': queued,
            'items': list(data['items'].values()),
            'updates': sum(1 for i in data['items'].values()
                           if (i.get('new_chapters') or 0) > 0),
        })

    def api_follow_check(self, body):
        data = load_follow()
        ids = body.get('ids')
        if isinstance(ids, list) and ids:
            targets = [str(i) for i in ids if str(i) in data['items']]
        else:
            targets = list(data['items'].keys())

        # 串行检查，每个都要请求一次 JM，太多会卡很久
        targets = targets[:30]
        for aid in targets:
            data['items'][aid] = check_follow_item(data['items'][aid])
        if targets:
            save_follow(data)

        items = list(data['items'].values())
        updating = sum(1 for i in items if (i.get('new_chapters') or 0) > 0)
        self.send_json({'ok': True, 'checked': len(targets),
                        'items': items, 'updates': updating})

    def api_cover(self, uid: str, qs):
        album, _abs = scanner.find(STATE['library'], uid)
        if album is None or not album['cover_file']:
            return self.error_json('cover not found', 404)
        chapter = album['chapters'][album['cover_chapter']]
        src = os.path.join(scanner.chapter_dir(_abs, chapter), album['cover_file'])
        width = int((qs.get('w') or ['320'])[0])
        data = make_thumb(src, uid, width)
        if not data:
            return self.error_json('cover unreadable', 404)
        self.send_body(data, 'image/jpeg', cache='public, max-age=86400')

    def api_image(self, rest: str):
        # /api/image/<uid>/<chapter_idx>/<page_idx>
        parts = rest.split('/')
        if len(parts) != 3:
            return self.error_json('bad image path', 400)
        uid, ci, pi = parts
        album, _abs = scanner.find(STATE['library'], uid)
        if album is None:
            return self.error_json('album not found', 404)
        try:
            chapter = album['chapters'][int(ci)]
            fname = chapter['images'][int(pi)]
        except (ValueError, IndexError):
            return self.error_json('page not found', 404)

        src = os.path.join(scanner.chapter_dir(_abs, chapter), fname)
        if not os.path.isfile(src):
            return self.error_json('file missing', 404)
        ext = os.path.splitext(src)[1].lower()
        with open(src, 'rb') as f:
            data = f.read()
        self.send_body(data, MIME.get(ext, 'application/octet-stream'), cache='public, max-age=604800')

    # ---------- 推荐 / 排行榜 ----------
    def api_discover(self, qs):
        def first(name, default=''):
            v = qs.get(name)
            return v[0] if v else default

        # 兼容旧的 rank 参数：新前端传 time，旧链接传 rank
        rank = first('rank')
        if rank in RANK_TIME:
            time = RANK_TIME[rank]
        else:
            time = first('time', 'm')
            if time not in DISC_TIMES:
                time = 'm'
        category = first('category', 'all')
        if category not in DISC_CATEGORIES:
            category = 'all'
        order = first('order', 'mv')
        if order not in DISC_ORDERS:
            order = 'mv'
        query = first('q').strip()
        try:
            page = max(1, int(first('page', '1')))
        except ValueError:
            page = 1

        try:
            client = get_jm_client()
            if query:
                # 搜索：站内关键词；分类 'all' 在搜索接口里要传 '0'
                result = client.search_site(
                    query, page=page, order_by=order, time=time,
                    category='0' if category == 'all' else category)
            else:
                result = client.categories_filter(
                    page=page, time=time, category=category, order_by=order)
        except Exception as e:
            return self.error_json(f'列表获取失败：{type(e).__name__}: {e}', 502)

        items = []
        # 注意：迭代 JmSearchPage 只给 (id, 标题)，索引访问才拿得到完整字典
        for i in range(len(result)):
            try:
                aid, d = result[i]
            except (TypeError, ValueError):
                continue
            if not isinstance(d, dict):
                continue
            cat = (d.get('category') or {}).get('title') or ''
            items.append({
                'id': str(d.get('id') or aid),
                'title': d.get('name') or '',
                'author': d.get('author') or '',
                'category': cat,
                'tags': [t for t in (d.get('tags') or [])][:4],
                'update_at': d.get('update_at') or 0,
                'liked': bool(d.get('liked')),
            })

        self.send_json({
            'mode': 'search' if query else 'rank',
            'query': query,
            'time': time,
            'time_name': DISC_TIMES[time],
            'category': category,
            'order': order,
            'page': page,
            'count': len(result),
            'has_more': len(result) > 0,  # 无总数接口，按「本页非空」判断是否可继续翻
            'items': items,
        })

    def api_discover_cover(self, aid: str):
        if not aid.isdigit():
            return self.error_json('bad id', 400)
        cache = os.path.join(THUMB_DIR, f'disc-{aid}.jpg')
        if os.path.isfile(cache):
            with open(cache, 'rb') as f:
                return self.send_body(f.read(), 'image/jpeg', cache='public, max-age=604800')

        try:
            from PIL import Image
            client = get_jm_client()
            album = client.get_album_detail(aid)
            photo_id = album.episode_list[0][0]
            photo = client.get_photo_detail(photo_id)
            url = photo.create_image_detail(1).download_url
            # 注意：client.get() 走的是 API 通道，会把图片当成非法 JSON 拒掉，
            # 取原始字节必须用 get_jm_image / postman
            try:
                raw = client.get_jm_image(url).content
            except Exception:
                raw = client.postman.get(url).content
            if isinstance(raw, str):
                raw = raw.encode('latin-1', 'ignore')
            im = Image.open(io.BytesIO(raw)).convert('RGB')
            w, h = im.size
            if w > 360:
                im = im.resize((360, max(1, int(h * 360 / w))), Image.LANCZOS)
            buf = io.BytesIO()
            im.save(buf, 'JPEG', quality=82)
            data = buf.getvalue()
            os.makedirs(THUMB_DIR, exist_ok=True)
            with open(cache, 'wb') as f:
                f.write(data)
            self.send_body(data, 'image/jpeg', cache='public, max-age=604800')
        except Exception as e:
            return self.error_json(f'{type(e).__name__}: {e}', 502)

    def api_remote(self, aid: str):
        if not aid.isdigit():
            return self.error_json('bad id', 400)
        try:
            client = get_jm_client()
            d = client.get_album_detail(aid)
        except Exception as e:
            return self.error_json(f'详情获取失败：{type(e).__name__}: {e}', 502)

        self.send_json({
            'id': str(d.album_id),
            'title': d.title,
            'author': d.author,
            'description': str(getattr(d, 'description', '') or '').strip(),
            'tags': list(d.tags),
            'page_count': d.page_count,
            'chapter_count': len(d.episode_list),
        })

    def api_jobs(self):
        with JOBS_LOCK:
            jobs = sorted(JOBS.values(), key=lambda j: j['started'], reverse=True)
            result = []
            for j in jobs:
                item = dict(j, log=j['log'][-40:])
                item['progress'] = parse_job_progress(j)
                # 已完成的才去解析目录，下载中目录还不完整
                if j.get('status') == 'done' and not j.get('dir'):
                    p = find_album_dir_by_id(j['album_id'])
                    if p:
                        j['dir'] = p
                item['dir'] = j.get('dir') or ''
                result.append(item)
            self.send_json({'jobs': result})

    def api_download(self, body):
        album_id = str(body.get('id') or '').strip()
        if not album_id.isdigit():
            return self.error_json('请输入数字本子 ID')
        if not STATE['option'] or not os.path.isfile(STATE['option']):
            return self.error_json('找不到 option.yml')
        job_id = start_download_job(album_id, str(body.get('title') or ''))
        if not job_id:
            return self.error_json('无法创建下载任务', 500)
        return self.send_json({'job': job_id})

    def api_job_reveal(self, body):
        job_id = str(body.get('id') or '')
        with JOBS_LOCK:
            job = JOBS.get(job_id)
        if not job:
            return self.error_json('没有这个任务', 404)
        path = job.get('dir') or find_album_dir_by_id(job['album_id'])
        if not path or not os.path.isdir(path):
            return self.error_json('目录还不存在', 404)
        lib = os.path.normpath(STATE['library'])
        if os.path.dirname(os.path.normpath(path)) != lib:
            return self.error_json('路径不在书库内', 403)
        if not reveal_path(path):
            return self.error_json('打开失败', 500)
        self.send_json({'ok': True, 'path': path})

    def api_job_remove(self, body):
        """只从列表移除，不动文件。运行中的先停。"""
        job_id = str(body.get('id') or '')
        with JOBS_LOCK:
            job = JOBS.pop(job_id, None)
        if not job:
            return self.error_json('没有这个任务', 404)
        if job.get('status') == 'running':
            job['cancel'] = True
            proc = job.get('proc')
            if proc is not None:
                try:
                    proc.terminate()
                except Exception:
                    pass
        self.send_json({'ok': True})

    def api_job_delete_files(self, body):
        """删掉这个任务下载的目录（进回收站），同时移出列表。"""
        job_id = str(body.get('id') or '')
        with JOBS_LOCK:
            job = JOBS.get(job_id)
        if not job:
            return self.error_json('没有这个任务', 404)
        if job.get('status') == 'running':
            return self.error_json('任务还在下载，先停止再删文件', 400)

        path = find_album_dir_by_id(job['album_id'])
        if not path or not os.path.isdir(path):
            with JOBS_LOCK:
                JOBS.pop(job_id, None)
            return self.send_json({'ok': True, 'path': '', 'note': '目录已不存在'})

        lib = os.path.normpath(STATE['library'])
        if os.path.dirname(os.path.normpath(path)) != lib:
            return self.error_json('拒绝删除书库以外的目录', 403)
        if not send_to_recycle_bin(path):
            return self.error_json('删除失败，可能有文件正被占用', 500)

        with JOBS_LOCK:
            JOBS.pop(job_id, None)
        self.send_json({'ok': True, 'path': path})

    def api_job_cancel(self, body):
        job_id = str(body.get('id') or '')
        with JOBS_LOCK:
            job = JOBS.get(job_id)
        if not job:
            return self.error_json('没有这个任务', 404)
        if job.get('status') != 'running':
            return self.send_json({'ok': True, 'status': job.get('status')})

        job['cancel'] = True
        job['log'].append('用户取消了下载')
        # 子进程模式直接收掉进程；进程内模式靠 run_download 里的取消检查点
        proc = job.get('proc')
        if proc is not None:
            try:
                proc.terminate()
            except Exception:
                pass

        # 兜底：jmcomic 卡在长请求里可能几秒都不写日志，检查点不响。
        # 超过 6 秒还挂着就把状态改成已取消，别让界面一直转圈。
        def _force(jid=job_id):
            with JOBS_LOCK:
                j = JOBS.get(jid)
            if j and j.get('status') == 'running' and j.get('cancel'):
                j['status'] = 'cancelled'
                j['finished'] = j.get('finished') or time.time()

        threading.Timer(6.0, _force).start()
        return self.send_json({'ok': True, 'status': 'cancelling'})


def parse_job_progress(job):
    """从 jmcomic 日志解析下载进度，返回 {percent, stage, chapter, chapters, pages}。

    日志样例（jmcomic 2.7.x）：
      本子获取成功: [123], 作者: ..., 章节数: [3], 总页数: [120], ...
      开始下载章节: 456 (123[1/3]), 图片数为[40]
      章节下载完成: 456 (123[1/3])
      图片下载完成: ...
      本子下载完成: [123]
    """
    import re
    log = job.get('log') or []
    status = job.get('status')
    info = {'percent': 0, 'stage': '准备中', 'chapter': 0, 'chapters': 0, 'pages': 0}

    for line in log:
        m = re.search(r'章节数:\s*\[(\d+)\]', line)
        if m:
            info['chapters'] = int(m.group(1))
        m = re.search(r'总页数:\s*\[(\d+)\]', line)
        if m:
            info['pages'] = int(m.group(1))
        m = re.search(r'开始下载章节:\s*\d+\s*\([^[]*\[(\d+)/(\d+)\]\)', line)
        if m:
            info['chapter'] = int(m.group(1))
            info['chapters'] = int(m.group(2))
            info['stage'] = f'下载第 {info["chapter"]} 章'
        m = re.search(r'章节下载完成:\s*\d+', line)
        if m and info['chapters']:
            info['stage'] = f'第 {info["chapter"]} 章完成'

    # 按章节比例估算：已完成章节 / 总章节，下载中章节算半程
    if status == 'done':
        info['percent'] = 100
        info['stage'] = '完成'
    elif status == 'error':
        info['stage'] = '失败'
    elif info['chapters']:
        done = max(0, info['chapter'] - 1)
        info['percent'] = min(95, int((done + 0.5) / info['chapters'] * 100))
    else:
        # 还没拿到本子元数据，给个小的活动值让进度条有动静
        info['percent'] = 5
    return info


class _Cancelled(Exception):
    """用户取消下载：从 io 回调里抛出去，一路捅穿 jmcomic 的下载循环。"""


def run_download(job, album_id, option_path):
    """进程内调用 jmcomic。打包成 exe 后没有外部 Python，只能用这种方式。"""
    try:
        import jmcomic
    except ImportError:
        return run_download_subprocess(job, album_id, option_path)

    import logging

    def check_cancel():
        if job.get('cancel'):
            raise _Cancelled()

    class Capture(logging.Handler):
        def emit(self, record):
            try:
                check_cancel()
                job['log'].append(self.format(record))
            except _Cancelled:
                raise
            except Exception:
                pass

    logger = logging.getLogger('jmcomic')
    handler = Capture()
    handler.setFormatter(logging.Formatter('%(message)s'))
    old_level = logger.level
    logger.addHandler(handler)
    logger.setLevel(logging.INFO)

    try:
        check_cancel()
        option = jmcomic.create_option_by_file(option_path)
        option.download_album(album_id)
        job['status'] = 'done'
    except _Cancelled:
        job['status'] = 'cancelled'
    except Exception as e:
        job['log'].append(f'{type(e).__name__}: {e}')
        job['status'] = 'cancelled' if job.get('cancel') else 'error'
    finally:
        logger.removeHandler(handler)
        logger.setLevel(old_level)
        job['finished'] = time.time()


def run_download_subprocess(job, album_id, option_path):
    """兜底：源码运行时走子进程，方便看完整输出。"""
    cmd = [sys.executable, '-m', 'jmcomic', album_id, '--option', option_path, '--no-progress']
    env = dict(os.environ, PYTHONIOENCODING='utf-8', PYTHONUNBUFFERED='1')
    try:
        proc = subprocess.Popen(
            cmd, cwd=APP_DIR, env=env,
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            text=True, encoding='utf-8', errors='replace', bufsize=1,
        )
        job['proc'] = proc
        for line in proc.stdout:
            if job.get('cancel'):
                proc.terminate()
                break
            line = line.rstrip()
            if line:
                job['log'].append(line)
        proc.wait()
        job['returncode'] = proc.returncode
        if job.get('cancel'):
            job['status'] = 'cancelled'
        else:
            job['status'] = 'done' if proc.returncode == 0 else 'error'
    except Exception as e:
        job['log'].append(f'{type(e).__name__}: {e}')
        job['status'] = 'cancelled' if job.get('cancel') else 'error'
    finally:
        job['proc'] = None
        job['finished'] = time.time()


def port_in_use(port: int) -> bool:
    """Windows 下 SO_REUSEADDR 允许重复绑定同一端口，不能靠 bind 失败来判断。"""
    import socket
    with socket.socket() as s:
        s.settimeout(0.4)
        return s.connect_ex(('127.0.0.1', port)) == 0


DEFAULT_OPTION = '''# jmcomic 配置（首次启动自动生成，可自行修改）
dir_rule:
  rule: "Bd / [JM{Aalbum_id}]{Atitle} / {Pname}"
  base_dir: "__BASE_DIR__"

download:
  threading:
    photo: 4
    image: 8
  image:
    suffix: .png
  retry_times: 3

client:
  # 网页端 impl: html 会撞 Cloudflare 挑战，保持 api
  impl: api

  # 需要代理就取消下面两行注释，改成你自己的端口
  # postman:
  #   meta_data:
  #     proxies: http://127.0.0.1:7890

  domain:
    retry_times: 3
'''


def ensure_option(path: str):
    """配置文件不存在时写一份默认的，保证 exe 单独拷走也能下载。"""
    if os.path.isfile(path) and os.path.getsize(path) > 0:
        return
    try:
        base_dir = os.path.join(os.path.dirname(path), 'downloads').replace('\\', '/')
        # 模板里有 {Aalbum_id} 这类花括号，不能用 str.format
        text = DEFAULT_OPTION.replace('__BASE_DIR__', base_dir)
        with open(path, 'w', encoding='utf-8') as f:
            f.write(text)
    except Exception:
        pass


def build_server(port: int, library: str, option: str) -> ThreadingHTTPServer:
    """准备好状态并返回一个已绑定端口的服务器对象（还没开始 serve）。"""
    STATE['library'] = os.path.abspath(library)
    STATE['option'] = os.path.abspath(option)
    os.makedirs(STATE['library'], exist_ok=True)
    ensure_option(STATE['option'])
    return ThreadingHTTPServer(('127.0.0.1', port), Handler)


def serve_in_thread(srv: ThreadingHTTPServer):
    t = threading.Thread(target=srv.serve_forever, daemon=True)
    t.start()
    return t


def main():
    ap = argparse.ArgumentParser(description='JM 本地书库')
    ap.add_argument('--library', default=os.path.join(APP_DIR, 'downloads'), help='书库根目录')
    ap.add_argument('--option', default=os.path.join(APP_DIR, 'option.yml'), help='jmcomic 配置文件')
    ap.add_argument('--port', type=int, default=8765)
    ap.add_argument('--no-browser', action='store_true', help='启动后不自动打开浏览器')
    args = ap.parse_args()

    url = f'http://127.0.0.1:{args.port}'
    if port_in_use(args.port):
        # 已经在运行了，直接把浏览器叫起来，别再起一个
        print(f'{url} 已在运行，直接打开浏览器')
        if not args.no_browser:
            webbrowser.open(url)
        return

    try:
        srv = build_server(args.port, args.library, args.option)
    except OSError as e:
        print(f'端口 {args.port} 绑定失败：{e}')
        if not args.no_browser:
            webbrowser.open(url)
        return

    print('=' * 52)
    print('  JMshuku 已启动')
    print(f'  地址：{url}')
    print(f'  书库：{STATE["library"]}')
    print('  点界面左下角的电源按钮可退出')
    print('=' * 52)

    if not args.no_browser:
        threading.Timer(0.8, lambda: webbrowser.open(url)).start()

    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        print('\n已退出')
        srv.server_close()


if __name__ == '__main__':
    main()
