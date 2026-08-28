package io.qaiu.preview.convert;

import io.vertx.core.json.JsonObject;

/**
 * 影响输出结果的参数都要参与缓存 key，否则换了参数会读到旧产物。
 * password 不进 key（用 hash 参与，避免明文落到文件名）。
 */
public record ConvertOptions(
        boolean landscape,
        boolean singlePageSheets,
        String nativePageRanges,
        String password
) {
    public static ConvertOptions from(JsonObject o) {
        if (o == null) o = new JsonObject();
        return new ConvertOptions(
                o.getBoolean("landscape", false),
                o.getBoolean("singlePageSheets", true),   // 表格默认整表一页
                o.getString("nativePageRanges"),
                o.getString("password")
        );
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject()
                .put("landscape", landscape)
                .put("singlePageSheets", singlePageSheets);
        if (nativePageRanges != null) o.put("nativePageRanges", nativePageRanges);
        if (password != null) o.put("password", password);
        return o;
    }

    /** 参与缓存 key 的稳定指纹，密码只取长度+hash。 */
    public String fingerprint() {
        return landscape + "|" + singlePageSheets + "|"
                + (nativePageRanges == null ? "" : nativePageRanges) + "|"
                + (password == null ? "" : Integer.toHexString(password.hashCode()));
    }
}
