package cn.blockforge.wushiwuzhong.config;

import cn.blockforge.wushiwuzhong.logic.DoomBook;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

/**
 * 无始无终 · 控制台配置存储。
 *
 * <p>只注册无始无终自己的功能开关与用户指定要放进控制台的 JavaAgent / 底层开关，
 * 全部键与 {@code config/wushiwuzhong.properties} 共用同一文件。布尔项点击立即写盘，
 * 文本项回车后写盘。</p>
 */
public final class WswzConfig {

    public record Setting(String category, String key, String label, String description, boolean defaultValue) {
    }

    public record TextSetting(String category, String key, String label, String description,
            String defaultValue, List<String> options) {
    }

    private static final LinkedHashMap<String, Setting> SETTINGS = new LinkedHashMap<>();
    private static final LinkedHashMap<String, Boolean> VALUES = new LinkedHashMap<>();
    private static final LinkedHashMap<String, TextSetting> TEXT_SETTINGS = new LinkedHashMap<>();
    private static final LinkedHashMap<String, String> CATEGORY_LABELS = new LinkedHashMap<>();
    private static final LinkedHashMap<String, String> TEXT_DEFAULTS = new LinkedHashMap<>();
    private static final LinkedHashMap<String, String> TEXT_VALUES = new LinkedHashMap<>();
    private static final Path FILE = Paths.get("config", "wushiwuzhong.properties");
    private static boolean loaded;

    static {
        // —— 无始无终本体 ——
        add("attack", "attack.left_click", "左键秒杀", "左键命中活物即处决（血量归零+死亡，不移除、不传送）", true);
        add("attack", "attack.sweep", "左键范围横扫", "以目标为中心 2 格横扫周围活物", true);
        add("attack", "attack.right_click", "右键秒杀", "右键秒杀全维度所有非玩家实体，并写入禁生成表", true);
        add("attack", "attack.force", "强力处决", "处决后结构性移除并用空实体顶替", true);
        add("attack", "attack.cycle", "循环处决", "追查名单每刻补刀直到目标死亡", true);
        add("attack", "attack.root_sever", "断根（清引用）", "左右键击杀后用静态根 BFS 摘掉第三方容器里对目标的引用", true);
        add("attack", "attack.root_sever_remove_entity", "断根后移除目标", "断根后额外把目标从世界实体表移除（左键默认不移除）", false);
        add("attack", "attack.root_sever_only_survives", "仅存活时断根", "只有目标血量仍 > 0 时才断根（左键归零后默认仍断根）", false);
        add("attack", "blacklist.enabled", "黑名单", "处决后把实体类型记入黑名单，并阻止其重新生成", true);
        add("health", "health.rewrite", "改血链加强", "按名字把所有写血方法一并调零", true);
        add("health", "health.sweep", "全字段暴力改血", "无视字段名扫描所有数值槽归零", true);
        add("remove", "remove.hostile_purge", "右键清除敌对", "右键清除当前维度敌对生物", true);
        add("defend", "defend.active", "持剑不死", "持剑者的伤害/死亡/旁路伤害全部拦截", true);
        add("defend", "defend.reflect", "反弹处决攻击者", "伤害持剑者的生物会被反向处决", true);
        add("intercept", "intercept.third_party_death", "拦截第三方死亡画面", "阻止第三方模组的死亡界面打开", true);
        add("intercept", "intercept.item_damage", "拦截耐久篡改", "阻止武器耐久被写值或改为 null", true);
        add("guard", "guard.commands", "指令防护", "拦截 /kill /clear /ban 等指令", true);
        add("guard", "guard.op", "持剑 OP 封印", "持剑自动满级 OP，且无法被降级", true);
        add("antidisarm", "antidisarm.enabled", "防缴械（槽0备份回填）", "剑被缴械/丢弃时自动回填第 0 格", true);
        add("selfheal", "selfheal.antiintercept.enabled", "反拦截冗余通道", "Mixin 通道与事件通道双通道互检", true);

        // —— JavaAgent（只列用户指定项）——
        add("backend-agent", "JavaAgent总开关", "JavaAgent总开关", "JavaAgent 功能总开关", true);
        addText("backend-agent", "JavaAgent挂载方式", "JavaAgent挂载方式", "auto / jna / nativeagent / loadagent0 / vm / enqueue / impl",
                "auto", List.of("auto", "jna", "nativeagent", "loadagent0", "vm", "enqueue", "impl"));
        addText("backend-agent", "JavaAgent挂载超时", "JavaAgent挂载超时", "早期挂载同步等待（秒）", "15", List.of());
        add("backend-agent", "JavaAgent线程清理", "JavaAgent线程清理", "清理关闭进程的钩子线程、shutdown 钩子与事件总线", true);
        add("backend-agent", "JavaAgent代理参数审计", "JavaAgent代理参数审计", "拦截并记录带 JavaAgent 参数的进程创建/自重启", true);
        add("backend-agent", "JavaAgent拦截关闭进程", "JavaAgent拦截关闭进程", "拦下 System.exit / Runtime.exit / halt 与进程终止", true);
        add("backend-agent", "JavaAgent独立巡检", "JavaAgent独立巡检", "独立线程周期巡检关键类与方法是否被改回、再劫持", true);
        add("backend-agent", "JavaAgent循环守卫", "JavaAgent循环守卫", "给热点循环加开销超限保护，避免被拖进死循环", true);
        add("backend-agent", "JavaAgent服务表守卫", "JavaAgent服务表守卫", "扫除服务表中的第三方 ModLauncher 服务项", true);
        add("backend-agent", "JavaAgent拦截CFT", "JavaAgent拦截CFT", "每 200ms 拦截第三方 ClassFileTransformer", true);
        add("backend-agent", "JavaAgent空壳", "JavaAgent空壳", "第三方类方法体掏空", true);
        add("backend-agent", "JavaAgent全返回", "JavaAgent全返回", "在空壳上叠加：方法直接返回默认值", true);
        add("backend-agent", "JavaAgent模型兜底", "JavaAgent模型兜底", "第三方模型/贴图缺失时用空模型顶替", true);
        add("backend-agent", "JavaAgent清空", "JavaAgent清空", "与空壳叠加：清空第三方类方法体", true);
        add("backend-agent", "JavaAgent反射拦截", "JavaAgent反射拦截", "拦截第三方反射调用点", true);
        add("backend-agent", "JavaAgentUnsafe拦截", "JavaAgentUnsafe拦截", "拦截第三方 Unsafe 调用点", true);
        add("backend-agent", "JavaAgent字节码API剥除", "JavaAgent字节码API剥除", "剥除第三方 Javassist / ClassLoader 设置调用点", true);
        add("backend-agent", "JavaAgent详细日志", "JavaAgent详细日志", "输出详细 JavaAgent 日志", false);
        add("backend-agent", "JavaAgent数据包守卫", "JavaAgent数据包守卫", "拦截针对本模组的数据包字段篡改", true);
        add("backend-agent", "JavaAgent文件IO守卫", "JavaAgent文件IO守卫", "拦截对模组 jar 与配置文件的写删改", true);
        add("backend-agent", "JavaAgentFML兜底", "JavaAgentFML兜底", "补上 Forge/FML 事件与类加载路径的兜底守卫", true);
        add("backend-agent", "JavaAgent线程剥除", "JavaAgent线程剥除", "剥除第三方模组创建的监控/守护线程", true);
        add("backend-agent", "JavaAgent线程调度剥除", "JavaAgent线程调度剥除", "剥除第三方对主线程/渲染线程的调度与延迟任务", true);
        add("backend-agent", "JavaAgent静态块兜底", "JavaAgent静态块兜底", "捕获第三方静态块与类初始化阶段抛出的致命错误", true);
        add("backend-agent", "JavaAgent事件闸门", "JavaAgent事件闸门", "阻止第三方模组取消/篡改无始无终关心的事件", true);
        add("backend-agent", "JavaAgent栏位保护", "JavaAgent栏位保护", "保护剑与关键物品所在的快捷栏/背包栏位不被替换", true);
        add("backend-agent", "JavaAgent自愈", "JavaAgent自愈", "监控无始无终的类与事件处理器被修改、注销后自动恢复", true);
        add("backend-agent", "JavaAgent注入抹除", "JavaAgent注入抹除", "抹除第三方 JavaAgent 对无始无终类的方法体注入", true);

        // —— 底层（只列用户指定项）——
        add("backend-core", "底层总开关", "底层总开关", "JVMTI 与原生守护总开关", true);
        add("backend-core", "底层JVMTI锁定", "底层JVMTI锁定", "锁定 JVMTI 能力位，禁止第三方关闭或清空", true);
        add("backend-core", "底层类加载钩子", "底层类加载钩子", "启用 JVMTI ClassFileLoadHook，覆盖隐藏类与 retransform", true);
        add("backend-core", "底层服务拦截1", "底层服务拦截1", "拦截 ModLauncher 服务 1：ITransformationService", true);
        add("backend-core", "底层服务拦截2", "底层服务拦截2", "拦截 ModLauncher 服务 2：ILaunchPluginService", true);
        add("backend-core", "底层服务拦截3", "底层服务拦截3", "拦截 ModLauncher 服务 3：ITransformerDiscoveryService", true);
        add("backend-core", "底层服务拦截4", "底层服务拦截4", "拦截 ModLauncher 服务 4：ImmediateWindowProvider", true);
        add("backend-core", "底层服务拦截5", "底层服务拦截5", "拦截 ModLauncher 服务 5：ILanguageProvider", true);
        add("backend-core", "底层服务拦截6", "底层服务拦截6", "拦截 ModLauncher 服务 6：ICoreModProvider", true);
        add("backend-core", "底层服务拦截7", "底层服务拦截7", "拦截 ModLauncher 服务 7：IModLocator", true);
        add("backend-core", "底层服务拦截8", "底层服务拦截8", "拦截 ModLauncher 服务 8：IDependencyLocator", true);
        addText("backend-core", "底层服务拦截9", "底层服务拦截9", "留空=按 1~8 各项；true=1~8 全开；false=1~8 全关", "", List.of());
        addText("backend-core", "底层JVMTI模式", "底层JVMTI模式", "all=47槽 / safe=19槽", "all", List.of("all", "safe"));
        add("backend-core", "底层JVMTI隐藏栈帧", "底层JVMTI隐藏栈帧", "在 JVMTI 回调中隐藏无始无终的栈帧", true);
        add("backend-core", "底层JVMTI能力探测拦截", "底层JVMTI能力探测拦截", "阻止第三方探测 JVMTI 能力与探针", true);
        add("backend-core", "底层JVMTI拦截注入", "底层JVMTI拦截注入", "拒绝第三方在运行期 attach/loadAgent", true);
        add("backend-core", "底层JVMTI拒绝GetEnv", "底层JVMTI拒绝GetEnv", "对外部线程的 JNI_GetEnv 请求返回拒绝", true);
        add("backend-core", "底层JVMTI拦截", "底层JVMTI拦截", "拦截第三方对 JVMTI 的禁用、清空与反初始化", true);
        addText("backend-core", "底层JVMTI监控间隔", "底层JVMTI监控间隔", "秒；0=关闭监控线程", "5", List.of());
        add("backend-core", "底层原生库拦截", "底层原生库拦截", "按 SHA-256 黑名单拦截原生库加载", true);
        add("backend-core", "底层原生库路径拦截", "底层原生库路径拦截", "按原生库路径拦截加载", false);
        add("backend-core", "底层LdrLoadDll拦截", "底层LdrLoadDll拦截", "拦截 LdrLoadDll 原生库加载入口", false);
        addText("backend-core", "底层原生库黑名单", "底层原生库黑名单", "SHA-256 十六进制，逗号分隔", "", List.of());
        add("backend-core", "底层注入入口拦截", "底层注入入口拦截", "拦截 LoadLibrary / JNI 注入入口", true);
        addText("backend-core", "底层GDI防御", "底层GDI防御", "off=关；glfw_pass=拦第三方；force=全拦（供摧毁渲染物品使用）", "off",
                List.of("off", "glfw_pass", "force"));
        add("backend-core", "底层低级钩子", "底层低级钩子", "启用底层低级钩子（默认关闭）", false);
        add("backend-core", "底层热API钩子", "底层热API钩子", "热路径 API 钩子", true);
        add("backend-core", "底层原生守护线程", "底层原生守护线程", "启动原生守护线程周期巡检", true);
        addText("backend-core", "底层守护线程优先级", "底层守护线程优先级", "realtime / time_critical / highest", "realtime",
                List.of("realtime", "time_critical", "highest"));
        add("backend-core", "底层守护线程隐藏", "底层守护线程隐藏", "从线程枚举中隐藏原生守护线程", true);
        addText("backend-core", "底层守护线程周期", "底层守护线程周期", "毫秒", "200", List.of());

        // —— 日志 ——
        add("backend-log", "日志文件", "日志文件", "是否写日志文件（关闭后不产生任何日志文件）", true);
        add("backend-log", "详细日志", "详细日志", "是否输出详细日志", false);
        addText("backend-log", "日志文件路径", "模组专属详细日志文件", "相对游戏目录，默认 logs/wswz.log", "logs/wswz.log", List.of());
    }

    private WswzConfig() {
    }

    private static String categoryLabelFor(String category) {
        return switch (category) {
            case "attack" -> "攻击";
            case "health" -> "改血";
            case "remove" -> "移除";
            case "defend" -> "防御";
            case "intercept" -> "拦截";
            case "guard" -> "指令与权限";
            case "antidisarm" -> "防缴械";
            case "selfheal" -> "反拦截与自愈";
            case "backend-agent" -> "JavaAgent";
            case "backend-core" -> "底层";
            case "backend-log" -> "日志";
            default -> category;
        };
    }

    private static void add(String category, String key, String label, String description, boolean defaultValue) {
        SETTINGS.put(key, new Setting(category, key, label, description, defaultValue));
        VALUES.put(key, defaultValue);
        CATEGORY_LABELS.putIfAbsent(category, categoryLabelFor(category));
    }

    private static void addText(String category, String key, String label, String description,
            String defaultValue, List<String> options) {
        TEXT_SETTINGS.put(key, new TextSetting(category, key, label, description,
                defaultValue == null ? "" : defaultValue,
                options == null ? List.of() : List.copyOf(options)));
        TEXT_DEFAULTS.put(key, defaultValue == null ? "" : defaultValue);
        TEXT_VALUES.put(key, defaultValue == null ? "" : defaultValue);
        CATEGORY_LABELS.putIfAbsent(category, categoryLabelFor(category));
    }

    private static void ensureLoaded() {
        if (!loaded) {
            load();
        }
    }

    public static synchronized void load() {
        loaded = true;
        for (Setting setting : SETTINGS.values()) {
            VALUES.put(setting.key(), setting.defaultValue());
        }
        TEXT_VALUES.clear();
        TEXT_VALUES.putAll(TEXT_DEFAULTS);
        try {
            if (Files.isRegularFile(FILE)) {
                Properties properties = new Properties();
                try (Reader in = Files.newBufferedReader(FILE, StandardCharsets.UTF_8)) {
                    properties.load(in);
                }
                for (Setting setting : SETTINGS.values()) {
                    String raw = properties.getProperty(setting.key());
                    if (raw != null) {
                        VALUES.put(setting.key(), Boolean.parseBoolean(raw.trim()));
                    }
                }
                for (String key : TEXT_SETTINGS.keySet()) {
                    String raw = properties.getProperty(key);
                    if (raw != null) {
                        TEXT_VALUES.put(key, raw.trim());
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    public static synchronized void save() {
        try {
            Path parent = FILE.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            // 保留同一文件中由 JavaAgent/底层写入、但未显示在面板里的键，避免互相覆盖。
            Properties properties = new Properties();
            try {
                if (Files.isRegularFile(FILE)) {
                    try (Reader in = Files.newBufferedReader(FILE, StandardCharsets.UTF_8)) {
                        properties.load(in);
                    }
                }
            } catch (IOException ignored) {
            }
            for (Setting setting : SETTINGS.values()) {
                properties.setProperty(setting.key(), Boolean.toString(isEnabled(setting.key())));
            }
            for (var entry : TEXT_VALUES.entrySet()) {
                properties.setProperty(entry.getKey(), entry.getValue());
            }
            try (Writer out = Files.newBufferedWriter(FILE, StandardCharsets.UTF_8)) {
                properties.store(out, "wushiwuzhong");
            }
        } catch (IOException ignored) {
        }
    }

    public static synchronized boolean isEnabled(String key) {
        ensureLoaded();
        Boolean value = VALUES.get(key);
        if (value != null) {
            return value;
        }
        Setting setting = SETTINGS.get(key);
        return setting != null && setting.defaultValue();
    }

    public static synchronized void set(String key, boolean value) {
        ensureLoaded();
        if (!SETTINGS.containsKey(key)) {
            return;
        }
        VALUES.put(key, value);
        save();
    }

    public static synchronized boolean toggle(String key) {
        ensureLoaded();
        boolean next = !isEnabled(key);
        if (SETTINGS.containsKey(key)) {
            VALUES.put(key, next);
            save();
        }
        return next;
    }

    /** 清空实体类型黑名单：服务端 DoomBook 的记名列表与追查标记。 */
    public static synchronized void clearBlacklist() {
        DoomBook.clear();
    }

    public static synchronized List<Setting> settings() {
        ensureLoaded();
        return new ArrayList<>(SETTINGS.values());
    }

    public static synchronized List<TextSetting> textSettings() {
        ensureLoaded();
        return new ArrayList<>(TEXT_SETTINGS.values());
    }

    public static synchronized List<String> categories() {
        ensureLoaded();
        return new ArrayList<>(new LinkedHashSet<>(CATEGORY_LABELS.values()));
    }

    public static String categoryLabel(String category) {
        return CATEGORY_LABELS.getOrDefault(category, category);
    }

    public static String categoryKey(String label) {
        for (var entry : CATEGORY_LABELS.entrySet()) {
            if (entry.getValue().equals(label)) {
                return entry.getKey();
            }
        }
        return "attack";
    }

    public static synchronized List<Setting> byCategory(String category) {
        ensureLoaded();
        List<Setting> result = new ArrayList<>();
        for (Setting setting : SETTINGS.values()) {
            if (setting.category().equals(category)) {
                result.add(setting);
            }
        }
        return result;
    }

    public static synchronized List<TextSetting> textByCategory(String category) {
        ensureLoaded();
        List<TextSetting> result = new ArrayList<>();
        for (TextSetting setting : TEXT_SETTINGS.values()) {
            if (setting.category().equals(category)) {
                result.add(setting);
            }
        }
        return result;
    }

    public static synchronized Set<String> keys() {
        ensureLoaded();
        return new LinkedHashSet<>(SETTINGS.keySet());
    }

    public static synchronized String getText(String key) {
        ensureLoaded();
        return TEXT_VALUES.getOrDefault(key, TEXT_DEFAULTS.getOrDefault(key, ""));
    }

    public static synchronized void setText(String key, String value) {
        ensureLoaded();
        if (!TEXT_SETTINGS.containsKey(key)) {
            return;
        }
        TEXT_VALUES.put(key, value == null ? "" : value);
        save();
    }

    public static synchronized List<String> textKeys() {
        ensureLoaded();
        return new ArrayList<>(TEXT_SETTINGS.keySet());
    }
}
