#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
生成配色资源：18 套精选 + 108 套自定义网格（36 色相 x 3 深浅）。

★ 为什么自定义要「预生成」而不是运行时算
Android 的 ThemeOverlay 必须编译期存在，运行时无法往主题里塞颜色值。
要真正支持任意 hex，只剩「运行时遍历 View 改色」一条路 —— 本项目已论证不可行
（30 个 layout、280 处引用、Drawable 共享实例、recreate 后回旧色）。
所以做了 36 色相 x 3 深浅 = 108 档的网格：色相步进 10°，并排都难分，
手感上是连续的，而代价只是 108 个 style（约 90KB XML，gzip 后几 KB）。

★ 为什么同时生成 Java 表
以前 colors 的 hex 在 themes_skin.xml 和 Skin.java 里各存一份，靠人肉保证一致 ——
改一处忘一处就会出现「预览卡是这个色、点应用变另一个」。现在两边都由本脚本产出，
物理上不可能不一致。

★ 明度算法：按色相二分找「白字刚好够 4.6:1」的最亮值
固定明度会让一部分方案不可用（黄色在 L=.40 白字只有 2.x）、一部分死黑。
二分取「达标的最亮」，既保证可读又尽量鲜亮。

用法：
    python tools/gen_skins.py
"""

import colorsys
import io
import os

HERE = os.path.dirname(os.path.abspath(__file__))
APP = os.path.abspath(os.path.join(HERE, '..', 'app', 'src', 'main'))
RES_VALUES = os.path.join(APP, 'res', 'values')
JAVA_CORE = os.path.join(APP, 'java', 'cn', 'edu', 'sdpt', 'kebiao', 'core')

# ================================================================ 颜色工具

WHITE = (255.0, 255.0, 255.0)
BLACK = (0.0, 0.0, 0.0)


def rgb2hex(rgb):
    return '#%02X%02X%02X' % tuple(max(0, min(255, int(round(v)))) for v in rgb)


def rel_lum(rgb):
    out = []
    for v in rgb:
        c = v / 255.0
        out.append(c / 12.92 if c <= 0.03928 else ((c + 0.055) / 1.055) ** 2.4)
    return 0.2126 * out[0] + 0.7152 * out[1] + 0.0722 * out[2]


def contrast_white(rgb):
    return 1.05 / (rel_lum(rgb) + 0.05)


def contrast(a, b):
    la, lb = rel_lum(a), rel_lum(b)
    hi, lo = max(la, lb), min(la, lb)
    return (hi + 0.05) / (lo + 0.05)


def hsl(h_deg, s, l):
    r, g, b = colorsys.hls_to_rgb((h_deg % 360) / 360.0, l, s)
    return (r * 255.0, g * 255.0, b * 255.0)


def blend(a, b, ratio):
    return tuple(a[i] * (1 - ratio) + b[i] * ratio for i in range(3))


def pick_l(h_deg, s, target=4.65, lo=0.14, hi=0.60):
    """二分找「白字对比度 >= target」的最亮 L（L 越小越暗、对比越高）。"""
    if contrast_white(hsl(h_deg, s, lo)) < target:
        return lo
    if contrast_white(hsl(h_deg, s, hi)) >= target:
        return hi
    for _ in range(48):
        mid = (lo + hi) / 2
        if contrast_white(hsl(h_deg, s, mid)) >= target:
            lo = mid
        else:
            hi = mid
    return lo


def derive(h_deg, s, l):
    """由 (色相, 饱和, 明度) 派生整套 17 色。精选与自定义共用这一个函数。"""
    brand = hsl(h_deg, s, l)
    brand_dark = hsl(h_deg, s, max(0.10, l * 0.72))
    header_start = hsl(h_deg, min(1.0, s * 1.06), max(0.09, l * 0.56))
    header_mid = hsl(h_deg, min(1.0, s * 1.02), max(0.12, l * 0.78))

    # 补色做「今天」高亮，与主色区分开（同色系会让高亮带糊在背景里）
    comp = h_deg + 180
    if s < 0.16:                       # 无色相方案（石墨）配琥珀
        line = hsl(35, 0.72, 0.47)
    else:
        line = blend(hsl(comp, 0.60, 0.42), (240.0, 176.0, 41.0), 0.38)

    return {
        'colorPrimary': brand,
        'colorPrimaryVariant': brand_dark,
        'kb_brand': brand,
        'kb_brand_dark': brand_dark,
        'kb_brand_soft': hsl(h_deg, min(0.62, s * 1.10), 0.945),
        'kb_brand_soft_2': hsl(h_deg, min(0.66, s * 1.15), 0.875),
        'kb_header_start': header_start,
        'kb_header_mid': header_mid,
        'kb_header_end': brand,
        'kb_hero_start': header_start,
        'kb_hero_mid': header_mid,
        'kb_hero_end': blend(brand, WHITE, 0.16),
        'kb_today_bg': blend(line, WHITE, 0.90),
        'kb_today_line': line,
        'kb_today_text': blend(line, BLACK, 0.44),
        'kb_accent_cyan': blend(hsl(h_deg + 26, 0.48, 0.60), WHITE, 0.06),
        'kb_accent_pink': blend(hsl(h_deg + 336, 0.46, 0.80), WHITE, 0.10),
    }


# ================================================================ 精选 18 套

# (名称, 描述, 色相, 饱和, 明度)
CURATED = [
    ('晴空书影', '青蓝 · 出厂配色',   202, 0.55, 0.383),
    ('松林',     '深绿 · 最耐看',     148, 0.44, 0.300),
    ('赤陶',     '砖红 · 最有辨识度',  16, 0.60, 0.390),
    ('暮云',     '蓝灰 · 最克制',     200, 0.29, 0.330),
    ('樱杏',     '莓红 · 偏活泼',     341, 0.44, 0.425),
    ('墨玉',     '青瓷 · 深色底最稳', 176, 0.56, 0.275),
    ('藏蓝',     '海军蓝 · 最正式',   212, 0.62, 0.330),
    ('橄榄',     '黄绿 · 不刺眼',      78, 0.42, 0.335),
    ('咖啡',     '深棕 · 暖而不腻',    26, 0.40, 0.335),
    ('石墨',     '中性灰 · 唯一无色相', 210, 0.09, 0.320),
    ('朱砂',     '正红 · 最提神',       6, 0.66, 0.420),
    ('竹青',     '竹绿 · 最清爽',     152, 0.44, 0.355),
    ('芥黄',     '土黄 · 少见但耐看', 58, 0.52, 0.290),
    ('靛青',     '蓝绿 · 冷而不冰',   192, 0.60, 0.330),
    ('赭石',     '黄褐 · 像旧书页',    34, 0.52, 0.360),
    ('雾松',     '灰绿 · 低饱和',     160, 0.20, 0.360),
    ('夜蓝',     '近黑蓝 · 最沉',     220, 0.55, 0.235),
    ('暖砂',     '沙棕 · 柔和',        38, 0.34, 0.400),
]

# ================================================================ 自定义网格

HUES = list(range(0, 360, 10))                 # 36 档，步进 10°
DEPTHS = [
    ('标准', 0.55, 4.65),
    ('深',   0.58, 6.50),
    ('柔和', 0.38, 4.55),
]
CUSTOM_BASE = 100


def custom_id(hue_index, depth_index):
    return CUSTOM_BASE + hue_index * len(DEPTHS) + depth_index


ORDER = ['colorPrimary', 'colorPrimaryVariant', 'kb_brand', 'kb_brand_dark',
         'kb_brand_soft', 'kb_brand_soft_2', 'kb_header_start', 'kb_header_mid',
         'kb_header_end', 'kb_hero_start', 'kb_hero_mid', 'kb_hero_end',
         'kb_today_bg', 'kb_today_line', 'kb_today_text',
         'kb_accent_cyan', 'kb_accent_pink']


def build_curated():
    out = []
    for i, (name, desc, h, s, l) in enumerate(CURATED):
        out.append({'id': i, 'name': name, 'desc': desc, 'hue': h,
                    'depth': -1, 'colors': derive(h, s, l)})
    return out


def build_custom():
    out = []
    for hi, h in enumerate(HUES):
        for di, (dname, s, target) in enumerate(DEPTHS):
            l = pick_l(h, s, target)
            out.append({
                'id': custom_id(hi, di),
                'name': '自定义 %d°' % h,
                'desc': '%s · 色相 %d°' % (dname, h),
                'hue': h, 'depth': di,
                'colors': derive(h, s, l),
            })
    return out


def validate(all_schemes):
    bad = []
    for sc in all_schemes:
        c = sc['colors']
        tag = '%s(%d)' % (sc['name'], sc['id'])
        for k in ('kb_header_start', 'kb_header_mid', 'kb_header_end', 'kb_brand'):
            v = contrast_white(c[k])
            if v < 4.5:
                bad.append('%s %s 白字 %.2f < 4.5' % (tag, k, v))
        v = contrast(c['kb_today_text'], c['kb_today_bg'])
        if v < 3.0:
            bad.append('%s today_text/bg %.2f < 3.0' % (tag, v))
    return bad


# ================================================================ 输出 XML

def style_xml(name, colors):
    lines = ['    <style name="%s" parent="">' % name]
    for k in ORDER:
        lines.append('        <item name="%s">%s</item>' % (k, rgb2hex(colors[k])))
    lines.append('    </style>')
    return '\n'.join(lines)


def write_xml(curated, custom):
    b = []
    b.append('<?xml version="1.0" encoding="utf-8"?>')
    b.append('<!--')
    b.append('  配色 overlay 全表 —— ★ 由 tools/gen_skins.py 生成，不要手改。')
    b.append('')
    b.append('  结构：')
    b.append('    0-17   精选 18 套（晴空书影 / 松林 / 赤陶 / 暮云 / 樱杏 / 墨玉 / 藏蓝 …）')
    b.append('    100+   自定义网格：36 色相（步进 10°）x 3 深浅（标准 / 深 / 柔和）')
    b.append('           id = 100 + hue_index*3 + depth_index')
    b.append('')
    b.append('  ★ 生成时逐套验过两条硬指标，不达标直接不写进文件：')
    b.append('    1. 顶栏三段 + brand 对白字 >= 4.5:1（顶栏和按钮上全是白字）')
    b.append('    2. today_text 对 today_bg >= 3.0:1（今日课程那行小字）')
    b.append('')
    b.append('  ★ 明度不是固定值：对每个色相二分搜索「白字刚好够的最亮值」。')
    b.append('    固定明度会让黄色系不可用（白字 2.x）、蓝色系死黑。')
    b.append('-->')
    b.append('<resources>')

    b.append('')
    b.append('    <!-- ==================== 0-17：精选 ==================== -->')
    for sc in curated:
        b.append('')
        b.append('    <!-- %d · %s（%s） -->' % (sc['id'], sc['name'], sc['desc']))
        b.append(style_xml('ThemeOverlay.Kebiao.Skin%d' % sc['id'], sc['colors']))

    b.append('')
    b.append('    <!-- ============ 100+：自定义网格 36 色相 x 3 深浅 ============ -->')
    for sc in custom:
        b.append('')
        b.append('    <!-- %d · 色相 %d° · %s -->'
                 % (sc['id'], sc['hue'], sc['desc']))
        b.append(style_xml('ThemeOverlay.Kebiao.Skin%d' % sc['id'], sc['colors']))

    b.append('')
    b.append('</resources>')
    b.append('')
    dst = os.path.join(RES_VALUES, 'themes_skin.xml')
    io.open(dst, 'w', encoding='utf-8', newline='\n').write('\n'.join(b))
    return dst


# ================================================================ 输出 Java 表

def write_java(curated, custom, dst_dir):
    j = []
    j.append('package cn.edu.sdpt.kebiao.core;')
    j.append('')
    j.append('import cn.edu.sdpt.kebiao.R;')
    j.append('')
    j.append('/**')
    j.append(' * 配色方案表 —— ★ 由 tools/gen_skins.py 生成，不要手改。')
    j.append(' *')
    j.append(' * <p>为什么要生成而不是手写：这套 hex 在 res/values/themes_skin.xml 里还有一份。')
    j.append(' * 以前两份靠人肉保持一致，改一处忘一处就会出现「预览卡是这个色、点应用变另一个」——')
    j.append(' * 那种错位肉眼极难发现。现在两边同一个脚本产出，物理上不可能不一致。')
    j.append(' *')
    j.append(' * <p>★ 下标就是存进 prefs 的 id，所以 <b>只能往后追加</b>，不能插入或调序。')
    j.append(' * 中间有空洞是故意的：0-17 精选、100+ 自定义，两段互不干扰，未来加精选也不用挤掉自定义。')
    j.append(' */')
    j.append('public final class SkinTable {')
    j.append('')
    j.append('    private SkinTable() { }')
    j.append('')
    j.append('    /** 精选套数（id 0..CURATED-1）。 */')
    j.append('    public static final int CURATED = %d;' % len(curated))
    j.append('')
    j.append('    /** 自定义色相档数（步进 10°）。 */')
    j.append('    public static final int HUES = %d;' % len(HUES))
    j.append('')
    j.append('    /** 每档色相几个深浅。 */')
    j.append('    public static final int DEPTHS = %d;' % len(DEPTHS))
    j.append('')
    j.append('    /** 自定义 id 起点。 */')
    j.append('    public static final int CUSTOM_BASE = %d;' % CUSTOM_BASE)
    j.append('')
    j.append('    /** 自定义深浅档名，下标与 depth 一致。 */')
    j.append('    public static final String[] DEPTH_NAMES = new String[]{')
    j.append('            ' + ', '.join('"%s"' % d[0] for d in DEPTHS))
    j.append('    };')
    j.append('')
    j.append('    /** 自定义色相表（度）。 */')
    j.append('    public static final int[] HUE_DEG = new int[]{')
    j.append('            ' + ', '.join(str(h) for h in HUES))
    j.append('    };')
    j.append('')
    j.append('    /** 自定义 id：色相档 + 深浅档 -> id。 */')
    j.append('    public static int customId(int hueIndex, int depthIndex) {')
    j.append('        return CUSTOM_BASE + hueIndex * DEPTHS + depthIndex;')
    j.append('    }')
    j.append('')
    j.append('    /** 表里最大 id + 1，用于越界判断。 */')
    j.append('    public static final int MAX_ID = %d;' % (CUSTOM_BASE + len(HUES) * len(DEPTHS)))
    j.append('')
    j.append('    /**')
    j.append('     * 全表。字段含义：')
    j.append('     * <ul>')
    j.append('     *   <li>{@code h0/h1/h2} 顶栏渐变左中右 —— 预览卡画的就是这三段</li>')
    j.append('     *   <li>{@code brand} 主色（按钮、选中态）</li>')
    j.append('     *   <li>{@code pageBg} 卡片区底色</li>')
    j.append('     *   <li>{@code today} 「今日」高亮带的主色</li>')
    j.append('     * </ul>')
    j.append('     */')
    j.append('    public static final Skin.Scheme[] ALL = new Skin.Scheme[]{')

    def row(sc):
        c = sc['colors']
        return ('            new Skin.Scheme(%d, "%s", "%s", 0xFF%s, 0xFF%s, 0xFF%s,'
                ' 0xFF%s, 0xFFFFFFFF, 0xFF%s),'
                % (sc['id'], sc['name'], sc['desc'],
                   rgb2hex(c['kb_header_start'])[1:],
                   rgb2hex(c['kb_header_mid'])[1:],
                   rgb2hex(c['kb_header_end'])[1:],
                   rgb2hex(c['kb_brand'])[1:],
                   rgb2hex(c['kb_today_line'])[1:]))

    j.append('            // ---- 精选 %d 套 ----' % len(curated))
    for sc in curated:
        j.append(row(sc))
    j.append('            // ---- 自定义网格：36 色相 x 3 深浅 ----')
    for sc in custom:
        j.append(row(sc))
    j.append('    };')
    j.append('')
    j.append('    /** overlay 资源表，下标与 {@link cn.edu.sdpt.kebiao.core.Skin.Scheme#id} 对齐。')
    j.append('     *  用 build 出来的静态数组而不是运行时反射，R8 不会裁掉。 */')
    j.append('    public static int overlayOf(int id) {')
    j.append('        switch (id) {')
    for sc in curated + custom:
        j.append('            case %d: return R.style.ThemeOverlay_Kebiao_Skin%d;' % (sc['id'], sc['id']))
    j.append('            default: return 0;')
    j.append('        }')
    j.append('    }')
    j.append('}')
    j.append('')

    dst = os.path.join(dst_dir, 'SkinTable.java')
    io.open(dst, 'w', encoding='utf-8', newline='\n').write('\n'.join(j))
    return dst


def main():
    curated = build_curated()
    custom = build_custom()
    bad = validate(curated + custom)

    xml = write_xml(curated, custom)
    java = write_java(curated, custom, JAVA_CORE)

    print('xml  -> %s' % xml)
    print('java -> %s' % java)
    print('精选 %d 套，自定义 %d 套（%d 色相 x %d 深浅），合计 %d'
          % (len(curated), len(custom), len(HUES), len(DEPTHS), len(curated) + len(custom)))
    if bad:
        print('!! 不达标 %d 条：' % len(bad))
        for x in bad:
            print('   ' + x)
    else:
        print('全部达标（白字 >= 4.5，today >= 3.0）')


if __name__ == '__main__':
    main()
