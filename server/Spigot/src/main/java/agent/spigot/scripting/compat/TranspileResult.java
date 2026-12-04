package agent.spigot.scripting.compat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 一次转译的结果：改写后的源码 + 给服主看的说明。
 *
 * <p>{@link #notes} 是「做了什么」（例如 Python 转成了 JavaScript），
 * {@link #warnings} 是「做不到什么」（例如 import 被忽略），两者都会写进日志，
 * 让扩展作者知道自己的脚本为什么行为和以前不一样。
 */
public final class TranspileResult {

    /** 改写后的源码。 */
    public String code;
    /** 源语言：javascript / lua / python。 */
    public final String language;
    /** 是否真的改动了源码。 */
    public boolean changed;
    public final List<String> notes = new ArrayList<>();
    public final List<String> warnings = new ArrayList<>();

    public TranspileResult(String code, String language) {
        this.code = code;
        this.language = language;
    }

    public TranspileResult note(String message) {
        notes.add(message);
        return this;
    }

    public TranspileResult warn(String message) {
        warnings.add(message);
        return this;
    }

    public boolean ok() {
        return warnings.isEmpty();
    }

    public List<String> notes() {
        return Collections.unmodifiableList(notes);
    }

    public List<String> warnings() {
        return Collections.unmodifiableList(warnings);
    }

    /** 一行摘要，直接进日志。 */
    public String summary() {
        StringBuilder out = new StringBuilder(language);
        if (!notes.isEmpty()) out.append("：").append(String.join("；", notes));
        if (!warnings.isEmpty()) out.append("；警告：").append(String.join("；", warnings));
        return out.toString();
    }
}
