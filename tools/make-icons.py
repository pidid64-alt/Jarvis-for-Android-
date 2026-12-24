#!/usr/bin/env python3
"""Собирает иконки приложения из icon_master.png.

Зачем: в 3.0.1 и раньше mipmap-*/ic_launcher.png содержали белые углы —
на тёмном фоне системного окна «Обновить приложение?» это выглядело как
белые обрезки вокруг иконки. Теперь:

* legacy PNG — тёмный скруглённый квадрат с настоящей прозрачностью по углам;
* adaptive icon (mipmap-anydpi-v26) — фон-цвет + эмблема без подложки,
  поэтому маска лаунчера (круг/сквиркл) обрезает ровно то, что нужно.

Требует Pillow: pip install --target /tmp/pylibs pillow
Запуск: PYTHONPATH=/tmp/pylibs python3 tools/make-icons.py
"""
from PIL import Image

MASTER = "icon_master.png"
RES = "app/res"

# плотность → (legacy px, adaptive foreground px)
SIZES = {
    "mdpi": (48, 108),
    "hdpi": (72, 162),
    "xhdpi": (96, 216),
    "xxhdpi": (144, 324),
    "xxxhdpi": (192, 432),
}

BG = (5, 9, 21)          # цвет фона adaptive-иконки (#050915)


def key_out_white(im: Image.Image) -> Image.Image:
    """Белый фон мастера → прозрачность (с мягким краем)."""
    im = im.convert("RGBA")
    px = im.load()
    w, h = im.size
    for y in range(h):
        for x in range(w):
            r, g, b, _ = px[x, y]
            lowest = min(r, g, b)
            if lowest >= 244:
                a = 0
            elif lowest <= 232:
                a = 255
            else:
                a = int((244 - lowest) / 12.0 * 255)
            px[x, y] = (r, g, b, a)
    return im


def emblem_layer(im: Image.Image) -> Image.Image:
    """Эмблема без тёмной подложки: альфа по яркости свечения."""
    im = im.convert("RGBA")
    px = im.load()
    w, h = im.size
    for y in range(h):
        for x in range(w):
            r, g, b, a = px[x, y]
            light = max(r, g, b)
            k = (light - 28) / 142.0
            k = 0.0 if k < 0 else (1.0 if k > 1 else k)
            # радиальное затухание: срезает остатки окантовки квадрата по углам,
            # сам обод и его свечение остаются целыми
            dx = (x - w / 2.0) / (w / 2.0)
            dy = (y - h / 2.0) / (h / 2.0)
            d = (dx * dx + dy * dy) ** 0.5
            if d >= 0.96:
                k = 0.0
            elif d > 0.80:
                k *= (0.96 - d) / 0.16
            px[x, y] = (r, g, b, int(a * k))
    return im


def main() -> None:
    master = Image.open(MASTER).convert("RGB")
    # рабочая область — сам скруглённый квадрат без белых полей
    area = key_out_white(master)
    bbox = area.split()[3].getbbox()
    square = area.crop(bbox)

    # внутри скруглённого квадрата есть чуть светлее окантовка — её срезаем,
    # иначе на адаптивной иконке виден лишний прямоугольник
    margin = int(min(square.size) * 0.035)
    core = square.crop((margin, margin, square.size[0] - margin, square.size[1] - margin))
    emblem = emblem_layer(core)
    glow_box = emblem.split()[3].point(lambda v: 255 if v > 10 else 0).getbbox()
    emblem = emblem.crop(glow_box)

    for density, (legacy_px, fg_px) in SIZES.items():
        legacy = square.resize((legacy_px, legacy_px), Image.LANCZOS)
        legacy.save(f"{RES}/mipmap-{density}/ic_launcher.png")
        legacy.save(f"{RES}/mipmap-{density}/ic_launcher_round.png")

        # adaptive: эмблема на прозрачном холсте, ~66% ширины (безопасная зона)
        side = int(fg_px * 0.68)
        art = emblem.resize((side, side), Image.LANCZOS)
        canvas = Image.new("RGBA", (fg_px, fg_px), (0, 0, 0, 0))
        off = (fg_px - side) // 2
        canvas.alpha_composite(art, (off, off))
        canvas.save(f"{RES}/mipmap-{density}/ic_launcher_foreground.png")
        print(f"{density}: legacy {legacy_px}px, foreground {fg_px}px (эмблема {side}px)")


if __name__ == "__main__":
    main()
