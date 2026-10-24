package com.sslongxxpdf.viewer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * docx 编辑会话。
 *
 * 关键设计：**非破坏性**——打开文档后不在原文件上做任何修改，只在内存里累积
 * 「改过哪些段落」的指令集；撤销/重做就是这份指令集的历史快照。
 * 只有点保存时，{@link DocxWriter} 才带着指令集去生成一个新文件。
 *
 * 段落用「按文档顺序摊平后的序号」定位（见 {@link DocxModel#flatten}），
 * 写回器按同样的顺序遍历 document.xml，因此表格单元格内的段落也能对上。
 */
public final class DocxEditSession {

    /** 单个段落的修改。 */
    public static final class Edit {
        public String text;      // null = 未改
        public Integer align;    // null = 未改
        public boolean deleted;

        Edit copy() {
            Edit e = new Edit();
            e.text = text;
            e.align = align;
            e.deleted = deleted;
            return e;
        }
    }

    /** 新增段落：插在第 anchor 段之后（-1 = 文档最前面）。 */
    public static final class Insert {
        public final int id;
        public final int anchor;
        public String text;
        public Integer align;

        Insert(int id, int anchor, String text) {
            this.id = id;
            this.anchor = anchor;
            this.text = text == null ? "" : text;
        }

        Insert copy() {
            Insert n = new Insert(id, anchor, text);
            n.align = align;
            return n;
        }
    }

    private final List<DocxModel.Para> paras;
    private final Map<Integer, Edit> edits = new LinkedHashMap<>();
    private final List<Insert> inserts = new ArrayList<>();
    private int nextInsertId = -1;

    /** 历史快照栈：每个元素 = {edits 深拷贝, inserts 深拷贝}。 */
    private final List<Object[]> history = new ArrayList<>();
    private int cursor = -1;

    public DocxEditSession(DocxModel model) {
        this.model = model;
        paras = model == null ? new ArrayList<DocxModel.Para>() : model.flattenParas();
        snapshot();
    }

    // ------------------------------------------------------------ 查询

    public int paragraphCount() {
        return paras.size();
    }

    public DocxModel.Para originalPara(int index) {
        if (index < 0 || index >= paras.size()) return null;
        return paras.get(index);
    }

    /** 是否位于表格单元格内（v1.3 只允许对顶层段落做增删）。 */
    public boolean isTopLevel(int index) {
        DocxModel.Para target = originalPara(index);
        if (target == null) return false;
        for (DocxModel.Block b : topBlocks()) {
            if (b == target) return true;
        }
        return false;
    }

    private DocxModel model;

    public void attach(DocxModel m) {
        model = m;
    }

    private List<DocxModel.Block> topBlocks() {
        return model == null ? new ArrayList<DocxModel.Block>() : model.blocks;
    }

    public boolean isEdited(int index) {
        return edits.containsKey(index);
    }

    public boolean isDeleted(int index) {
        Edit e = edits.get(index);
        return e != null && e.deleted;
    }

    public boolean hasTextChange(int index) {
        Edit e = edits.get(index);
        return e != null && e.text != null;
    }

    public Integer alignOf(int index) {
        Edit e = edits.get(index);
        return e == null ? null : e.align;
    }

    /** 当前生效的段落文字（未改则返回原文）。 */
    public String textOf(int index) {
        Edit e = edits.get(index);
        if (e != null && e.text != null) return e.text;
        return originalText(index);
    }

    public String originalText(int index) {
        DocxModel.Para p = originalPara(index);
        if (p == null) return "";
        StringBuilder sb = new StringBuilder();
        for (DocxModel.Run r : p.runs) {
            if (r.image != null) continue;
            if (r.text != null) sb.append(r.text);
            if (r.lineBreak) sb.append('\n');
        }
        return sb.toString();
    }

    public List<Insert> insertsAfter(int anchor) {
        List<Insert> out = new ArrayList<>();
        for (Insert in : inserts) {
            if (in.anchor == anchor) out.add(in);
        }
        return out;
    }

    public Insert findInsert(int id) {
        for (Insert in : inserts) {
            if (in.id == id) return in;
        }
        return null;
    }

    public int insertCount() {
        return inserts.size();
    }

    public int deletedCount() {
        int n = 0;
        for (Edit e : edits.values()) {
            if (e.deleted) n++;
        }
        return n;
    }

    public boolean isDirty() {
        return cursor > 0;
    }

    // ------------------------------------------------------------ 修改

    private Edit edit(int index) {
        Edit e = edits.get(index);
        if (e == null) {
            e = new Edit();
            edits.put(index, e);
        }
        return e;
    }

    /** 改文字：传 null 表示撤销该段的文字修改。 */
    public void setText(int index, String text) {
        String orig = originalText(index);
        Edit e = edit(index);
        e.text = (text == null || text.equals(orig)) ? null : text;
        if (e.text == null && e.align == null && !e.deleted) edits.remove(index);
        commit();
    }

    public void setAlign(int index, Integer align) {
        Edit e = edit(index);
        e.align = align;
        if (e.text == null && e.align == null && !e.deleted) edits.remove(index);
        commit();
    }

    public void setDeleted(int index, boolean deleted) {
        Edit e = edit(index);
        e.deleted = deleted;
        if (!deleted && e.text == null && e.align == null) edits.remove(index);
        commit();
    }

    /** 在第 anchor 段之后插入一段，返回新增段落 id。 */
    public int insertAfter(int anchor) {
        Insert in = new Insert(nextInsertId--, anchor, "");
        inserts.add(in);
        commit();
        return in.id;
    }

    public void setInsertText(int id, String text) {
        Insert in = findInsert(id);
        if (in != null) {
            in.text = text == null ? "" : text;
            commit();
        }
    }

    public void removeInsert(int id) {
        Insert in = findInsert(id);
        if (in != null) {
            inserts.remove(in);
            commit();
        }
    }

    // ------------------------------------------------------------ 撤销 / 重做

    private void commit() {
        snapshot();
    }

    private void snapshot() {
        while (history.size() > cursor + 1) {
            history.remove(history.size() - 1);
        }
        Map<Integer, Edit> ec = new LinkedHashMap<>();
        for (Map.Entry<Integer, Edit> e : edits.entrySet()) ec.put(e.getKey(), e.getValue().copy());
        List<Insert> ic = new ArrayList<>();
        for (Insert in : inserts) ic.add(in.copy());
        history.add(new Object[]{ec, ic});
        cursor = history.size() - 1;
    }

    @SuppressWarnings("unchecked")
    private void restore() {
        Object[] st = history.get(cursor);
        edits.clear();
        edits.putAll((Map<Integer, Edit>) st[0]);
        inserts.clear();
        inserts.addAll((List<Insert>) st[1]);
    }

    public boolean canUndo() {
        return cursor > 0;
    }

    public boolean canRedo() {
        return cursor >= 0 && cursor < history.size() - 1;
    }

    public boolean undo() {
        if (!canUndo()) return false;
        cursor--;
        restore();
        return true;
    }

    public boolean redo() {
        if (!canRedo()) return false;
        cursor++;
        restore();
        return true;
    }

    /** 放弃全部修改。 */
    public void reset() {
        edits.clear();
        inserts.clear();
        snapshot();
    }
}
