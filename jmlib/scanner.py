"""扫描下载目录，构建书库索引。"""
import os
import re
from urllib.parse import quote

IMAGE_EXTS = {'.jpg', '.jpeg', '.png', '.webp', '.gif', '.bmp', '.avif'}
ID_RE = re.compile(r'^\[JM(\d+)\]\s*(.*)$')


def is_image(name: str) -> bool:
    return os.path.splitext(name)[1].lower() in IMAGE_EXTS


def natural_key(s: str):
    """自然排序：00002 排在 00010 前面，而不是按字典序。"""
    return [int(t) if t.isdigit() else t.lower() for t in re.split(r'(\d+)', s)]


def _list_images(d: str):
    try:
        files = [f for f in os.listdir(d) if is_image(f)]
    except OSError:
        return []
    return sorted(files, key=natural_key)


def scan(library_dir: str):
    """扫描书库根目录。

    兼容两种结构：
      1. 多章：<根>/[JM123]标题/<章节名>/001.jpg
      2. 单章：<根>/[JM123]标题/001.jpg
    """
    albums = []
    if not os.path.isdir(library_dir):
        return albums

    for dirname in sorted(os.listdir(library_dir)):
        album_dir = os.path.join(library_dir, dirname)
        if not os.path.isdir(album_dir):
            continue

        chapters = []
        # 情况 2：根目录下直接就是图片
        flat = _list_images(album_dir)
        if flat:
            chapters.append({'name': dirname, 'dir': '', 'images': flat})

        # 情况 1：子目录是章节
        for sub in sorted(os.listdir(album_dir)):
            sub_dir = os.path.join(album_dir, sub)
            if not os.path.isdir(sub_dir):
                continue
            imgs = _list_images(sub_dir)
            if imgs:
                chapters.append({'name': sub, 'dir': sub, 'images': imgs})

        if not chapters:
            continue

        m = ID_RE.match(dirname)
        album_id = m.group(1) if m else ''
        title = (m.group(2).strip() if m else dirname) or dirname

        pages = sum(len(c['images']) for c in chapters)
        cover_chapter = chapters[0]
        cover = cover_chapter['images'][0] if cover_chapter['images'] else None

        albums.append({
            'uid': quote(dirname, safe=''),
            'dirname': dirname,
            'title': title,
            'album_id': album_id,
            'chapters': chapters,
            'chapter_count': len(chapters),
            'page_count': pages,
            'cover_chapter': 0,
            'cover_file': cover,
            'mtime': _mtime(album_dir),
        })

    albums.sort(key=lambda a: a['mtime'], reverse=True)
    return albums


def _mtime(path: str) -> float:
    newest = 0.0
    for root, _dirs, files in os.walk(path):
        for f in files:
            try:
                newest = max(newest, os.path.getmtime(os.path.join(root, f)))
            except OSError:
                pass
    return newest


def find(library_dir: str, key: str):
    """按目录名定位 album（key 是 URL 解码后的目录名），返回 (album, 绝对路径)。

    只接受扫描结果里真实存在的目录名，天然避免路径穿越。
    """
    for album in scan(library_dir):
        if album['dirname'] == key or album['uid'] == key:
            return album, os.path.join(library_dir, album['dirname'])
    return None, None


def chapter_dir(album_abs: str, chapter: dict) -> str:
    return os.path.join(album_abs, chapter['dir']) if chapter['dir'] else album_abs
