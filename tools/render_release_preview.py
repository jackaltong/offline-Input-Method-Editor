#!/usr/bin/env python3
"""Compose release 1.23 previews from actual Robolectric Canvas captures."""
import argparse
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

parser = argparse.ArgumentParser()
parser.add_argument("--current", type=Path, default=Path("/tmp/minime-previews-1.23.0"))
parser.add_argument("--before", type=Path, required=True)
parser.add_argument("--output", type=Path, default=Path("/workspace"))
args = parser.parse_args()
args.output.mkdir(parents=True, exist_ok=True)
FONT = "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc"
BG, INK, MUTED, BLUE = "#f5f6f8", "#17253b", "#647185", "#315fbe"


def text(draw, xy, value, size=24, color=INK):
    draw.text(xy, value, font=ImageFont.truetype(FONT, size), fill=color)


def screenshot(canvas, path, x, y, scale=1.5):
    im = Image.open(path).convert("RGBA")
    im = im.resize((round(im.width * scale), round(im.height * scale)), Image.Resampling.LANCZOS)
    canvas.paste(im, (x, y), im)
    return im.height


canvas = Image.new("RGB", (1280, 2130), BG)
d = ImageDraw.Draw(canvas)
text(d, (60, 35), "MiniIME 1.23 · 回车布局前后对比", 40)
text(d, (60, 94), "原生界面截图 · 360dp 宽度 · 左：1.22 / 右：1.23", 22, MUTED)
rows = [
    ("九键拼音", "回车统一为 64×48dp，保持右下位置", "01-nine-idle.png", "release-nine.png", 155),
    ("数字键盘", "返回 / 0 / 删除；回车移到底部右下角", "06-numbers.png", "release-numbers.png", 765),
    ("符号键盘", "取消回车，底部空格加宽", "07-symbols.png", "release-symbols.png", 1405),
]
for title, desc, before, after, y in rows:
    text(d, (60, y), title, 29)
    text(d, (245, y + 4), desc, 22, MUTED)
    text(d, (60, y + 48), "改动前", 20, MUTED)
    text(d, (675, y + 48), "改动后", 20, BLUE)
    screenshot(canvas, args.before / before, 60, y + 83)
    screenshot(canvas, args.current / after, 675, y + 83)
text(d, (60, 2084), "截图由 Robolectric 原生绘制；未进行真机安装验证。", 19, MUTED)
canvas.save(args.output / "MiniIME-1.23.0-comparison.png")

canvas = Image.new("RGB", (1280, 1610), BG)
d = ImageDraw.Draw(canvas)
text(d, (60, 35), "MiniIME 1.23 · 分词、拼音回车与词库", 40)
text(d, (60, 94), "以下均为新版实际界面；回车结果已通过输入框测试。", 22, MUTED)
tiles = [
    (60, 160, "全拼：光标处分词", "i 后点分词 → xi'an，直接显示西安", "release-full-split.png"),
    (675, 160, "九键：同样按光标分词", "原始 9426 保留，候选遵守 xi'an 边界", "release-nine-split.png"),
    (60, 860, "回车输入字母 de", "全拼 de / 九键 33：回车 → de；空格 → 的", "release-full-de.png"),
    (675, 860, "九键补入「市销率」", "输入 shixiaolv 对应按键，市销率为首候选", "release-financial.png"),
]
for x, y, title, desc, filename in tiles:
    text(d, (x, y), title, 29)
    text(d, (x, y + 45), desc, 21, MUTED)
    screenshot(canvas, args.current / filename, x, y + 92)
text(d, (60, 1565), "文字/数字右下回车 64×48dp；符号页不设回车。", 20, MUTED)
canvas.save(args.output / "MiniIME-1.23.0-preview.png")
