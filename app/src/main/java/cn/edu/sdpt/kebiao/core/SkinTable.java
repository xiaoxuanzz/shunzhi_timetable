package cn.edu.sdpt.kebiao.core;

import cn.edu.sdpt.kebiao.R;

/**
 * 配色方案表 —— ★ 由 tools/gen_skins.py 生成，不要手改。
 *
 * <p>为什么要生成而不是手写：这套 hex 在 res/values/themes_skin.xml 里还有一份。
 * 以前两份靠人肉保持一致，改一处忘一处就会出现「预览卡是这个色、点应用变另一个」——
 * 那种错位肉眼极难发现。现在两边同一个脚本产出，物理上不可能不一致。
 *
 * <p>★ 下标就是存进 prefs 的 id，所以 <b>只能往后追加</b>，不能插入或调序。
 * 中间有空洞是故意的：0-17 精选、100+ 自定义，两段互不干扰，未来加精选也不用挤掉自定义。
 */
public final class SkinTable {

    private SkinTable() { }

    /** 精选套数（id 0..CURATED-1）。 */
    public static final int CURATED = 18;

    /** 自定义色相档数（步进 10°）。 */
    public static final int HUES = 36;

    /** 每档色相几个深浅。 */
    public static final int DEPTHS = 3;

    /** 自定义 id 起点。 */
    public static final int CUSTOM_BASE = 100;

    /** 自定义深浅档名，下标与 depth 一致。 */
    public static final String[] DEPTH_NAMES = new String[]{
            "标准", "深", "柔和"
    };

    /** 自定义色相表（度）。 */
    public static final int[] HUE_DEG = new int[]{
            0, 10, 20, 30, 40, 50, 60, 70, 80, 90, 100, 110, 120, 130, 140, 150, 160, 170, 180, 190, 200, 210, 220, 230, 240, 250, 260, 270, 280, 290, 300, 310, 320, 330, 340, 350
    };

    /** 自定义 id：色相档 + 深浅档 -> id。 */
    public static int customId(int hueIndex, int depthIndex) {
        return CUSTOM_BASE + hueIndex * DEPTHS + depthIndex;
    }

    /** 表里最大 id + 1，用于越界判断。 */
    public static final int MAX_ID = 208;

    /**
     * 全表。字段含义：
     * <ul>
     *   <li>{@code h0/h1/h2} 顶栏渐变左中右 —— 预览卡画的就是这三段</li>
     *   <li>{@code brand} 主色（按钮、选中态）</li>
     *   <li>{@code pageBg} 卡片区底色</li>
     *   <li>{@code today} 「今日」高亮带的主色</li>
     * </ul>
     */
    public static final Skin.Scheme[] ALL = new Skin.Scheme[]{
            // ---- 精选 18 套 ----
            new Skin.Scheme(0, "晴空书影", "青蓝 · 出厂配色", 0xFF173F57, 0xFF215877, 0xFF2C7097, 0xFF2C7097, 0xFFFFFFFF, 0xFFC57B2A),
            new Skin.Scheme(1, "松林", "深绿 · 最耐看", 0xFF173F2A, 0xFF21563A, 0xFF2B6E4A, 0xFF2B6E4A, 0xFFFFFFFF, 0xFFC55D55),
            new Skin.Scheme(2, "赤陶", "砖红 · 最有辨识度", 0xFF5B2714, 0xFF7D371E, 0xFF9F4828, 0xFF9F4828, 0xFFFFFFFF, 0xFF76987A),
            new Skin.Scheme(3, "暮云", "蓝灰 · 最克制", 0xFF21343E, 0xFF2E4855, 0xFF3C5C6D, 0xFF3C5C6D, 0xFFFFFFFF, 0xFFC5782A),
            new Skin.Scheme(4, "樱杏", "莓红 · 偏活泼", 0xFF592032, 0xFF7A2F47, 0xFF9C3D5B, 0xFF9C3D5B, 0xFFFFFFFF, 0xFF76AD61),
            new Skin.Scheme(5, "墨玉", "青瓷 · 深色底最稳", 0xFF103F3B, 0xFF175652, 0xFF1F6D68, 0xFF1F6D68, 0xFFFFFFFF, 0xFFC55D2F),
            new Skin.Scheme(6, "藏蓝", "海军蓝 · 最正式", 0xFF102D4E, 0xFF183F6B, 0xFF205188, 0xFF205188, 0xFFFFFFFF, 0xFFC5882A),
            new Skin.Scheme(7, "橄榄", "黄绿 · 不刺眼", 0xFF38451B, 0xFF4E5F26, 0xFF647932, 0xFF647932, 0xFFFFFFFF, 0xFF8E5D7A),
            new Skin.Scheme(8, "咖啡", "深棕 · 暖而不腻", 0xFF442D1C, 0xFF5E3F27, 0xFF785133, 0xFF785133, 0xFFFFFFFF, 0xFF768B7A),
            new Skin.Scheme(9, "石墨", "中性灰 · 唯一无色相", 0xFF292E32, 0xFF3A4045, 0xFF4A5259, 0xFF4A5259, 0xFFFFFFFF, 0xFFCE8622),
            new Skin.Scheme(10, "朱砂", "正红 · 最提神", 0xFF661A12, 0xFF8C271B, 0xFFB23324, 0xFFB23324, 0xFFFFFFFF, 0xFF76A57A),
            new Skin.Scheme(11, "竹青", "竹绿 · 最清爽", 0xFF1B4A34, 0xFF276649, 0xFF33825D, 0xFF33825D, 0xFFFFFFFF, 0xFFC55D4F),
            new Skin.Scheme(12, "芥黄", "土黄 · 少见但耐看", 0xFF403F13, 0xFF58561B, 0xFF706E23, 0xFF706E23, 0xFFFFFFFF, 0xFF76607A),
            new Skin.Scheme(13, "靛青", "蓝绿 · 冷而不冰", 0xFF11414D, 0xFF195A6A, 0xFF227287, 0xFF227287, 0xFFFFFFFF, 0xFFC56D2A),
            new Skin.Scheme(14, "赭石", "黄褐 · 像旧书页", 0xFF503717, 0xFF6E4D22, 0xFF8C622C, 0xFF8C622C, 0xFFFFFFFF, 0xFF76807A),
            new Skin.Scheme(15, "雾松", "灰绿 · 低饱和", 0xFF293E37, 0xFF39564C, 0xFF496E62, 0xFF496E62, 0xFFFFFFFF, 0xFFC55D45),
            new Skin.Scheme(16, "夜蓝", "近黑蓝 · 最沉", 0xFF0E1B35, 0xFF152649, 0xFF1B315D, 0xFF1B315D, 0xFFFFFFFF, 0xFFC5932A),
            new Skin.Scheme(17, "暖砂", "沙棕 · 柔和", 0xFF4E3F25, 0xFF6B5734, 0xFF896F43, 0xFF896F43, 0xFFFFFFFF, 0xFF767B7A),
            // ---- 自定义网格：36 色相 x 3 深浅 ----
            new Skin.Scheme(100, "自定义 0°", "标准 · 色相 0°", 0xFF792020, 0xFFA62F2F, 0xFFCA4848, 0xFFCA4848, 0xFFFFFFFF, 0xFF76AD7A),
            new Skin.Scheme(101, "自定义 0°", "深 · 色相 0°", 0xFF641818, 0xFF892323, 0xFFAE2E2E, 0xFFAE2E2E, 0xFFFFFFFF, 0xFF76AD7A),
            new Skin.Scheme(102, "自定义 0°", "柔和 · 色相 0°", 0xFF6B2E2E, 0xFF934141, 0xFFB55B5B, 0xFFB55B5B, 0xFFFFFFFF, 0xFF76AD7A),
            new Skin.Scheme(103, "自定义 10°", "标准 · 色相 10°", 0xFF702B1D, 0xFF993D2B, 0xFFC35039, 0xFFC35039, 0xFFFFFFFF, 0xFF76A07A),
            new Skin.Scheme(104, "自定义 10°", "深 · 色相 10°", 0xFF5C2216, 0xFF7E3020, 0xFFA03E2B, 0xFFA03E2B, 0xFFFFFFFF, 0xFF76A07A),
            new Skin.Scheme(105, "自定义 10°", "柔和 · 色相 10°", 0xFF64342B, 0xFF8A4A3D, 0xFFB05F4F, 0xFFB05F4F, 0xFFFFFFFF, 0xFF76A07A),
            new Skin.Scheme(106, "自定义 20°", "标准 · 色相 20°", 0xFF66341B, 0xFF8B4927, 0xFFB25E34, 0xFFB25E34, 0xFFFFFFFF, 0xFF76937A),
            new Skin.Scheme(107, "自定义 20°", "深 · 色相 20°", 0xFF532914, 0xFF723A1D, 0xFF924A27, 0xFF924A27, 0xFFFFFFFF, 0xFF76937A),
            new Skin.Scheme(108, "自定义 20°", "柔和 · 色相 20°", 0xFF5D3928, 0xFF805039, 0xFFA36749, 0xFFA36749, 0xFFFFFFFF, 0xFF76937A),
            new Skin.Scheme(109, "自定义 30°", "标准 · 色相 30°", 0xFF5C3A18, 0xFF7E5123, 0xFFA1682F, 0xFFA1682F, 0xFFFFFFFF, 0xFF76857A),
            new Skin.Scheme(110, "自定义 30°", "深 · 色相 30°", 0xFF4B2F12, 0xFF67411A, 0xFF835323, 0xFF835323, 0xFFFFFFFF, 0xFF76857A),
            new Skin.Scheme(111, "自定义 30°", "柔和 · 色相 30°", 0xFF563D25, 0xFF775534, 0xFF976E44, 0xFF976E44, 0xFFFFFFFF, 0xFF76857A),
            new Skin.Scheme(112, "自定义 40°", "标准 · 色相 40°", 0xFF533F16, 0xFF725720, 0xFF916F2A, 0xFF916F2A, 0xFFFFFFFF, 0xFF76787A),
            new Skin.Scheme(113, "自定义 40°", "深 · 色相 40°", 0xFF443210, 0xFF5D4618, 0xFF76591F, 0xFF76591F, 0xFFFFFFFF, 0xFF76787A),
            new Skin.Scheme(114, "自定义 40°", "柔和 · 色相 40°", 0xFF504122, 0xFF6E5931, 0xFF8C723F, 0xFF8C723F, 0xFFFFFFFF, 0xFF76787A),
            new Skin.Scheme(115, "自定义 50°", "标准 · 色相 50°", 0xFF4B4214, 0xFF685B1D, 0xFF847426, 0xFF847426, 0xFFFFFFFF, 0xFF766B7A),
            new Skin.Scheme(116, "自定义 50°", "深 · 色相 50°", 0xFF3D350F, 0xFF544A16, 0xFF6B5E1C, 0xFF6B5E1C, 0xFFFFFFFF, 0xFF766B7A),
            new Skin.Scheme(117, "自定义 50°", "柔和 · 色相 50°", 0xFF4A4320, 0xFF665D2D, 0xFF82763A, 0xFF82763A, 0xFFFFFFFF, 0xFF766B7A),
            new Skin.Scheme(118, "自定义 60°", "标准 · 色相 60°", 0xFF454512, 0xFF5E5E1B, 0xFF787823, 0xFF787823, 0xFFFFFFFF, 0xFF765D7A),
            new Skin.Scheme(119, "自定义 60°", "深 · 色相 60°", 0xFF37370D, 0xFF4C4C14, 0xFF61611A, 0xFF61611A, 0xFFFFFFFF, 0xFF765D7A),
            new Skin.Scheme(120, "自定义 60°", "柔和 · 色相 60°", 0xFF45451D, 0xFF5F5F2A, 0xFF797936, 0xFF797936, 0xFFFFFFFF, 0xFF765D7A),
            new Skin.Scheme(121, "自定义 70°", "标准 · 色相 70°", 0xFF3E4613, 0xFF55611B, 0xFF6D7B24, 0xFF6D7B24, 0xFFFFFFFF, 0xFF835D7A),
            new Skin.Scheme(122, "自定义 70°", "深 · 色相 70°", 0xFF32390E, 0xFF454E14, 0xFF57641A, 0xFF57641A, 0xFFFFFFFF, 0xFF835D7A),
            new Skin.Scheme(123, "自定义 70°", "柔和 · 色相 70°", 0xFF40461E, 0xFF58612B, 0xFF707C38, 0xFF707C38, 0xFFFFFFFF, 0xFF835D7A),
            new Skin.Scheme(124, "自定义 80°", "标准 · 色相 80°", 0xFF364813, 0xFF4B631C, 0xFF607E25, 0xFF607E25, 0xFFFFFFFF, 0xFF905D7A),
            new Skin.Scheme(125, "自定义 80°", "深 · 色相 80°", 0xFF2C3A0E, 0xFF3C5015, 0xFF4D661B, 0xFF4D661B, 0xFFFFFFFF, 0xFF905D7A),
            new Skin.Scheme(126, "自定义 80°", "柔和 · 色相 80°", 0xFF3A481F, 0xFF50632C, 0xFF677E39, 0xFF677E39, 0xFFFFFFFF, 0xFF905D7A),
            new Skin.Scheme(127, "自定义 90°", "标准 · 色相 90°", 0xFF2E4A13, 0xFF41651C, 0xFF538125, 0xFF538125, 0xFFFFFFFF, 0xFF9E5D7A),
            new Skin.Scheme(128, "自定义 90°", "深 · 色相 90°", 0xFF253C0E, 0xFF335215, 0xFF42681C, 0xFF42681C, 0xFFFFFFFF, 0xFF9E5D7A),
            new Skin.Scheme(129, "自定义 90°", "柔和 · 色相 90°", 0xFF34491F, 0xFF48642C, 0xFF5D803A, 0xFF5D803A, 0xFFFFFFFF, 0xFF9E5D7A),
            new Skin.Scheme(130, "自定义 100°", "标准 · 色相 100°", 0xFF264B14, 0xFF36671D, 0xFF458326, 0xFF458326, 0xFFFFFFFF, 0xFFAB5D7A),
            new Skin.Scheme(131, "自定义 100°", "深 · 色相 100°", 0xFF1E3D0E, 0xFF2A5315, 0xFF366A1C, 0xFF366A1C, 0xFFFFFFFF, 0xFFAB5D7A),
            new Skin.Scheme(132, "自定义 100°", "柔和 · 色相 100°", 0xFF2E4A20, 0xFF40662D, 0xFF52823A, 0xFF52823A, 0xFFFFFFFF, 0xFFAB5D7A),
            new Skin.Scheme(133, "自定义 110°", "标准 · 色相 110°", 0xFF1D4C14, 0xFF2A681D, 0xFF368526, 0xFF368526, 0xFFFFFFFF, 0xFFB85D7A),
            new Skin.Scheme(134, "自定义 110°", "深 · 色相 110°", 0xFF163D0F, 0xFF205416, 0xFF2A6B1D, 0xFF2A6B1D, 0xFFFFFFFF, 0xFFB85D7A),
            new Skin.Scheme(135, "自定义 110°", "柔和 · 色相 110°", 0xFF274B20, 0xFF37672E, 0xFF47843B, 0xFF47843B, 0xFFFFFFFF, 0xFFB85D7A),
            new Skin.Scheme(136, "自定义 120°", "标准 · 色相 120°", 0xFF144D14, 0xFF1E691E, 0xFF278627, 0xFF278627, 0xFFFFFFFF, 0xFFC55D7A),
            new Skin.Scheme(137, "自定义 120°", "深 · 色相 120°", 0xFF0F3E0F, 0xFF165516, 0xFF1D6C1D, 0xFF1D6C1D, 0xFFFFFFFF, 0xFFC55D7A),
            new Skin.Scheme(138, "自定义 120°", "柔和 · 色相 120°", 0xFF204C20, 0xFF2E682E, 0xFF3C853C, 0xFF3C853C, 0xFFFFFFFF, 0xFFC55D7A),
            new Skin.Scheme(139, "自定义 130°", "标准 · 色相 130°", 0xFF144C1D, 0xFF1D692A, 0xFF278537, 0xFF278537, 0xFFFFFFFF, 0xFFC55D6D),
            new Skin.Scheme(140, "自定义 130°", "深 · 色相 130°", 0xFF0F3E17, 0xFF165520, 0xFF1D6C2A, 0xFF1D6C2A, 0xFFFFFFFF, 0xFFC55D6D),
            new Skin.Scheme(141, "自定义 130°", "柔和 · 色相 130°", 0xFF204B27, 0xFF2E6838, 0xFF3C8548, 0xFF3C8548, 0xFFFFFFFF, 0xFFC55D6D),
            new Skin.Scheme(142, "自定义 140°", "标准 · 色相 140°", 0xFF144C27, 0xFF1D6836, 0xFF278546, 0xFF278546, 0xFFFFFFFF, 0xFFC55D5F),
            new Skin.Scheme(143, "自定义 140°", "深 · 色相 140°", 0xFF0F3E1E, 0xFF16542B, 0xFF1D6C37, 0xFF1D6C37, 0xFFFFFFFF, 0xFFC55D5F),
            new Skin.Scheme(144, "自定义 140°", "柔和 · 色相 140°", 0xFF204B2E, 0xFF2E6841, 0xFF3B8454, 0xFF3B8454, 0xFFFFFFFF, 0xFFC55D5F),
            new Skin.Scheme(145, "自定义 150°", "标准 · 色相 150°", 0xFF144B30, 0xFF1D6842, 0xFF268455, 0xFF268455, 0xFFFFFFFF, 0xFFC55D52),
            new Skin.Scheme(146, "自定义 150°", "深 · 色相 150°", 0xFF0F3D26, 0xFF165435, 0xFF1C6B44, 0xFF1C6B44, 0xFFFFFFFF, 0xFFC55D52),
            new Skin.Scheme(147, "自定义 150°", "柔和 · 色相 150°", 0xFF204B35, 0xFF2D674A, 0xFF3B835F, 0xFF3B835F, 0xFFFFFFFF, 0xFFC55D52),
            new Skin.Scheme(148, "自定义 160°", "标准 · 色相 160°", 0xFF144B39, 0xFF1D674E, 0xFF268364, 0xFF268364, 0xFFFFFFFF, 0xFFC55D45),
            new Skin.Scheme(149, "自定义 160°", "深 · 色相 160°", 0xFF0E3D2D, 0xFF15533F, 0xFF1C6A50, 0xFF1C6A50, 0xFFFFFFFF, 0xFFC55D45),
            new Skin.Scheme(150, "自定义 160°", "柔和 · 色相 160°", 0xFF204A3C, 0xFF2D6653, 0xFF3B836B, 0xFF3B836B, 0xFFFFFFFF, 0xFFC55D45),
            new Skin.Scheme(151, "自定义 170°", "标准 · 色相 170°", 0xFF144A41, 0xFF1D665A, 0xFF268273, 0xFF268273, 0xFFFFFFFF, 0xFFC55D37),
            new Skin.Scheme(152, "自定义 170°", "深 · 色相 170°", 0xFF0E3C35, 0xFF155348, 0xFF1C695C, 0xFF1C695C, 0xFFFFFFFF, 0xFFC55D37),
            new Skin.Scheme(153, "自定义 170°", "柔和 · 色相 170°", 0xFF1F4A43, 0xFF2D665C, 0xFF3A8276, 0xFF3A8276, 0xFFFFFFFF, 0xFFC55D37),
            new Skin.Scheme(154, "自定义 180°", "标准 · 色相 180°", 0xFF134A4A, 0xFF1C6565, 0xFF258181, 0xFF258181, 0xFFFFFFFF, 0xFFC55D2A),
            new Skin.Scheme(155, "自定义 180°", "深 · 色相 180°", 0xFF0E3C3C, 0xFF155252, 0xFF1C6868, 0xFF1C6868, 0xFFFFFFFF, 0xFFC55D2A),
            new Skin.Scheme(156, "自定义 180°", "柔和 · 色相 180°", 0xFF1F4949, 0xFF2D6565, 0xFF3A8181, 0xFF3A8181, 0xFFFFFFFF, 0xFFC55D2A),
            new Skin.Scheme(157, "自定义 190°", "标准 · 色相 190°", 0xFF164852, 0xFF206371, 0xFF2A7F90, 0xFF2A7F90, 0xFFFFFFFF, 0xFFC56B2A),
            new Skin.Scheme(158, "自定义 190°", "深 · 色相 190°", 0xFF103A43, 0xFF18505C, 0xFF1F6675, 0xFF1F6675, 0xFFFFFFFF, 0xFFC56B2A),
            new Skin.Scheme(159, "自定义 190°", "柔和 · 色相 190°", 0xFF224850, 0xFF30636E, 0xFF3F7F8C, 0xFF3F7F8C, 0xFFFFFFFF, 0xFFC56B2A),
            new Skin.Scheme(160, "自定义 200°", "标准 · 色相 200°", 0xFF18465D, 0xFF24617F, 0xFF2F7CA2, 0xFF2F7CA2, 0xFFFFFFFF, 0xFFC5782A),
            new Skin.Scheme(161, "自定义 200°", "深 · 色相 200°", 0xFF12394C, 0xFF1B4E68, 0xFF236484, 0xFF236484, 0xFFFFFFFF, 0xFFC5782A),
            new Skin.Scheme(162, "自定义 200°", "柔和 · 色相 200°", 0xFF254657, 0xFF356178, 0xFF457D99, 0xFF457D99, 0xFFFFFFFF, 0xFFC5782A),
            new Skin.Scheme(163, "自定义 210°", "标准 · 色相 210°", 0xFF1C436A, 0xFF295D91, 0xFF3677B9, 0xFF3677B9, 0xFFFFFFFF, 0xFFC5852A),
            new Skin.Scheme(164, "自定义 210°", "深 · 色相 210°", 0xFF153657, 0xFF1F4B78, 0xFF286098, 0xFF286098, 0xFFFFFFFF, 0xFFC5852A),
            new Skin.Scheme(165, "自定义 210°", "柔和 · 色相 210°", 0xFF29445F, 0xFF3A5F83, 0xFF4B79A7, 0xFF4B79A7, 0xFFFFFFFF, 0xFFC5852A),
            new Skin.Scheme(166, "自定义 220°", "标准 · 色相 220°", 0xFF203D78, 0xFF2F56A5, 0xFF4672C9, 0xFF4672C9, 0xFFFFFFFF, 0xFFC5932A),
            new Skin.Scheme(167, "自定义 220°", "深 · 色相 220°", 0xFF183265, 0xFF24468B, 0xFF2F5AB1, 0xFF2F5AB1, 0xFFFFFFFF, 0xFFC5932A),
            new Skin.Scheme(168, "自定义 220°", "柔和 · 色相 220°", 0xFF2C4068, 0xFF3F5A90, 0xFF5675B3, 0xFF5675B3, 0xFFFFFFFF, 0xFFC5932A),
            new Skin.Scheme(169, "自定义 230°", "标准 · 色相 230°", 0xFF233383, 0xFF3348B4, 0xFF596DCF, 0xFF596DCF, 0xFFFFFFFF, 0xFFC5A02A),
            new Skin.Scheme(170, "自定义 230°", "深 · 色相 230°", 0xFF1C2B76, 0xFF293DA1, 0xFF3952CA, 0xFF3952CA, 0xFFFFFFFF, 0xFFC5A02A),
            new Skin.Scheme(171, "自定义 230°", "柔和 · 色相 230°", 0xFF303A70, 0xFF44529A, 0xFF6371B9, 0xFF6371B9, 0xFFFFFFFF, 0xFFC5A02A),
            new Skin.Scheme(172, "自定义 240°", "标准 · 色相 240°", 0xFF242488, 0xFF3434BA, 0xFF6161D1, 0xFF6161D1, 0xFFFFFFFF, 0xFFC5AD2A),
            new Skin.Scheme(173, "自定义 240°", "深 · 色相 240°", 0xFF1F1F80, 0xFF2D2DB0, 0xFF4C4CCF, 0xFF4C4CCF, 0xFFFFFFFF, 0xFFC5AD2A),
            new Skin.Scheme(174, "自定义 240°", "柔和 · 色相 240°", 0xFF323276, 0xFF4747A2, 0xFF6E6EBE, 0xFF6E6EBE, 0xFFFFFFFF, 0xFFC5AD2A),
            new Skin.Scheme(175, "自定义 250°", "标准 · 色相 250°", 0xFF342488, 0xFF4B34BA, 0xFF7461D1, 0xFF7461D1, 0xFFFFFFFF, 0xFFB8AD2A),
            new Skin.Scheme(176, "自定义 250°", "深 · 色相 250°", 0xFF2E1E7D, 0xFF412CAB, 0xFF5D46CE, 0xFF5D46CE, 0xFFFFFFFF, 0xFFB8AD2A),
            new Skin.Scheme(177, "自定义 250°", "柔和 · 色相 250°", 0xFF3C3174, 0xFF5546A0, 0xFF786BBC, 0xFF786BBC, 0xFFFFFFFF, 0xFFB8AD2A),
            new Skin.Scheme(178, "自定义 260°", "标准 · 色相 260°", 0xFF442386, 0xFF6034B8, 0xFF845ED0, 0xFF845ED0, 0xFFFFFFFF, 0xFFABAD2A),
            new Skin.Scheme(179, "自定义 260°", "深 · 色相 260°", 0xFF3B1D78, 0xFF532AA5, 0xFF6E3FCC, 0xFF6E3FCC, 0xFFFFFFFF, 0xFFABAD2A),
            new Skin.Scheme(180, "自定义 260°", "柔和 · 色相 260°", 0xFF463072, 0xFF62459D, 0xFF8367BB, 0xFF8367BB, 0xFFFFFFFF, 0xFFABAD2A),
            new Skin.Scheme(181, "自定义 270°", "标准 · 色相 270°", 0xFF522282, 0xFF7332B3, 0xFF9358CE, 0xFF9358CE, 0xFFFFFFFF, 0xFF9EAD2A),
            new Skin.Scheme(182, "自定义 270°", "深 · 色相 270°", 0xFF471B72, 0xFF62289D, 0xFF7E35C8, 0xFF7E35C8, 0xFFFFFFFF, 0xFF9EAD2A),
            new Skin.Scheme(183, "自定义 270°", "柔和 · 色相 270°", 0xFF4F2F6F, 0xFF6F4499, 0xFF8E63B9, 0xFF8E63B9, 0xFFFFFFFF, 0xFF9EAD2A),
            new Skin.Scheme(184, "自定义 280°", "标准 · 色相 280°", 0xFF5E217D, 0xFF8330AC, 0xFFA24FCC, 0xFFA24FCC, 0xFFFFFFFF, 0xFF90AD2A),
            new Skin.Scheme(185, "自定义 280°", "深 · 色相 280°", 0xFF4F1969, 0xFF6D2591, 0xFF8B31B8, 0xFF8B31B8, 0xFFFFFFFF, 0xFF90AD2A),
            new Skin.Scheme(186, "自定义 280°", "柔和 · 色相 280°", 0xFF582E6C, 0xFF7A4295, 0xFF995EB6, 0xFF995EB6, 0xFFFFFFFF, 0xFF90AD2A),
            new Skin.Scheme(187, "自定义 290°", "标准 · 色相 290°", 0xFF681F76, 0xFF8F2EA2, 0xFFB242C8, 0xFFB242C8, 0xFFFFFFFF, 0xFF83AD2A),
            new Skin.Scheme(188, "自定义 290°", "深 · 色相 290°", 0xFF551761, 0xFF752285, 0xFF952DAA, 0xFF952DAA, 0xFFFFFFFF, 0xFF83AD2A),
            new Skin.Scheme(189, "自定义 290°", "柔和 · 色相 290°", 0xFF5F2D69, 0xFF834090, 0xFFA457B4, 0xFFA457B4, 0xFFFFFFFF, 0xFF83AD2A),
            new Skin.Scheme(190, "自定义 300°", "标准 · 色相 300°", 0xFF6D1D6D, 0xFF962A96, 0xFFBF37BF, 0xFFBF37BF, 0xFFFFFFFF, 0xFF76AD2A),
            new Skin.Scheme(191, "自定义 300°", "深 · 色相 300°", 0xFF5A155A, 0xFF7B207B, 0xFF9C2A9C, 0xFF9C2A9C, 0xFFFFFFFF, 0xFF76AD2A),
            new Skin.Scheme(192, "自定义 300°", "柔和 · 色相 300°", 0xFF642B64, 0xFF8A3D8A, 0xFFB050B0, 0xFFB050B0, 0xFFFFFFFF, 0xFF76AD2A),
            new Skin.Scheme(193, "自定义 310°", "标准 · 色相 310°", 0xFF701D62, 0xFF9A2B87, 0xFFC439AC, 0xFFC439AC, 0xFFFFFFFF, 0xFF76AD37),
            new Skin.Scheme(194, "自定义 310°", "深 · 色相 310°", 0xFF5C1650, 0xFF7E206F, 0xFFA12B8D, 0xFFA12B8D, 0xFFFFFFFF, 0xFF76AD37),
            new Skin.Scheme(195, "自定义 310°", "柔和 · 色相 310°", 0xFF662B5C, 0xFF8D3E7F, 0xFFB152A2, 0xFFB152A2, 0xFFFFFFFF, 0xFF76AD37),
            new Skin.Scheme(196, "自定义 320°", "标准 · 色相 320°", 0xFF731E56, 0xFF9D2C78, 0xFFC63C98, 0xFFC63C98, 0xFFFFFFFF, 0xFF76AD45),
            new Skin.Scheme(197, "自定义 320°", "深 · 色相 320°", 0xFF5E1646, 0xFF812161, 0xFFA42C7C, 0xFFA42C7C, 0xFFFFFFFF, 0xFF76AD45),
            new Skin.Scheme(198, "自定义 320°", "柔和 · 色相 320°", 0xFF672C54, 0xFF8E3F74, 0xFFB25593, 0xFFB25593, 0xFFFFFFFF, 0xFF76AD45),
            new Skin.Scheme(199, "自定义 330°", "标准 · 色相 330°", 0xFF751F4A, 0xFFA12D67, 0xFFC84084, 0xFFC84084, 0xFFFFFFFF, 0xFF76AD52),
            new Skin.Scheme(200, "自定义 330°", "深 · 色相 330°", 0xFF60173B, 0xFF842253, 0xFFA82D6A, 0xFFA82D6A, 0xFFFFFFFF, 0xFF76AD52),
            new Skin.Scheme(201, "自定义 330°", "柔和 · 色相 330°", 0xFF682C4A, 0xFF904068, 0xFFB35785, 0xFFB35785, 0xFFFFFFFF, 0xFF76AD52),
            new Skin.Scheme(202, "自定义 340°", "标准 · 色相 340°", 0xFF771F3C, 0xFFA32E55, 0xFFC94370, 0xFFC94370, 0xFFFFFFFF, 0xFF76AD5F),
            new Skin.Scheme(203, "自定义 340°", "深 · 色相 340°", 0xFF611730, 0xFF862243, 0xFFAA2D57, 0xFFAA2D57, 0xFFFFFFFF, 0xFF76AD5F),
            new Skin.Scheme(204, "自定义 340°", "柔和 · 色相 340°", 0xFF692D41, 0xFF91405B, 0xFFB45877, 0xFFB45877, 0xFFFFFFFF, 0xFF76AD5F),
            new Skin.Scheme(205, "自定义 350°", "标准 · 色相 350°", 0xFF78202E, 0xFFA52E42, 0xFFC9465C, 0xFFC9465C, 0xFFFFFFFF, 0xFF76AD6D),
            new Skin.Scheme(206, "自定义 350°", "深 · 色相 350°", 0xFF631824, 0xFF872334, 0xFFAC2E43, 0xFFAC2E43, 0xFFFFFFFF, 0xFF76AD6D),
            new Skin.Scheme(207, "自定义 350°", "柔和 · 色相 350°", 0xFF6A2D37, 0xFF92414E, 0xFFB55A69, 0xFFB55A69, 0xFFFFFFFF, 0xFF76AD6D),
    };

    /** overlay 资源表，下标与 {@link cn.edu.sdpt.kebiao.core.Skin.Scheme#id} 对齐。
     *  用 build 出来的静态数组而不是运行时反射，R8 不会裁掉。 */
    public static int overlayOf(int id) {
        switch (id) {
            case 0: return R.style.ThemeOverlay_Kebiao_Skin0;
            case 1: return R.style.ThemeOverlay_Kebiao_Skin1;
            case 2: return R.style.ThemeOverlay_Kebiao_Skin2;
            case 3: return R.style.ThemeOverlay_Kebiao_Skin3;
            case 4: return R.style.ThemeOverlay_Kebiao_Skin4;
            case 5: return R.style.ThemeOverlay_Kebiao_Skin5;
            case 6: return R.style.ThemeOverlay_Kebiao_Skin6;
            case 7: return R.style.ThemeOverlay_Kebiao_Skin7;
            case 8: return R.style.ThemeOverlay_Kebiao_Skin8;
            case 9: return R.style.ThemeOverlay_Kebiao_Skin9;
            case 10: return R.style.ThemeOverlay_Kebiao_Skin10;
            case 11: return R.style.ThemeOverlay_Kebiao_Skin11;
            case 12: return R.style.ThemeOverlay_Kebiao_Skin12;
            case 13: return R.style.ThemeOverlay_Kebiao_Skin13;
            case 14: return R.style.ThemeOverlay_Kebiao_Skin14;
            case 15: return R.style.ThemeOverlay_Kebiao_Skin15;
            case 16: return R.style.ThemeOverlay_Kebiao_Skin16;
            case 17: return R.style.ThemeOverlay_Kebiao_Skin17;
            case 100: return R.style.ThemeOverlay_Kebiao_Skin100;
            case 101: return R.style.ThemeOverlay_Kebiao_Skin101;
            case 102: return R.style.ThemeOverlay_Kebiao_Skin102;
            case 103: return R.style.ThemeOverlay_Kebiao_Skin103;
            case 104: return R.style.ThemeOverlay_Kebiao_Skin104;
            case 105: return R.style.ThemeOverlay_Kebiao_Skin105;
            case 106: return R.style.ThemeOverlay_Kebiao_Skin106;
            case 107: return R.style.ThemeOverlay_Kebiao_Skin107;
            case 108: return R.style.ThemeOverlay_Kebiao_Skin108;
            case 109: return R.style.ThemeOverlay_Kebiao_Skin109;
            case 110: return R.style.ThemeOverlay_Kebiao_Skin110;
            case 111: return R.style.ThemeOverlay_Kebiao_Skin111;
            case 112: return R.style.ThemeOverlay_Kebiao_Skin112;
            case 113: return R.style.ThemeOverlay_Kebiao_Skin113;
            case 114: return R.style.ThemeOverlay_Kebiao_Skin114;
            case 115: return R.style.ThemeOverlay_Kebiao_Skin115;
            case 116: return R.style.ThemeOverlay_Kebiao_Skin116;
            case 117: return R.style.ThemeOverlay_Kebiao_Skin117;
            case 118: return R.style.ThemeOverlay_Kebiao_Skin118;
            case 119: return R.style.ThemeOverlay_Kebiao_Skin119;
            case 120: return R.style.ThemeOverlay_Kebiao_Skin120;
            case 121: return R.style.ThemeOverlay_Kebiao_Skin121;
            case 122: return R.style.ThemeOverlay_Kebiao_Skin122;
            case 123: return R.style.ThemeOverlay_Kebiao_Skin123;
            case 124: return R.style.ThemeOverlay_Kebiao_Skin124;
            case 125: return R.style.ThemeOverlay_Kebiao_Skin125;
            case 126: return R.style.ThemeOverlay_Kebiao_Skin126;
            case 127: return R.style.ThemeOverlay_Kebiao_Skin127;
            case 128: return R.style.ThemeOverlay_Kebiao_Skin128;
            case 129: return R.style.ThemeOverlay_Kebiao_Skin129;
            case 130: return R.style.ThemeOverlay_Kebiao_Skin130;
            case 131: return R.style.ThemeOverlay_Kebiao_Skin131;
            case 132: return R.style.ThemeOverlay_Kebiao_Skin132;
            case 133: return R.style.ThemeOverlay_Kebiao_Skin133;
            case 134: return R.style.ThemeOverlay_Kebiao_Skin134;
            case 135: return R.style.ThemeOverlay_Kebiao_Skin135;
            case 136: return R.style.ThemeOverlay_Kebiao_Skin136;
            case 137: return R.style.ThemeOverlay_Kebiao_Skin137;
            case 138: return R.style.ThemeOverlay_Kebiao_Skin138;
            case 139: return R.style.ThemeOverlay_Kebiao_Skin139;
            case 140: return R.style.ThemeOverlay_Kebiao_Skin140;
            case 141: return R.style.ThemeOverlay_Kebiao_Skin141;
            case 142: return R.style.ThemeOverlay_Kebiao_Skin142;
            case 143: return R.style.ThemeOverlay_Kebiao_Skin143;
            case 144: return R.style.ThemeOverlay_Kebiao_Skin144;
            case 145: return R.style.ThemeOverlay_Kebiao_Skin145;
            case 146: return R.style.ThemeOverlay_Kebiao_Skin146;
            case 147: return R.style.ThemeOverlay_Kebiao_Skin147;
            case 148: return R.style.ThemeOverlay_Kebiao_Skin148;
            case 149: return R.style.ThemeOverlay_Kebiao_Skin149;
            case 150: return R.style.ThemeOverlay_Kebiao_Skin150;
            case 151: return R.style.ThemeOverlay_Kebiao_Skin151;
            case 152: return R.style.ThemeOverlay_Kebiao_Skin152;
            case 153: return R.style.ThemeOverlay_Kebiao_Skin153;
            case 154: return R.style.ThemeOverlay_Kebiao_Skin154;
            case 155: return R.style.ThemeOverlay_Kebiao_Skin155;
            case 156: return R.style.ThemeOverlay_Kebiao_Skin156;
            case 157: return R.style.ThemeOverlay_Kebiao_Skin157;
            case 158: return R.style.ThemeOverlay_Kebiao_Skin158;
            case 159: return R.style.ThemeOverlay_Kebiao_Skin159;
            case 160: return R.style.ThemeOverlay_Kebiao_Skin160;
            case 161: return R.style.ThemeOverlay_Kebiao_Skin161;
            case 162: return R.style.ThemeOverlay_Kebiao_Skin162;
            case 163: return R.style.ThemeOverlay_Kebiao_Skin163;
            case 164: return R.style.ThemeOverlay_Kebiao_Skin164;
            case 165: return R.style.ThemeOverlay_Kebiao_Skin165;
            case 166: return R.style.ThemeOverlay_Kebiao_Skin166;
            case 167: return R.style.ThemeOverlay_Kebiao_Skin167;
            case 168: return R.style.ThemeOverlay_Kebiao_Skin168;
            case 169: return R.style.ThemeOverlay_Kebiao_Skin169;
            case 170: return R.style.ThemeOverlay_Kebiao_Skin170;
            case 171: return R.style.ThemeOverlay_Kebiao_Skin171;
            case 172: return R.style.ThemeOverlay_Kebiao_Skin172;
            case 173: return R.style.ThemeOverlay_Kebiao_Skin173;
            case 174: return R.style.ThemeOverlay_Kebiao_Skin174;
            case 175: return R.style.ThemeOverlay_Kebiao_Skin175;
            case 176: return R.style.ThemeOverlay_Kebiao_Skin176;
            case 177: return R.style.ThemeOverlay_Kebiao_Skin177;
            case 178: return R.style.ThemeOverlay_Kebiao_Skin178;
            case 179: return R.style.ThemeOverlay_Kebiao_Skin179;
            case 180: return R.style.ThemeOverlay_Kebiao_Skin180;
            case 181: return R.style.ThemeOverlay_Kebiao_Skin181;
            case 182: return R.style.ThemeOverlay_Kebiao_Skin182;
            case 183: return R.style.ThemeOverlay_Kebiao_Skin183;
            case 184: return R.style.ThemeOverlay_Kebiao_Skin184;
            case 185: return R.style.ThemeOverlay_Kebiao_Skin185;
            case 186: return R.style.ThemeOverlay_Kebiao_Skin186;
            case 187: return R.style.ThemeOverlay_Kebiao_Skin187;
            case 188: return R.style.ThemeOverlay_Kebiao_Skin188;
            case 189: return R.style.ThemeOverlay_Kebiao_Skin189;
            case 190: return R.style.ThemeOverlay_Kebiao_Skin190;
            case 191: return R.style.ThemeOverlay_Kebiao_Skin191;
            case 192: return R.style.ThemeOverlay_Kebiao_Skin192;
            case 193: return R.style.ThemeOverlay_Kebiao_Skin193;
            case 194: return R.style.ThemeOverlay_Kebiao_Skin194;
            case 195: return R.style.ThemeOverlay_Kebiao_Skin195;
            case 196: return R.style.ThemeOverlay_Kebiao_Skin196;
            case 197: return R.style.ThemeOverlay_Kebiao_Skin197;
            case 198: return R.style.ThemeOverlay_Kebiao_Skin198;
            case 199: return R.style.ThemeOverlay_Kebiao_Skin199;
            case 200: return R.style.ThemeOverlay_Kebiao_Skin200;
            case 201: return R.style.ThemeOverlay_Kebiao_Skin201;
            case 202: return R.style.ThemeOverlay_Kebiao_Skin202;
            case 203: return R.style.ThemeOverlay_Kebiao_Skin203;
            case 204: return R.style.ThemeOverlay_Kebiao_Skin204;
            case 205: return R.style.ThemeOverlay_Kebiao_Skin205;
            case 206: return R.style.ThemeOverlay_Kebiao_Skin206;
            case 207: return R.style.ThemeOverlay_Kebiao_Skin207;
            default: return 0;
        }
    }
}
