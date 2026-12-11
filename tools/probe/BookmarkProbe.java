package com.QingYue.viewer.probe;

import com.QingYue.viewer.Bookmarks;

import java.util.ArrayList;
import java.util.List;

/**
 * 书签编解码的回归探针（v2.9）。
 *
 * <p>书签存在 SharedPreferences 的一个字符串里，格式是「页码<TAB>名称」一行一条。
 * 这种土格式最怕两件事：名称里带了分隔符（一条变两条）、某一行损坏导致整份读不出来。
 * 探针把这两点连同排序、去重、去重页码边界一起钉住。</p>
 *
 * <p>纯 {@code java.*}，普通 JVM 直接跑：{@code bash tools/bench/run_pure.sh}。</p>
 */
public final class BookmarkProbe {

    private static int failed;

    private static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (!ok) failed++;
    }

    private static List<Bookmarks.Mark> marks(int... pages) {
        List<Bookmarks.Mark> l = new ArrayList<>();
        for (int p : pages) l.add(new Bookmarks.Mark(p, "第 " + (p + 1) + " 页"));
        return l;
    }

    public static void main(String[] args) {
        // ---- 往返
        List<Bookmarks.Mark> src = new ArrayList<>();
        src.add(new Bookmarks.Mark(0, "封面"));
        src.add(new Bookmarks.Mark(12, "第三章 傅里叶变换"));
        src.add(new Bookmarks.Mark(199, "附录"));
        String enc = Bookmarks.encode(src);
        List<Bookmarks.Mark> back = Bookmarks.decode(enc);
        check("编码后解码条数一致", back.size() == 3, String.valueOf(back.size()));
        check("页码与名称都能还原",
                back.size() == 3 && back.get(1).page == 12 && "第三章 傅里叶变换".equals(back.get(1).name),
                back.size() == 3 ? back.get(1).name : "");

        // ---- 分隔符注入：名称里带 TAB / 换行，不能把一条拆成两条
        List<Bookmarks.Mark> dirty = new ArrayList<>();
        dirty.add(new Bookmarks.Mark(5, "带\t制表符"));
        dirty.add(new Bookmarks.Mark(6, "带\n换行"));
        String de = Bookmarks.encode(dirty);
        List<Bookmarks.Mark> fixed = Bookmarks.decode(de);
        check("名称里的 TAB / 换行被压平，仍是 2 条", fixed.size() == 2, String.valueOf(fixed.size()));
        check("压平后不含换行", de.indexOf('\n') == de.lastIndexOf('\n'), de.replace("\n", "\\n"));

        // ---- 损坏行：只丢坏的那行
        List<Bookmarks.Mark> partial = Bookmarks.decode("3\t正常\n坏行没有分隔符\nx\t页码不是数字\n-2\t负数\n7\t");
        check("坏行被跳过（3 条里坏 3 条的那种行不进来）", partial.size() == 2, String.valueOf(partial.size()));
        check("合法那条页码正确", !partial.isEmpty() && partial.get(0).page == 3, null);
        check("空名称的条目也保留（显示时用默认名）",
                partial.size() == 2 && partial.get(1).page == 7 && partial.get(1).name.isEmpty(), null);

        // ---- 重复页：只留一条
        List<Bookmarks.Mark> dup = Bookmarks.decode("4\tA\n4\tB\n5\tC");
        check("同一页重复只保留一条", dup.size() == 2, String.valueOf(dup.size()));

        // ---- 排序
        List<Bookmarks.Mark> unsorted = Bookmarks.decode("10\tX\n2\tY\n7\tZ");
        check("解码后按页码升序", unsorted.get(0).page == 2 && unsorted.get(2).page == 10,
                unsorted.get(0).page + "," + unsorted.get(1).page + "," + unsorted.get(2).page);

        // ---- add / remove / has / find
        List<Bookmarks.Mark> list = marks(1, 5);
        Bookmarks.add(list, 3, "中间");
        check("add 后按下标插入到正确位置",
                list.size() == 3 && list.get(1).page == 3, String.valueOf(list.size()));
        check("has 命中", Bookmarks.has(list, 3), null);
        check("has 未命中", !Bookmarks.has(list, 4), null);
        check("find 返回名称", Bookmarks.find(list, 3) != null
                && "中间".equals(Bookmarks.find(list, 3).name), null);
        Bookmarks.add(list, 3, "改名");
        check("add 同一页是替换而不是重复",
                list.size() == 3 && "改名".equals(Bookmarks.find(list, 3).name),
                String.valueOf(list.size()));
        check("remove 返回 true", Bookmarks.remove(list, 3), null);
        check("remove 不存在的页返回 false", !Bookmarks.remove(list, 99), null);
        check("remove 后 has 为 false", !Bookmarks.has(list, 3), null);

        // ---- 空与边界
        check("空列表编码为空串", "".equals(Bookmarks.encode(new ArrayList<Bookmarks.Mark>())), null);
        check("null 解码为空列表", Bookmarks.decode(null).isEmpty(), null);
        check("空串解码为空列表", Bookmarks.decode("").isEmpty(), null);
        check("null 编码为空串", "".equals(Bookmarks.encode(null)), null);
        check("null 名称当作空串", "0\t".equals(Bookmarks.encode(
                java.util.Collections.singletonList(new Bookmarks.Mark(0, null)))), null);

        // ---- 超长名称截断（防止一条书签把设置撑爆）
        StringBuilder longName = new StringBuilder();
        for (int i = 0; i < 300; i++) longName.append('名');
        List<Bookmarks.Mark> one = new ArrayList<>();
        one.add(new Bookmarks.Mark(1, longName.toString()));
        String encLong = Bookmarks.encode(one);
        check("超长名称被截到 80 字以内", encLong.length() < 100, "len=" + encLong.length());

        System.out.println(failed == 0 ? "BOOKMARK_RESULT=OK" : "BOOKMARK_RESULT=FAIL(" + failed + ")");
        if (failed != 0) System.exit(1);
    }
}
