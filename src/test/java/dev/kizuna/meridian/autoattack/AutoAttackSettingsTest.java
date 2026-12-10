package dev.kizuna.meridian.autoattack;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** 自动攻击本地设置：勾选切换、文件往返、损坏时保留原件。 */
public final class AutoAttackSettingsTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void togglingOneTierKeepsTheOthers() {
        // 去掉玩家一档，另外两档和挥拳不变；再切一次恢复。
        var noPlayers = AutoAttackSettings.DEFAULT.toggled(TargetChoice.Tier.PLAYER);
        assertFalse(noPlayers.allows(TargetChoice.Tier.PLAYER));
        assertTrue(noPlayers.allows(TargetChoice.Tier.HOSTILE) && noPlayers.allows(TargetChoice.Tier.CREATURE));
        assertEquals(AutoAttackSettings.WhenUnreachable.SWING, noPlayers.whenUnreachable());
        assertEquals(AutoAttackSettings.DEFAULT, noPlayers.toggled(TargetChoice.Tier.PLAYER));
    }

    @Test
    public void fileRoundTripsEveryField() throws IOException {
        // 没有文件时是缺省设置；存了再读内容一致。
        Path path = folder.getRoot().toPath().resolve("auto.json");
        assertEquals(AutoAttackSettings.DEFAULT, new AutoAttackSettingsFile(path).load());
        var settings = AutoAttackSettings.DEFAULT.toggled(TargetChoice.Tier.CREATURE).swingToggled();
        new AutoAttackSettingsFile(path).save(settings);
        assertEquals(settings, new AutoAttackSettingsFile(path).load());
    }

    @Test
    public void damagedFileIsKeptAndReadOnly() throws IOException {
        // 缺一档就整份拒绝，原件不动，本会话不再写回。
        Path path = folder.getRoot().toPath().resolve("auto.json");
        String damaged = "{\"format_version\": 1, \"targets\": {\"hostile\": true}, \"swing_when_unreachable\": true}";
        Files.writeString(path, damaged);
        var file = new AutoAttackSettingsFile(path);
        assertThrows(IOException.class, file::load);
        assertFalse(file.writable());
        assertThrows(IOException.class, () -> file.save(AutoAttackSettings.DEFAULT));
        assertEquals(damaged, Files.readString(path));
    }

    @Test
    public void unknownVersionIsRejected() {
        // 更新版本写的文件不按旧格式猜。
        var root = AutoAttackSettingsFile.encode(AutoAttackSettings.DEFAULT);
        root.add("format_version", JsonParser.parseString("2"));
        assertThrows(IllegalArgumentException.class, () -> AutoAttackSettingsFile.decode(root));
    }
}
