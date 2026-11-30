package com.ouzan.ozontest.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 采集解析的「字段识别报告」，用于从日志直接判断 schema 是否匹配。
 *
 * 现实问题：官方浏览器插件导出的 JSON 与内置解析器的字段名不一致（如 productName vs title），
 * 解析器不会报错，只会安静地什么都不填，导致下游全是 UNKNOWN。
 * 这份报告把「认了哪些、漏了哪些、哪些 facts 还是空」摊开写进日志。
 */
public class CollectSchemaReport {

    /** 原始 JSON 的顶层键 */
    public List<String> topLevelKeys = new ArrayList<String>();
    /** 成功映射的记录，形如 title<-subject */
    public List<String> mapped = new ArrayList<String>();
    /** 未被任何逻辑消费的顶层键 */
    public List<String> unrecognized = new ArrayList<String>();
    /** 解析后仍为空/UNKNOWN 的 facts 字段 */
    public List<String> emptyFacts = new ArrayList<String>();
    /** 疑似插件导出格式时的提示与建议映射 */
    public String hint = "";

    /** 内部：已被消费的顶层键 */
    final Set<String> consumed = new LinkedHashSet<String>();

    public void field(String target, String actualKey) {
        if (actualKey == null) return;
        consumed.add(actualKey);
        String rec = target + "<-" + actualKey;
        if (!mapped.contains(rec)) {
            mapped.add(rec);
        }
    }

    public void consume(String key) {
        if (key != null) consumed.add(key);
    }

    /**
     * 顶层键覆盖率：被消费的顶层键数。
     * 注意不要用 mapped.size()——attributes 每条属性都会记一次映射，
     * 会把数字吹到超过顶层键总数，反而看不出 schema 是否真的匹配。
     */
    public int recognized() {
        return consumed.size();
    }

    /** 细粒度映射条数（含 attributes.* 逐条），仅用于诊断展示 */
    public int mappedCount() {
        return mapped.size();
    }

    public String describe() {
        return "recognized=" + consumed.size() + "/" + topLevelKeys.size()
                + " mapped=" + mapped.size()
                + " ignored=" + unrecognized.size() + " emptyFacts=" + emptyFacts.size();
    }
}
