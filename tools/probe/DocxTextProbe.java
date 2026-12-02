package com.QingYue.viewer.probe;

import com.QingYue.viewer.DocxLoader;
import com.QingYue.viewer.DocxModel;
import com.QingYue.viewer.DocxText;

import java.io.File;
import java.util.List;

/**
 * docx「复制文字」探针（headless，不需要 Context / 安装 / 权限）。
 *
 * v2.7.0 把编辑与写回整条链路删了，只留「看 + 复制」，取文字的规则收在 {@link DocxText}。
 * 这个探针不碰 View，所以在这台机器上能跑（View 探针被 SELinux 挡住，见 NOTES 坑 39）：
 * 它钉住三件事 —— 段落文字拼得对、列表标记保留、整篇按文档顺序用换行连接且不夹空行。
 *
 * 用法： run_probe.sh ...DocxTextProbe docs/test-docx.docx
 */
public final class DocxTextProbe {

    private static int passed;
    private static int failed;

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            say("  PASS " + name + (detail == null ? "" : "  (" + detail + ")"));
        } else {
            failed++;
            say("  FAIL " + name + (detail == null ? "" : "  (" + detail + ")"));
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            say("USAGE: DocxTextProbe <file.docx>");
            return;
        }
        File f = new File(args[0]);
        say("DOCX=" + f.getAbsolutePath() + " size=" + f.length());

        DocxModel m = DocxLoader.load(f);
        List<DocxModel.Para> paras = m.flattenParas();
        say("PARAS=" + paras.size());

        // 1. 段落数与渲染用的扁平顺序一致（同一份 flatten）
        check("段落数 > 0", paras.size() > 0, "n=" + paras.size());

        // 2. 标题段：文字完整、样式标记不吃进文本
        String title = DocxText.paraText(paras.get(0));
        say("  para[0]=" + quote(title));
        check("标题文字", title.contains("轻阅查看器") && title.contains("docx 渲染测试"),
                "len=" + title.length());

        // 3. 多 run 段落：粗体/斜体/颜色等样式不产生多余字符
        String inline = null;
        for (DocxModel.Para p : paras) {
            String t = DocxText.paraText(p);
            if (t.contains("普通文字") ) { inline = t; break; }
        }
        say("  inline=" + quote(inline));
        check("行内样式段拼成一串", inline != null && inline.startsWith("普通文字，粗体，斜体，下划线，删除线，红色，蓝色，大字号，黄色高亮。"),
                inline == null ? "not found" : "len=" + inline.length());

        // 4. 列表标记保留（项目符号 / 编号）
        String bullet = null;
        String numbered = null;
        for (DocxModel.Para p : paras) {
            String t = DocxText.paraText(p);
            if (t.contains("项目符号第一条")) bullet = t;
            if (t.contains("编号第一条")) numbered = t;
        }
        say("  bullet=" + quote(bullet) + "  numbered=" + quote(numbered));
        check("项目符号标记保留", bullet != null && !bullet.equals("项目符号第一条"),
                bullet == null ? "not found" : "prefix=" + quote(bullet.replace("项目符号第一条", "")));
        check("编号标记保留", numbered != null && !numbered.equals("编号第一条"),
                numbered == null ? "not found" : "prefix=" + quote(numbered.replace("编号第一条", "")));

        // 5. 图片段没有文字 → 空串
        boolean hasEmpty = false;
        for (DocxModel.Para p : paras) {
            if (DocxText.paraText(p).trim().length() == 0) { hasEmpty = true; break; }
        }
        check("图片/空段落取到空串", hasEmpty, "");

        // 6. 整篇：包含表格单元格文字、没有空行、没有 \\r
        String all = DocxText.allText(m);
        say("  allText chars=" + all.length() + " lines=" + all.split("\n", -1).length);
        say("  head=" + quote(firstLines(all, 3)));
        check("整篇包含表格文字", all.contains("测试文档.docx") && all.contains("42 KB"), "");
        check("整篇按顺序（标题在表格前）", all.indexOf("docx 渲染测试") < all.indexOf("测试文档.docx"), "");
        check("整篇无空行", !all.contains("\n\n"), "");
        check("整篇无 CR", all.indexOf('\r') < 0, "");
        check("整篇无 NUL", all.indexOf('\0') < 0, "");

        // 7. null 安全（Activity 里 docxModel 可能还没加载完）
        check("null 段落返回空串", "".equals(DocxText.paraText(null)), "");
        check("null 文档返回空串", "".equals(DocxText.allText(null)), "");

        say("DOCX_TEXT_PROBE passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }

    private static String firstLines(String s, int n) {
        String[] lines = s.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, lines.length); i++) {
            if (i > 0) sb.append(" | ");
            sb.append(lines[i]);
        }
        return sb.toString();
    }

    private static String quote(String s) {
        if (s == null) return "null";
        if (s.length() > 60) s = s.substring(0, 60) + "…(" + s.length() + ")";
        return "\"" + s.replace("\n", "\\n") + "\"";
    }
}
