package com.fitagent.service.memory;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 画像键的规范形式，由抽取、恢复和历史召回共同使用。 */
public final class PreferenceKeys {
    public static final String LANGUAGE = "语言";
    public static final String ANSWER_STYLE = "回答风格";

    public static final Map<String, String> DESCRIPTIONS = Map.of(
            "运动偏好", "用户喜欢的运动项目", "运动场地", "用户常用的运动场所",
            LANGUAGE, "回复语种，例如中文、英文、日语",
            ANSWER_STYLE, "回复详略、语气或表达风格，例如详细、简略",
            "姓名", "用户姓名", "城市", "用户所在城市", "时区", "用户时区",
            "国家", "用户所在国家", "职业", "用户职业", "喜好", "未细分的个人喜好");

    private static final Pattern LEGACY_FIELD = Pattern.compile("^用户\\s*([^:：\\r\\n]+)[:：]\\s*(.+)$", Pattern.DOTALL);
    private static final Pattern LANGUAGE_VALUE = Pattern.compile(
            "^(?:简体中文|繁体中文|中文|汉语|普通话|英文|英语|日文|日语|韩文|韩语|[\\p{IsHan}]{1,8}[语文]|"
                    + "chinese|mandarin|english|japanese|korean|french|german|spanish|russian|arabic|portuguese|italian|[a-z]{2}(?:-[a-z]{2})?)$",
            Pattern.CASE_INSENSITIVE);

    /** 限制工具类实例化。 */
    private PreferenceKeys() {}

    /** 将偏好别名归一化为统一的存储键。 */
    public static String canonical(String key, String value) {
        String normalized = Normalizer.normalize(key.strip(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "语言偏好" -> {
                if (isLanguage(value)) yield LANGUAGE;
                if (value.matches(".*(?:详细|详尽|详略|啰嗦|简略|简短|简明|简洁|精简|简练|扼要|简要|精炼|口语|正式|幽默|风格|直白|concise|brief|detailed).*")) {
                    yield ANSWER_STYLE;
                }
                yield "";
            }
            case "回答语言", "回复语言", "回复语种", "language" -> LANGUAGE;
            case "语言风格", "回复风格", "回复详细程度", "回答详细程度", "表达风格" -> ANSWER_STYLE;
            case "名字", "name" -> "姓名";
            case "所在城市", "city" -> "城市";
            case "timezone", "time_zone" -> "时区";
            case "所在国家", "country" -> "国家";
            default -> normalized;
        };
    }

    /** 识别回复语言，避免与表达风格混淆。 */
    public static boolean isLanguage(String value) {
        return LANGUAGE_VALUE.matcher(value.strip()).matches();
    }

    /** 旧版曾把整段「用户字段: 值」存成偏好值。 */
    public static String restoreValue(String key, String value) {
        var field = LEGACY_FIELD.matcher(value.strip());
        if (!field.matches()) return value.strip();
        String body = field.group(2).strip();
        String canonicalKey = canonical(key, body);
        return !canonicalKey.isEmpty() && canonicalKey.equals(canonical(field.group(1), body)) ? body : value.strip();
    }

    /** 判断文本是否为旧版用户偏好字段。 */
    public static boolean isLegacyField(String content, Set<String> savedKeys) {
        var field = LEGACY_FIELD.matcher(content.strip());
        if (!field.matches()) return false;
        String rawKey = field.group(1).strip();
        String key = canonical(rawKey, field.group(2).strip());
        return "语言偏好".equals(rawKey) || DESCRIPTIONS.containsKey(key) || savedKeys.contains(key);
    }

    /** 识别旧版身份和偏好分类。 */
    public static boolean isProfileCategory(String category) {
        return "preference".equalsIgnoreCase(category) || "identity".equalsIgnoreCase(category);
    }
}
