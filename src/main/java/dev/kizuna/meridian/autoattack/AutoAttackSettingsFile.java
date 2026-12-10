package dev.kizuna.meridian.autoattack;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.kizuna.meridian.combat.core.ProtectedJsonFile;
import java.io.IOException;
import java.nio.file.Path;
import java.util.EnumSet;

/**
 * 本地文件 {@code config/kizuna-meridian-auto-attack.json} 的格式。文件保护（大小上限、损坏保留原件、整份替换）
 * 走战斗界面的 {@link ProtectedJsonFile}。开关本身不存：每次进世界都是关着的。
 */
public final class AutoAttackSettingsFile {
    public static final int FORMAT_VERSION = 1;
    private static final String VERSION = "format_version";
    private static final String TARGETS = "targets";
    private static final String SWING = "swing_when_unreachable";
    private final ProtectedJsonFile file;

    public AutoAttackSettingsFile(Path path) {
        // 路径由客户端配置目录给。
        this.file = new ProtectedJsonFile(path, "meridian-auto-attack-");
    }

    public AutoAttackSettings load() throws IOException {
        // 没有文件时用缺省设置；损坏时抛出，调用方提示并以缺省设置继续，原件保留。
        return file.load(AutoAttackSettingsFile::decode).orElse(AutoAttackSettings.DEFAULT);
    }

    public boolean writable() {
        // 原件受保护时只在本会话生效。
        return file.writable();
    }

    public void save(AutoAttackSettings settings) throws IOException {
        // 整份写回。
        file.save(encode(settings));
    }

    static AutoAttackSettings decode(JsonObject root) {
        // 先认版本；三档和挥拳都要写全，缺一项按损坏处理。
        JsonElement version = root.get(VERSION);
        if (version == null || !version.isJsonPrimitive() || !version.getAsString().equals("" + FORMAT_VERSION)) {
            throw new IllegalArgumentException("自动攻击设置版本不受支持");
        }
        if (!(root.get(TARGETS) instanceof JsonObject entries)) {
            throw new IllegalArgumentException("自动攻击设置缺少 " + TARGETS);
        }
        var targets = EnumSet.noneOf(TargetChoice.Tier.class);
        for (TargetChoice.Tier tier : TargetChoice.Tier.values()) {
            if (flag(entries, name(tier))) {
                targets.add(tier);
            }
        }
        var unreachable = AutoAttackSettings.WhenUnreachable.NOTHING;
        if (flag(root, SWING)) {
            unreachable = AutoAttackSettings.WhenUnreachable.SWING;
        }
        return new AutoAttackSettings(targets, unreachable);
    }

    static JsonObject encode(AutoAttackSettings settings) {
        // 显式字段名保持格式稳定。
        var root = new JsonObject();
        root.addProperty(VERSION, FORMAT_VERSION);
        var entries = new JsonObject();
        for (TargetChoice.Tier tier : TargetChoice.Tier.values()) {
            entries.addProperty(name(tier), settings.allows(tier));
        }
        root.add(TARGETS, entries);
        root.addProperty(SWING, settings.whenUnreachable() == AutoAttackSettings.WhenUnreachable.SWING);
        return root;
    }

    private static String name(TargetChoice.Tier tier) {
        // 文件里的档名和枚举名脱钩，改枚举名不会读坏旧文件。
        return switch (tier) {
            case HOSTILE -> "hostile";
            case CREATURE -> "creature";
            case PLAYER -> "player";
        };
    }

    private static boolean flag(JsonObject object, String field) {
        // 只接受 true 和 false。
        JsonElement value = object.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("自动攻击设置 " + field + " 必须是 true 或 false");
        }
        return value.getAsBoolean();
    }
}
