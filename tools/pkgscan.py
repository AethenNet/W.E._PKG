#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""pkgscan.py -- Wallpaper Engine .pkg / extracted scene dir 体检工具（只读）

用法:
  python3 tools/pkgscan.py <scene.pkg>              # 扫描包 + 同目录 project.json
  python3 tools/pkgscan.py <dir>                    # 扫描已解包目录（scene.json 所在）
  python3 tools/pkgscan.py <path> -o /tmp/pkgscan   # 输出目录（默认 /tmp/pkgscan）

输出:
  <outdir>/<name>.json          机器可读全量摘要（给 SceneRenderer / 后续工具用）
  <outdir>/<name>.report.md     人读报告（含证据字段与样本）

设计约束: 127MB 级大包必须流式处理 —— 只 seek 读取包头、各 json 条目、
每个 .tex 的头 256 字节与尾部 8KB，不整包读入。
仅依赖 Python3 标准库。
"""
import argparse
import collections
import datetime
import json
import os
import re
import struct
import sys

TOOL_VERSION = 1
PNG_SIG = b"\x89PNG\r\n\x1a\n"
MP4_BRANDS = {b"ftypisom", b"ftypmsnv", b"ftypmp42", b"ftypavc1", b"ftypiso2",
              b"ftypmp41", b"ftypqt  "}
TEX_MAGIC = b"TEXV0005"
IMG_FORMAT_NAMES = {
    0: "bmp", 1: "ico", 2: "jpg", 3: "jng", 6: "mng", 7: "pbm", 8: "pbm",
    13: "png", 17: "tga", 18: "tif", 20: "psd", 24: "dds", 25: "gif",
    26: "hdr", 29: "exr", 35: "mp4", -1: "compressed",
}


def u32(d, o):
    return struct.unpack_from("<I", d, o)[0]


def i32(d, o):
    return struct.unpack_from("<i", d, o)[0]


def f32(d, o):
    return struct.unpack_from("<f", d, o)[0]


def cstr(d, o, limit=64):
    end = d.find(b"\0", o)
    if end < 0:
        end = min(len(d), o + limit)
    return d[o:end].decode("utf-8", "replace")


def now_iso():
    return datetime.datetime.now().astimezone().isoformat(timespec="seconds")


def human_bytes(n):
    n = float(n)
    for unit in ("B", "KB", "MB", "GB"):
        if n < 1024 or unit == "GB":
            return ("%d %s" % (n, unit)) if unit == "B" else ("%.1f %s" % (n, unit))
        n /= 1024.0


# --------------------------------------------------------------------------
# PKG 容器
# --------------------------------------------------------------------------
class Pkg:
    """Wallpaper Engine 包（PKGV/PKGM），只读、随机访问。"""

    def __init__(self, path):
        self.path = path
        self.file_size = os.path.getsize(path)
        self.entries = []
        self.magic = None
        self.pkg_version = None
        self.format = None
        self.header_size = None
        self._fh = open(path, "rb")

    def read_at(self, off, n):
        self._fh.seek(off)
        return self._fh.read(n)

    def close(self):
        try:
            self._fh.close()
        except Exception:
            pass

    def load_header(self):
        f = self._fh
        f.seek(0)
        head = f.read(4)
        if len(head) < 4:
            raise ValueError("文件过短，不是 WE 包")
        magic_len = struct.unpack("<I", head)[0]
        if not (1 <= magic_len <= 64):
            raise ValueError("包头长度异常: %d" % magic_len)
        magic = f.read(magic_len).decode("ascii", "replace")
        if not re.match(r"^PKG[VM]\d{4}$", magic):
            raise ValueError("不是 Wallpaper Engine 包 (magic=%r)" % magic)
        self.magic = magic
        self.format = magic[:3]
        self.pkg_version = int(magic[4:])
        cnt = struct.unpack("<I", f.read(4))[0]
        if not (0 < cnt <= 100000):
            raise ValueError("条目数异常: %d" % cnt)
        entries = []
        for i in range(cnt):
            n = struct.unpack("<I", f.read(4))[0]
            if not (0 < n <= 4096):
                raise ValueError("第 %d 个条目文件名长度异常: %d" % (i, n))
            name = f.read(n).decode("utf-8", "replace").replace("\\", "/")
            rest = f.read(8)
            if len(rest) < 8:
                raise ValueError("条目表不完整")
            off, size = struct.unpack("<II", rest)
            entries.append({"path": name, "offset": off, "size": size})
        self.header_size = f.tell()
        end = max((e["offset"] + e["size"] for e in entries), default=0)
        if self.header_size + end > self.file_size:
            raise ValueError("条目数据越界 (dataStart+maxEnd=%d > file=%d)"
                             % (self.header_size + end, self.file_size))
        for e in entries:
            e["data_offset"] = self.header_size + e["offset"]
        self.entries = entries
        return self

    def read_entry(self, name):
        for e in self.entries:
            if e["path"] == name:
                return self.read_at(e["data_offset"], e["size"])
        return None

    def entry(self, name):
        for e in self.entries:
            if e["path"] == name:
                return e
        return None

    def find_endswith(self, suffix):
        for e in self.entries:
            if e["path"].endswith(suffix):
                return e
        return None


# --------------------------------------------------------------------------
# TEX 头解析（流式：头 256B + 尾 8KB）
# --------------------------------------------------------------------------
def scan_tex(head, tail, size, path, mip_block2=None):
    """解析一个 .tex 的头部信息。head>=256B，tail 为文件末尾<=8KB。"""
    item = {"path": path, "size": size, "ok": False}
    if len(head) < 64 or not head.startswith(TEX_MAGIC):
        item["error"] = "缺少 TEXV0005 头"
        return item
    try:
        item["texv"] = cstr(head, 0)
        item["texi"] = cstr(head, 9)
        # 固定头字段（实测偏移；见 docs/we-format-notes.md）
        item["fmt_a"] = i32(head, 18)   # decA 记为 texFormat；样本恒为 0
        item["fmt_b"] = i32(head, 22)   # 实测 2=PNG/未压缩, 7=DXT 压缩
        item["img_width_hdr"] = u32(head, 26)
        item["img_height_hdr"] = u32(head, 30)
        item["tex_width_hdr"] = u32(head, 34)
        item["tex_height_hdr"] = u32(head, 38)
        item["hdr_unknown"] = u32(head, 42)
        idx = head.find(b"TEXB")
        if idx < 0:
            item["error"] = "缺少 TEXB 容器"
            return item
        item["texb"] = cstr(head, idx)
        item["texb_version"] = (int(item["texb"][4:8])
                                if item["texb"][4:8].isdigit() else None)
        be = idx + 9
        item["texb_flags"] = u32(head, be)          # 实测 1 或 2（多页候选）
        item["image_format"] = i32(head, be + 4)    # 13=PNG, -1=压缩纹理
        item["texb_unknown"] = u32(head, be + 8)
        item["mip_count"] = u32(head, be + 12)
        w, h, is_lz4, decomp, nbytes = struct.unpack_from("<IIIII", head, be + 16)
        item.update(width=w, height=h, mip0_is_lz4=bool(is_lz4),
                    mip0_decompressed=decomp, mip0_bytes=nbytes)
        mip0_off = be + 16 + 20
        item["mip0_data_offset"] = mip0_off
        px = head[mip0_off:mip0_off + 12]
        item["is_png"] = px.startswith(PNG_SIG)
        item["is_video"] = len(px) >= 12 and px[4:12] in MP4_BRANDS
        item["image_format_name"] = IMG_FORMAT_NAMES.get(item["image_format"], "?")
        # 数据格式判定：imageFormat=13 -> PNG；-1 -> LZ4 解压后按 bpp 判定
        #   bpp=4 -> RGBA8（[实测] 真实壁纸的彩色纹理）
        #   bpp=1 -> GREY8（[实测] waterwaves/blur 遮罩）
        #   其它 -> 可能是 DXT/BCn（见 docs: decA decodePixels 4/6/7/8/9 分支）
        if item["is_png"]:
            item["data_kind"] = "png"
        elif is_lz4 and w > 0 and h > 0:
            bpp = round(decomp / float(w * h), 3)
            item["mip0_bpp"] = bpp
            item["data_kind"] = {4.0: "rgba8", 1.0: "grey8",
                                 2.0: "rgb16"}.get(bpp, "bpp=%s" % bpp)
        else:
            item["data_kind"] = "raw?"
        ti = tail.rfind(b"TEXS")
        if ti >= 0 and ti + 29 <= len(tail):
            try:
                item["texs"] = cstr(tail, ti)
                item["frame_count"] = u32(tail, ti + 9)
                item["frame_w"] = u32(tail, ti + 13)
                item["frame_h"] = u32(tail, ti + 17)
                item["frame_dur"] = round(f32(tail, ti + 25), 6)
                item["animated"] = True
            except Exception:
                pass
        rest_off = mip0_off + nbytes
        if mip_block2 is not None and rest_off + 24 <= size:
            p0, p1, p2, p3, p4, p5 = struct.unpack_from("<IIIIII", mip_block2, 0)
            if p0 in (1, 2) and 0 < p1 <= 16384 and 0 < p2 <= 16384 \
                    and p3 in (0, 1) and 0 < p5 <= size and p4 > 0:
                item["extra_block"] = {"w": p1, "h": p2, "is_lz4": bool(p3),
                                       "decompressed": p4, "bytes": p5,
                                       "note": "mip0 之后另有数据块（多页/追加块）"}
        item["rest_after_mip0"] = max(0, size - rest_off)
        item["ok"] = True
    except Exception as exc:
        item["error"] = "%s: %s" % (type(exc).__name__, exc)
    return item


def tex_histograms(items):
    keys = ("texb_version", "image_format", "fmt_a", "fmt_b", "data_kind",
            "mip_count", "dims", "frame_dur", "lz4", "png", "video", "animated")
    hist = {k: collections.Counter() for k in keys}
    for it in items:
        if not it.get("ok"):
            hist.setdefault("errors", collections.Counter())["error"] += 1
            continue
        hist["texb_version"][str(it.get("texb_version"))] += 1
        hist["image_format"]["%s(%s)" % (it.get("image_format"),
                                         it.get("image_format_name"))] += 1
        hist["fmt_a"][str(it.get("fmt_a"))] += 1
        hist["fmt_b"][str(it.get("fmt_b"))] += 1
        hist["data_kind"][str(it.get("data_kind"))] += 1
        hist["mip_count"][str(it.get("mip_count"))] += 1
        hist["dims"]["%sx%s" % (it.get("width"), it.get("height"))] += 1
        if it.get("animated"):
            hist["frame_dur"]["%s s x%s" % (it.get("frame_dur"),
                                            it.get("frame_count"))] += 1
            hist["animated"]["yes"] += 1
        hist["lz4"]["LZ4" if it.get("mip0_is_lz4") else "raw"] += 1
        hist["png"]["PNG" if it.get("is_png") else "非PNG"] += 1
        if it.get("is_video"):
            hist["video"]["mp4"] += 1
    return {k: dict(v) for k, v in hist.items()}


# --------------------------------------------------------------------------
# JSON 资源解析
# --------------------------------------------------------------------------
def parse_json_bytes(b):
    try:
        return json.loads(b.decode("utf-8-sig", "replace"))
    except Exception:
        return None


def visible_info(o):
    v = o.get("visible", True)
    if isinstance(v, dict):
        user = v.get("user")
        out = {"value": bool(v.get("value", True)), "kind": "user"}
        if isinstance(user, str):
            # 旧格式: user 是用户属性名（不是 action 条件值）
            out["name"] = user
            out["legacy_user"] = True
        elif isinstance(user, dict):
            out["condition"] = user.get("condition")
            out["name"] = user.get("name")
        elif isinstance(user, list):
            out["condition"] = [str(x.get("condition", x)) if isinstance(x, dict)
                                else str(x) for x in user]
        return out
    return {"value": bool(v), "kind": "bool"}


def summarize_effect(e):
    eff = {"file": e.get("file"), "visible": e.get("visible", True),
           "pass_count": len(e.get("passes", []) or []), "passes": []}
    for p in e.get("passes", []) or []:
        sp = {}
        if "constantshadervalues" in p:
            sp["csv_keys"] = sorted(p["constantshadervalues"].keys())
        if "combos" in p:
            sp["combos"] = p["combos"]
        if "textures" in p:
            sp["textures"] = p["textures"]
        if sp:
            eff["passes"].append(sp)
    return eff


def summarize_object(o):
    sobj = {
        "id": o.get("id"), "name": o.get("name"),
        "image": o.get("image"), "size": o.get("size"),
        "origin": o.get("origin"), "scale": o.get("scale"),
        "angles": o.get("angles"), "alpha": o.get("alpha"),
        "parallaxDepth": o.get("parallaxDepth"),
        "visible": visible_info(o),
        "effect_count": len(o.get("effects", []) or []),
        "effects": [summarize_effect(e) for e in o.get("effects", []) or []],
    }
    if "text" in o:
        t = o["text"] or {}
        sobj["text"] = {"value": t.get("value"),
                        "has_script": bool(t.get("script")),
                        "script_len": len(t.get("script") or ""),
                        "scriptproperties": t.get("scriptproperties")}
        sobj["font"] = o.get("font")
        sobj["pointsize"] = o.get("pointsize")
        sobj["horizontalalign"] = o.get("horizontalalign")
        sobj["verticalalign"] = o.get("verticalalign")
        if "solid" in o:
            sobj["solid"] = o["solid"]
    if "sound" in o:
        sobj["sound"] = o["sound"]
        sobj["playbackmode"] = o.get("playbackmode")
        sobj["startsilent"] = o.get("startsilent")
        if isinstance(o.get("volume"), dict):
            vol = o["volume"]
            sobj["volume"] = {"value": vol.get("value"),
                              "has_script": bool(vol.get("script"))}
            script = vol.get("script") or ""
            m = re.search(r"THIS_VALUE\s*=\s*['\"]([^'\"]*)['\"]", script)
            if m:
                sobj["volume"]["this_value"] = m.group(1)
            m = re.search(r"userProperties\.(\w+)", script)
            if m:
                sobj["volume"]["user_property"] = m.group(1)
    if "config" in o:
        sobj["config"] = o["config"]
    if sobj["image"]:
        sobj["layer_kind"] = "texture"
    elif "text" in o:
        sobj["layer_kind"] = "text"
    elif "sound" in o:
        sobj["layer_kind"] = "sound"
    elif sobj["effect_count"]:
        sobj["layer_kind"] = "effect_only"
    else:
        sobj["layer_kind"] = "other"
    return sobj


def summarize_model(m, path):
    return {"path": path, "material": m.get("material"),
            "autosize": m.get("autosize", False),
            "width": m.get("width"), "height": m.get("height"),
            "cropoffset": m.get("cropoffset"), "nopadding": m.get("nopadding"),
            "has_geometry": any(k in m for k in ("vertices", "uvs", "indices",
                                                 "vertexcount"))}


def summarize_material(m, path):
    out = {"path": path, "passes": [], "shaders": [], "all_combos": {},
           "all_textures": [], "csv_key_union": []}
    csv_union = set()
    for p in m.get("passes", []) or []:
        sp = {"shader": p.get("shader"), "blending": p.get("blending"),
              "cullmode": p.get("cullmode"), "depthtest": p.get("depthtest"),
              "depthwrite": p.get("depthwrite"),
              "combos": p.get("combos") or {},
              "textures": p.get("textures") or []}
        css = p.get("constantshadervalues")
        if isinstance(css, dict):
            sp["csv_keys"] = sorted(css.keys())
            csv_union.update(css.keys())
        out["passes"].append(sp)
        if p.get("shader"):
            out["shaders"].append(p["shader"])
        for k, v in (p.get("combos") or {}).items():
            out["all_combos"].setdefault(k, []).append(v)
        for t in p.get("textures") or []:
            if t and t != "null":
                out["all_textures"].append(t)
    out["csv_key_union"] = sorted(csv_union)
    return out


def summarize_effect_json(e, path):
    return {"path": path,
            "version": e.get("version"),
            "replacementkey": e.get("replacementkey"),
            "name": e.get("name"), "group": e.get("group"),
            "performance": e.get("performance"),
            "pass_count": len(e.get("passes", []) or []),
            "materials": [p.get("material") for p in e.get("passes", []) or []
                          if p.get("material")],
            "fbos": e.get("fbos"),
            "dependencies": e.get("dependencies") or [],
            "gizmos": e.get("gizmos") or []}


# --------------------------------------------------------------------------
# 统一数据源
# --------------------------------------------------------------------------
class PkgSource:
    kind = "pkg"

    def __init__(self, pkg_path):
        self.pkg_path = pkg_path
        self.pkg = Pkg(pkg_path).load_header()

    def entries(self):
        return self.pkg.entries

    def read(self, name):
        return self.pkg.read_entry(name)

    def tex_probe(self, entry):
        head = self.pkg.read_at(entry["data_offset"], min(256, entry["size"]))
        tail = self.pkg.read_at(entry["data_offset"] + max(0, entry["size"] - 8192),
                                min(8192, entry["size"]))
        block2 = None
        if head.startswith(TEX_MAGIC):
            idx = head.find(b"TEXB")
            if idx >= 0:
                try:
                    nbytes = u32(head, idx + 9 + 32)
                    rest = idx + 9 + 16 + 20 + nbytes
                    if rest + 24 <= entry["size"]:
                        block2 = self.pkg.read_at(entry["data_offset"] + rest, 24)
                except Exception:
                    pass
        return scan_tex(head, tail, entry["size"], entry["path"], block2)

    def close(self):
        self.pkg.close()


class DirSource:
    kind = "dir"

    def __init__(self, root):
        self.root = os.path.abspath(root)
        self.files = []
        for dirpath, _dirnames, filenames in os.walk(self.root):
            for fn in filenames:
                full = os.path.join(dirpath, fn)
                rel = os.path.relpath(full, self.root).replace(os.sep, "/")
                self.files.append({"path": rel, "full": full,
                                   "size": os.path.getsize(full)})
        self.files.sort(key=lambda e: e["path"])

    def entries(self):
        return self.files

    def read(self, name):
        for e in self.files:
            if e["path"] == name:
                with open(e["full"], "rb") as f:
                    return f.read()
        return None

    def tex_probe(self, entry):
        with open(entry["full"], "rb") as f:
            head = f.read(min(256, entry["size"]))
            f.seek(max(0, entry["size"] - 8192))
            tail = f.read(min(8192, entry["size"]))
            block2 = None
            if head.startswith(TEX_MAGIC):
                idx = head.find(b"TEXB")
                if idx >= 0:
                    try:
                        nbytes = u32(head, idx + 9 + 32)
                        rest = idx + 9 + 16 + 20 + nbytes
                        if rest + 24 <= entry["size"]:
                            f.seek(rest)
                            block2 = f.read(24)
                    except Exception:
                        pass
        return scan_tex(head, tail, entry["size"], entry["path"], block2)

    def close(self):
        pass


def build_source(path):
    if os.path.isdir(path):
        return DirSource(path)
    return PkgSource(path)


def find_project_json(src, pkg_path):
    """project.json 在 .pkg 的同级目录（WE 的 project.json 不进 scene.pkg）。"""
    cands = []
    if pkg_path:
        cands.append(os.path.join(os.path.dirname(os.path.abspath(pkg_path)),
                                  "project.json"))
    if src.kind == "dir":
        cands.append(os.path.join(src.root, "project.json"))
        cands.append(os.path.join(os.path.dirname(src.root), "project.json"))
    for c in cands:
        if os.path.isfile(c):
            try:
                with open(c, "rb") as f:
                    data = parse_json_bytes(f.read())
                if data is not None:
                    data["__path__"] = c
                    return data
            except Exception:
                continue
    return None


def summarize_project(p):
    if not p:
        return None
    props = ((p.get("general") or {}).get("properties") or {})
    out = {"path": p.get("__path__"), "title": p.get("title"),
           "type": p.get("type"), "version": p.get("version"),
           "file": p.get("file"), "preview": p.get("preview"),
           "contentrating": p.get("contentrating"),
           "tags": p.get("tags"),
           "supportsaudioprocessing": (p.get("general") or {}).get(
               "supportsaudioprocessing", False),
           "properties": {}}
    for k, v in props.items():
        if not isinstance(v, dict):
            continue
        info = {"type": v.get("type"), "value": v.get("value"),
                "text": v.get("text"), "order": v.get("order")}
        if v.get("type") == "combo":
            opts = v.get("options") or []
            info["option_count"] = len(opts)
            info["options"] = [{"label": o.get("label"), "value": o.get("value")}
                               for o in opts]
        out["properties"][k] = info
    return out


# --------------------------------------------------------------------------
# 场景层 -> 纹理 解析（给渲染器直接用的几何）
# --------------------------------------------------------------------------
def resolve_layers(scene_objects, models, materials, tex_items, default_action):
    """把 scene objects 解析成渲染层：model/material/texture/帧信息/屏幕矩形。

    坐标公式（[实测]，见 docs/we-format-notes.md 第 6 节）:
      设计画布 3840x2160，y 轴向上，origin 为层中心。
      left = originX - layerW/2 ; top = H - originY - layerH/2
      layerW = frameW * scaleX ; layerH = frameH * scaleY
    """
    H = 2160
    model_by_path = {m["path"]: m for m in models}
    material_by_path = {m["path"]: m for m in materials}
    tex_by_name = {}
    for t in tex_items:
        base = t["path"].rsplit("/", 1)[-1]
        if base.lower().endswith(".tex"):
            tex_by_name.setdefault(base[:-4], t)
    out = []
    for o in scene_objects:
        rec = {"id": o.get("id"), "name": o.get("name"),
               "kind": o.get("layer_kind")}
        vi = o.get("visible") or {}
        visible = bool(vi.get("value", True))
        if vi.get("kind") == "user" and vi.get("condition") is not None:
            visible = visible and str(vi.get("condition")) == str(default_action)
        rec["visible_default_action"] = visible
        if o.get("layer_kind") == "texture":
            model_path = o.get("image")
            rec["model"] = model_path
            model = model_by_path.get(model_path)
            auto = bool(model.get("autosize")) if model else False
            rec["autosize"] = auto
            mat_path = model.get("material") if model else None
            mat = material_by_path.get(mat_path) if mat_path else None
            if mat is None and model_path:
                guess = model_path.replace("models/", "materials/", 1)
                mat = material_by_path.get(guess)
                rec["material_guess"] = guess
            rec["material"] = mat["path"] if mat else None
            tex_name = None
            combos = {}
            if mat and mat["passes"]:
                p0 = mat["passes"][0]
                combos = p0.get("combos") or {}
                for t in p0.get("textures") or []:
                    if t and t != "null":
                        tex_name = t
                        break
            rec["texture"] = tex_name
            rec["spritesheet"] = bool(combos.get("SPRITESHEET"))
            tex = tex_by_name.get(tex_name) if tex_name else None
            rec["tex_path"] = tex["path"] if tex else None
            # 几何
            try:
                ox, oy = [float(x) for x in str(o.get("origin", "0 0")).split()[:2]]
            except Exception:
                ox = oy = 0.0
            try:
                sc = [float(x) for x in str(o.get("scale", "1 1")).split()[:2]]
            except Exception:
                sc = [1.0, 1.0]
            try:
                ang = [float(x) for x in str(o.get("angles", "0 0 0")).split()[:3]]
                rot = ang[2] if len(ang) >= 3 else 0.0
            except Exception:
                rot = 0.0
            frame_w = frame_h = None
            if tex and tex.get("ok"):
                if tex.get("animated"):
                    frame_w, frame_h = tex.get("frame_w"), tex.get("frame_h")
                elif auto:
                    frame_w, frame_h = tex.get("width"), tex.get("height")
                if frame_w is None:
                    frame_w, frame_h = tex.get("width"), tex.get("height")
            if frame_w is None and model:
                frame_w, frame_h = model.get("width"), model.get("height")
            if frame_w is None and not auto:
                # 无纹理的合成层（如 Audio bar 的 composelayer）：用 object.size
                try:
                    sz = [float(x) for x in str(o.get("size", "0 0")).split()[:2]]
                    frame_w, frame_h = sz[0], sz[1]
                except Exception:
                    pass
            if frame_w is None:
                rec["error"] = "无法确定帧尺寸"
                out.append(rec)
                continue
            lw, lh = frame_w * sc[0], frame_h * sc[1]
            rec.update(frame_w=frame_w, frame_h=frame_h,
                       scale=[sc[0], sc[1]], rotation_z=rot,
                       layer_w=round(lw, 3), layer_h=round(lh, 3),
                       left_design=round(ox - lw / 2.0, 3),
                       top_design=round(H - oy - lh / 2.0, 3),
                       origin=[ox, oy],
                       left_1080=round((ox - lw / 2.0) * 0.5, 3),
                       top_1080=round((H - oy - lh / 2.0) * 0.5, 3),
                       w_1080=round(lw * 0.5, 3), h_1080=round(lh * 0.5, 3))
            if tex and tex.get("ok"):
                rec.update(tex_w=tex.get("width"), tex_h=tex.get("height"),
                           tex_lz4=bool(tex.get("mip0_is_lz4")),
                           tex_png=bool(tex.get("is_png")),
                           tex_image_format=tex.get("image_format"),
                           frames=tex.get("frame_count"),
                           frame_dur=tex.get("frame_dur"),
                           tex_pages=tex.get("texb_flags"))
                if tex.get("frame_count"):
                    rec["frame_count"] = tex["frame_count"]
                    if tex.get("texb_flags") == 2:
                        rec["frame_pages"] = 2
                        rec["frame_count_note"] = (
                            "多页图集: 页0 %dx%d 帧 + 页1; 只解页0 会少帧"
                            % (tex["width"] // frame_w if frame_w else 0,
                               tex["height"] // frame_h if frame_h else 0))
                elif rec["spritesheet"] and tex.get("width") and frame_w:
                    rec["frame_count"] = ((tex["width"] // frame_w) *
                                          (tex["height"] // frame_h))
                    rec["frame_count_note"] = "由 cols*rows 推断（无 TEXS）"
                elif tex.get("texb_flags") == 2:
                    rec["frame_count"] = ((tex["width"] // frame_w) *
                                          (tex["height"] // frame_h))
                else:
                    rec["frame_count"] = 1
        elif o.get("layer_kind") == "text":
            rec["text_value"] = (o.get("text") or {}).get("value")
            rec["font"] = o.get("font")
            try:
                sz = [float(x) for x in str(o.get("size", "0 0")).split()[:2]]
                ox, oy = [float(x) for x in str(o.get("origin", "0 0")).split()[:2]]
                sc = [float(x) for x in str(o.get("scale", "1 1")).split()[:2]]
                lw, lh = sz[0] * sc[0], sz[1] * sc[1]
                rec.update(layer_w=round(lw, 3), layer_h=round(lh, 3),
                           left_design=round(ox - lw / 2.0, 3),
                           top_design=round(H - oy - lh / 2.0, 3),
                           left_1080=round((ox - lw / 2.0) * 0.5, 3),
                           top_1080=round((H - oy - lh / 2.0) * 0.5, 3),
                           w_1080=round(lw * 0.5, 3),
                           h_1080=round(lh * 0.5, 3))
            except Exception:
                pass
        elif o.get("layer_kind") == "sound":
            rec["sound"] = o.get("sound")
        out.append(rec)
    return out


# --------------------------------------------------------------------------
# 扫描主流程
# --------------------------------------------------------------------------
def default_name(src, path):
    base = os.path.basename(os.path.abspath(path))
    if src.kind == "pkg":
        stem = os.path.splitext(base)[0]
        if stem.lower() in ("scene", "pkg", "we"):
            parent = os.path.basename(os.path.dirname(os.path.abspath(path)))
            stem = parent if parent else stem
        base = stem + "_pkg"
    return re.sub(r"[^\w.\-]+", "_", base, flags=re.UNICODE).strip("_")[:80] or "scan"


def scan(path, outdir=None):
    src = build_source(path)
    pkg_path = getattr(src, "pkg_path", None)
    entries = src.entries()
    name = default_name(src, path)
    warnings = []
    result = {"tool": "pkgscan.py", "tool_version": TOOL_VERSION,
              "generated": now_iso(), "input": os.path.abspath(path),
              "input_kind": src.kind, "name": name,
              "entry_count": len(entries)}

    if src.kind == "pkg":
        result["file_size"] = src.pkg.file_size
        result["pkg"] = {"magic": src.pkg.magic, "format": src.pkg.format,
                         "pkg_version": src.pkg.pkg_version,
                         "header_size": src.pkg.header_size,
                         "file_size": src.pkg.file_size,
                         "entry_count": len(entries),
                         "data_region_bytes": (src.pkg.file_size
                                               - src.pkg.header_size),
                         "entries": entries}
    else:
        result["file_size"] = sum(e["size"] for e in entries)
        result["pkg"] = None

    ext_hist = collections.Counter()
    top_dirs = collections.Counter()
    top_bytes = collections.Counter()
    for e in entries:
        ext = os.path.splitext(e["path"])[1].lower()
        ext_hist[ext or "(none)"] += 1
        top = e["path"].split("/")[0] if "/" in e["path"] else "(root)"
        top_dirs[top] += 1
        top_bytes[top] += e["size"]
    result["file_stats"] = {
        "ext_histogram": dict(ext_hist),
        "top_dirs": [{"dir": d, "count": top_dirs[d], "bytes": top_bytes[d]}
                     for d in sorted(top_dirs, key=lambda x: -top_bytes[x])],
        "total_entry_bytes": sum(e["size"] for e in entries),
    }

    result["project"] = summarize_project(find_project_json(src, pkg_path))
    if result["project"] is None:
        warnings.append("未找到 project.json（pkg 同级目录/解包目录），action/music 属性未知")

    scene_raw = src.read("scene.json")
    scene = parse_json_bytes(scene_raw) if scene_raw else None
    if scene is None:
        warnings.append("包内缺少 scene.json（可能是视频壁纸或包损坏）")
        result["scene"] = None
    else:
        objects = scene.get("objects") or []
        sobjs = [summarize_object(o) for o in objects]
        general = scene.get("general") or {}
        gkeep = {k: general.get(k) for k in (
            "bloom", "hdr", "cameraparallax", "cameraparallaxamount",
            "camerafade", "camerashake", "clearenabled", "clearcolor",
            "ambientcolor", "skylightcolor", "fov", "zoom", "nearz", "farz",
            "orthogonalprojection", "windenabled", "windstrength",
            "gravitydirection", "gravitystrength")
            if k in general}
        actions = {}
        proj = result["project"]
        action_values = []
        if proj and "action" in proj.get("properties", {}):
            action_values = [o["value"] for o in proj["properties"]["action"]
                             .get("options", [])]
        if not action_values:
            # project.json 缺失时，从 visible.user.condition 反推动作枚举
            conds = set()
            for o in sobjs:
                vi = o["visible"]
                if vi.get("kind") != "user":
                    continue
                if vi.get("name") not in (None, "action"):
                    continue  # 其它用户属性开关不算动作
                cond = vi.get("condition")
                for c in (cond if isinstance(cond, list) else [cond]):
                    if c is not None and str(c).isdigit():
                        conds.add(str(c))
            action_values = sorted(conds) or ["1"]
        for av in action_values:
            visible = []
            for o in sobjs:
                vi = o["visible"]
                if vi["kind"] == "bool":
                    if vi["value"]:
                        visible.append(o.get("name"))
                else:
                    cond = vi.get("condition")
                    if cond is None:
                        ok = True  # 旧格式/无条件的用户属性: 按 value 处理
                    elif isinstance(cond, list):
                        ok = str(av) in [str(c) for c in cond]
                    else:
                        ok = str(cond) == str(av)
                    if ok and vi["value"]:
                        visible.append(o.get("name"))
            actions[str(av)] = {"visible_object_count": len(visible),
                                "visible_names": visible}
        result["scene"] = {
            "version": scene.get("version"),
            "object_count": len(sobjs),
            "camera": scene.get("camera"),
            "general": gkeep,
            "objects": sobjs,
            "actions": actions,
        }
        models = []
        for e in entries:
            if e["path"].startswith("models/") and e["path"].endswith(".json"):
                d = parse_json_bytes(src.read(e["path"]) or b"")
                if d is not None:
                    models.append(summarize_model(d, e["path"]))
        materials = []
        for e in entries:
            if e["path"].startswith("materials/") and e["path"].endswith(".json"):
                d = parse_json_bytes(src.read(e["path"]) or b"")
                if d is not None:
                    materials.append(summarize_material(d, e["path"]))
        result["models"] = models
        result["materials"] = materials
        eff_paths = []
        for o in objects:
            for eff in o.get("effects", []) or []:
                if eff.get("file"):
                    eff_paths.append(eff["file"])
        for e in entries:
            if e["path"].startswith("effects/") and e["path"].endswith("effect.json"):
                if e["path"] not in eff_paths:
                    eff_paths.append(e["path"])
        effects = []
        for p in eff_paths:
            d = parse_json_bytes(src.read(p) or b"")
            if d is not None:
                effects.append(summarize_effect_json(d, p))
        result["effects"] = effects
        eff_freq = collections.Counter()
        for o in objects:
            for eff in o.get("effects", []) or []:
                f = eff.get("file") or ""
                key = f.split("/effect.json")[0].split("/")[-1]
                eff_freq["%s (%s)" % (key, f)] += 1
        result["effect_usage"] = dict(eff_freq)
    for k in ("effects", "models", "materials"):
        result.setdefault(k, [])
    result.setdefault("effect_usage", {})

    tex_entries = [e for e in entries if e["path"].lower().endswith(".tex")]
    tex_items = []
    for e in tex_entries:
        try:
            tex_items.append(src.tex_probe(e))
        except Exception as exc:
            tex_items.append({"path": e["path"], "size": e["size"], "ok": False,
                              "error": "%s: %s" % (type(exc).__name__, exc)})
    result["textures"] = {"count": len(tex_items),
                          "histograms": tex_histograms(tex_items),
                          "items": tex_items}

    # ---- 场景层 -> 纹理 -> 屏幕矩形（给渲染器直接用的几何）----
    proj = result.get("project") or {}
    action_prop = (proj.get("properties") or {}).get("action") or {}
    default_action = str(action_prop.get("value") or "1")
    result["default_action"] = default_action
    result["layers"] = resolve_layers(
        (result.get("scene") or {}).get("objects") or [],
        result["models"], result["materials"], tex_items, default_action)

    sounds = [e for e in entries if e["path"].lower().endswith(
        (".mp3", ".ogg", ".wav", ".flac", ".m4a"))]
    result["sounds"] = {
        "count": len(sounds),
        "total_bytes": sum(e["size"] for e in sounds),
        "items": [{"path": e["path"], "size": e["size"]} for e in sounds],
    }
    if not sounds and result["project"] and result["project"].get(
            "supportsaudioprocessing"):
        warnings.append("project.json 声明 supportsaudioprocessing=true，但包内无音频文件")

    shader_hist = collections.Counter()
    for m in result["materials"]:
        for s in m["shaders"]:
            shader_hist[s] += 1
    result["shader_histogram"] = dict(shader_hist)
    result["warnings"] = warnings
    src.close()
    return result, name


# --------------------------------------------------------------------------
# 报告
# --------------------------------------------------------------------------
def md_table(headers, rows):
    out = ["| " + " | ".join(headers) + " |",
           "|" + "|".join(["---"] * len(headers)) + "|"]
    for r in rows:
        out.append("| " + " | ".join(str(x) for x in r) + " |")
    return "\n".join(out)


def write_report(res, path):
    L = []
    A = L.append
    A("# WE 包体检报告: %s" % res["name"])
    A("")
    A("- 输入: %s (%s)" % (res["input"], res["input_kind"]))
    A("- 生成时间: %s" % res["generated"])
    A("- 工具: tools/pkgscan.py v%d（只读、流式）" % TOOL_VERSION)
    A("")
    if res.get("warnings"):
        A("## 警告")
        for w in res["warnings"]:
            A("- WARN: %s" % w)
        A("")
    pkg = res.get("pkg")
    A("## 1. 包结构")
    A("")
    if pkg:
        A(md_table(["项", "值"], [
            ["magic", pkg["magic"]],
            ["格式", pkg["format"] + (" (桌面 PKGV)" if pkg["format"] == "PKGV"
                                      else " (移动 PKGM/ETC2)")],
            ["版本号", pkg["pkg_version"]],
            ["条目数", pkg["entry_count"]],
            ["包头大小", "%d B" % pkg["header_size"]],
            ["文件大小", "%d B (%s)" % (pkg["file_size"], human_bytes(pkg["file_size"]))],
            ["数据区", "%d B" % pkg["data_region_bytes"]],
        ]))
        A("")
    else:
        A("输入是解包目录，共 %d 个文件、%s。" %
          (res["entry_count"], human_bytes(res["file_size"])))
        A("")
    A("按扩展名: %s" % json.dumps(res["file_stats"]["ext_histogram"],
                                  ensure_ascii=False))
    A("")
    A("按顶层目录（字节数）:")
    A("")
    A(md_table(["目录", "条目数", "字节数"],
               [[d["dir"], d["count"], human_bytes(d["bytes"])]
                for d in res["file_stats"]["top_dirs"]]))
    A("")

    proj = res.get("project")
    A("## 2. project.json")
    A("")
    if proj:
        A("- 标题: %s" % proj.get("title"))
        A("- 类型: %s / file=%s / 版本=%s" % (proj.get("type"), proj.get("file"),
                                              proj.get("version")))
        A("- supportsaudioprocessing: %s" % proj.get("supportsaudioprocessing"))
        A("")
        if proj.get("properties"):
            A(md_table(["属性", "type", "默认值", "选项数", "说明"],
                       [[k, v.get("type"), v.get("value"),
                         v.get("option_count", "-"), v.get("text") or ""]
                        for k, v in proj["properties"].items()]))
            for k, v in proj["properties"].items():
                if v.get("options"):
                    A("")
                    A("- %s 选项: %s" % (k, ", ".join(
                        "%s=%s" % (o["label"], o["value"]) for o in v["options"])))
        else:
            A("(无 general.properties)")
    else:
        A("未找到 project.json。")
    A("")

    scene = res.get("scene")
    A("## 3. scene.json")
    A("")
    if scene:
        A("- scene 版本: %s；对象数: %d" % (scene.get("version"),
                                            scene.get("object_count")))
        A("- camera: %s" % json.dumps(scene.get("camera"), ensure_ascii=False))
        A("- general(关键项): %s" % json.dumps(scene.get("general"),
                                              ensure_ascii=False))
        A("")
        A("### 每层摘要")
        A("")
        rows = []
        for o in scene["objects"]:
            img = o.get("image")
            if not img and o.get("text"):
                img = "text:" + str(o["text"].get("value"))[:18]
            rows.append([o["id"], o.get("name"), o.get("layer_kind"),
                         img or "-", o.get("size"), o.get("origin"),
                         o.get("scale") or "(none=1)",
                         json.dumps(o["visible"], ensure_ascii=False),
                         o["effect_count"]])
        A(md_table(["id", "name", "kind", "image/text", "size", "origin",
                    "scale", "visible", "effects"], rows))
        if scene.get("actions"):
            A("")
            A("### 动作可见性")
            A("")
            A(md_table(["action", "可见层数", "可见层"],
                       [[a, v["visible_object_count"],
                         ", ".join(v["visible_names"])]
                        for a, v in scene["actions"].items()]))
    else:
        A("无 scene.json。")
    A("")

    A("## 4. models（%d）" % len(res.get("models", [])))
    A("")
    if res.get("models"):
        A(md_table(["path", "material", "autosize", "width x height",
                    "cropoffset", "geometry"],
                   [[m["path"], m.get("material"), m.get("autosize"),
                     "%s x %s" % (m.get("width"), m.get("height")),
                     m.get("cropoffset"), m.get("has_geometry")]
                    for m in res["models"]]))
    else:
        A("(无)")
    A("")

    A("## 5. materials（%d）" % len(res.get("materials", [])))
    A("")
    if res.get("materials"):
        A(md_table(["path", "shader(s)", "blending", "combos", "textures",
                    "csv keys"],
                   [[m["path"], ",".join(m["shaders"]),
                     ",".join(sorted({p.get("blending") or "-"
                                      for p in m["passes"]})),
                     json.dumps({k: v[0] for k, v in m["all_combos"].items()},
                                ensure_ascii=False),
                     ",".join(m["all_textures"]),
                     ",".join(m["csv_key_union"]) or "-"]
                    for m in res["materials"]]))
    else:
        A("(无)")
    A("")
    A("Shader 使用频次: %s" % json.dumps(res.get("shader_histogram"),
                                         ensure_ascii=False))
    A("")

    A("## 6. 纹理 .tex（%d）" % res["textures"]["count"])
    A("")
    hist = res["textures"]["histograms"]
    A("### 头字段直方图")
    A("")
    A("~~~")
    for k in ("texb_version", "image_format", "fmt_a", "fmt_b", "data_kind",
              "mip_count", "dims", "frame_dur", "lz4", "png", "video"):
        if k in hist:
            A("%-14s %s" % (k + ":", json.dumps(hist[k], ensure_ascii=False)))
    A("~~~")
    A("")
    A("### 逐文件")
    A("")
    rows = []
    for it in res["textures"]["items"]:
        if it.get("ok"):
            rows.append([it["path"], human_bytes(it["size"]),
                         it.get("texb"), it.get("image_format_name"),
                         "%sx%s" % (it.get("width"), it.get("height")),
                         it.get("data_kind") or "-",
                         "PNG" if it.get("is_png") else "",
                         "%s s x%s" % (it.get("frame_dur"),
                                       it.get("frame_count"))
                         if it.get("animated") else "",
                         it.get("mip_count"), it.get("texb_flags")])
        else:
            rows.append([it["path"], human_bytes(it["size"]), "ERR",
                         it.get("error", ""), "", "", "", "", "", ""])
    A(md_table(["path", "size", "TEXB", "imageFormat", "dims", "数据格式", "内嵌",
                "序列帧", "mips", "flags"], rows))
    A("")
    A("> 说明 [实测]: imageFormat=13 -> mip0 是完整 PNG; imageFormat=-1 -> LZ4 块，")
    A("> 解压后长度 bpp=decompressed/(w*h): 4=RGBA8, 1=GREY8(遮罩)。本样本 10 个 LZ4")
    A("> 纹理中 5 个 RGBA8、5 个 GREY8（遮罩），没有 DXT。fmt_a(@18)/fmt_b(@22) 语义未定，仅作相关：")
    A("> RGBA8 纹理 fmt_a=0/fmt_b=7；GREY8 遮罩 fmt_a=9/fmt_b=2；PNG 纹理 fmt_a=0/fmt_b=2。")
    A("")

    A("## 6.5 场景层解析（默认 action = %s，坐标 y-up，输出 1080p）"
      % res.get("default_action", "1"))
    A("")
    rows = []
    for lyr in res.get("layers", []):
        if lyr.get("kind") == "texture":
            rows.append([lyr.get("id"), lyr.get("name"), "texture",
                         lyr.get("texture") or "-",
                         "x".join(str(x) for x in (lyr.get("frame_w"),
                                                   lyr.get("frame_h")) if x),
                         lyr.get("frame_count"),
                         lyr.get("frame_dur") or "-",
                         "yes" if lyr.get("visible_default_action") else "no",
                         "(%s,%s) %sx%s" % (lyr.get("left_1080"),
                                            lyr.get("top_1080"),
                                            lyr.get("w_1080"), lyr.get("h_1080"))])
        elif lyr.get("kind") == "text":
            rows.append([lyr.get("id"), lyr.get("name"), "text",
                         "value=" + str(lyr.get("text_value"))[:20],
                         "font=" + str(lyr.get("font")), 1, "-", "-",
                         "(%s,%s) %sx%s" % (lyr.get("left_1080"),
                                            lyr.get("top_1080"),
                                            lyr.get("w_1080"), lyr.get("h_1080"))])
        elif lyr.get("kind") == "sound":
            rows.append([lyr.get("id"), lyr.get("name"), "sound", "-", "-", "-",
                         "-", "-", "-"])
    A(md_table(["id", "name", "kind", "texture/frame", "frame w x h",
                "frames", "frameDur", "visible", "rect@{1080}"], rows))
    A("")
    A("> rect 为设计坐标（1080p 下再乘 0.5 已算好最后一列）；坐标公式见 docs/we-format-notes.md 第 6 节。")
    A("")

    A("## 7. effects（%d）" % len(res.get("effects", [])))
    A("")
    if res.get("effects"):
        A(md_table(["path", "replacementkey", "performance", "passes",
                    "fbos", "materials"],
                   [[e["path"], e.get("replacementkey"), e.get("performance"),
                     e["pass_count"], len(e.get("fbos") or []),
                     ",".join(e.get("materials") or [])]
                    for e in res["effects"]]))
        A("")
        A("scene 引用频次: %s" % json.dumps(res.get("effect_usage"),
                                            ensure_ascii=False))
    else:
        A("(无)")
    A("")

    A("## 8. 音频（%d）" % res["sounds"]["count"])
    A("")
    if res["sounds"]["count"]:
        A("总计 %s" % human_bytes(res["sounds"]["total_bytes"]))
        A("")
        A(md_table(["path", "size"],
                   [[s["path"], human_bytes(s["size"])]
                    for s in res["sounds"]["items"]]))
    else:
        A("(无)")
    A("")
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(L) + "\n")


def main(argv=None):
    ap = argparse.ArgumentParser(
        description="Wallpaper Engine .pkg / 解包目录体检（只读、流式）")
    ap.add_argument("path", help="scene.pkg 路径或解包目录")
    ap.add_argument("-o", "--outdir", default="/tmp/pkgscan",
                    help="输出目录（默认 /tmp/pkgscan）")
    args = ap.parse_args(argv)
    os.makedirs(args.outdir, exist_ok=True)
    try:
        res, name = scan(args.path, args.outdir)
    except Exception as exc:
        print("[pkgscan] 解析失败: %s: %s" % (type(exc).__name__, exc),
              file=sys.stderr)
        return 2
    jpath = os.path.join(args.outdir, name + ".json")
    rpath = os.path.join(args.outdir, name + ".report.md")
    with open(jpath, "w", encoding="utf-8") as f:
        json.dump(res, f, ensure_ascii=False, indent=1)
    write_report(res, rpath)

    print("[pkgscan] %s" % res["input"])
    if res.get("pkg"):
        print("  pkg: %s v%d, %d entries, %s, header=%dB"
              % (res["pkg"]["magic"], res["pkg"]["pkg_version"],
                 res["pkg"]["entry_count"], human_bytes(res["file_size"]),
                 res["pkg"]["header_size"]))
    scene = res.get("scene")
    if scene:
        print("  scene: v%s, %d objects, %d actions"
              % (scene.get("version"), scene["object_count"],
                 len(scene.get("actions") or {})))
    print("  textures: %d  %s" % (res["textures"]["count"],
                                  json.dumps(res["textures"]["histograms"]
                                             .get("image_format", {}),
                                             ensure_ascii=False)))
    print("  sounds: %d (%s)" % (res["sounds"]["count"],
                                 human_bytes(res["sounds"]["total_bytes"])))
    if res.get("warnings"):
        print("  warnings: %s" % "; ".join(res["warnings"]))
    print("  -> %s" % jpath)
    print("  -> %s" % rpath)
    return 0


if __name__ == "__main__":
    sys.exit(main())
