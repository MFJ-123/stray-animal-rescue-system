package cn.edu.sar.domain.rescue;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import com.fasterxml.jackson.databind.JsonNode;
import static cn.edu.sar.domain.rescue.RescueProblem.*;

public record Command(JsonNode body) {
    public Command { valid(body != null && body.isObject(), "需要 JSON 对象"); }
    public String text(String key, int min, int max) {
        JsonNode value = body.path(key);
        valid(value.isTextual() || (min == 0 && (value.isMissingNode() || value.isNull())), key + " 格式错误");
        String s = value.asText("").strip();
        int length = s.codePointCount(0, s.length());
        valid(length >= min && length <= max, key + " 长度应为 " + min + " 至 " + max);
        return s;
    }
    public String choice(String key, String... allowed) {
        String s = text(key, 1, 40);
        valid(Set.of(allowed).contains(s), key + " 取值无效");
        return s;
    }
    public int integer(String key, int min, int max) {
        JsonNode n = body.path(key);
        valid(n.isIntegralNumber() && n.canConvertToInt() && n.intValue() >= min && n.intValue() <= max, key + " 超出范围");
        return n.intValue();
    }
    public int version() { return integer("expectedVersion",0,Integer.MAX_VALUE); }
    public long id(String key) { return parseId(body.path(key),key); }
    public Long optionalId(String key) { return body.hasNonNull(key) ? id(key) : null; }
    private static long parseId(JsonNode value, String key) {
        try {
            String s = value.asText();
            valid(value.isTextual() && s.matches("[1-9][0-9]*"), key + " 应为正整数编号字符串");
            return Long.parseLong(s);
        } catch (NumberFormatException ex) { throw new RescueProblem(400,key + " 超出编号范围"); }
    }
    public List<Long> ids(String key, int min, int max) {
        var result = new ArrayList<Long>();
        JsonNode a = body.path(key);
        valid((min == 0 && a.isMissingNode()) || (a.isArray() && a.size() >= min && a.size() <= max), key + " 数量无效");
        for (JsonNode item : a) {
            long id = parseId(item,key);
            valid(!result.contains(id), key + " 包含重复编号");
            result.add(id);
        }
        return result;
    }
    public Instant time(String key) {
        try { return Instant.parse(text(key,1,40)); }
        catch (DateTimeParseException ex) { throw new RescueProblem(400,key + " 须使用带时区的 ISO 时间"); }
    }
}
