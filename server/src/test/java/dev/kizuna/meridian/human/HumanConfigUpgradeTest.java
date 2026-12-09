package dev.kizuna.meridian.human;

import dev.kizuna.meridian.config.TomlFile;
import dev.kizuna.meridian.human.server.HumanDamageRules;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 旧版导出的配置缺新版加的节或键：照常加载，文件补齐写回，服主改过的值和删掉的名单项不动。 */
public final class HumanConfigUpgradeTest {
    private static final double EPSILON = 1e-12;
    private static final String VILLAGER_LINE = "\"minecraft:villager\" = true\n";

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void anOldDamageConfigMissingANewSectionLoadsAndIsCompletedOnDisk() throws Exception {
        String defaults = TomlFile.resource(HumanDamageRules.class, "/" + HumanDamageRules.FILE_NAME);
        int numbStart = defaults.lastIndexOf("\n\n", defaults.indexOf("[bodiless_numb]"));
        String old = defaults.substring(0, numbStart + 1)
                .replace(VILLAGER_LINE, "")
                .replace("abdomen = 1.5", "abdomen = 2.0");
        assertFalse(old.contains("bodiless_numb"));
        Path file = folder.getRoot().toPath().resolve(HumanDamageRules.FILE_NAME);
        Files.writeString(file, old, StandardCharsets.UTF_8);

        HumanDamageRules loaded = HumanDamageRules.load(file);
        String written = Files.readString(file, StandardCharsets.UTF_8);

        assertEquals(HumanDamageRules.defaults().bodilessNumb(), loaded.bodilessNumb());
        assertEquals(2.0, loaded.multiplier("human:adult", "abdomen"), EPSILON);
        assertTrue(written.startsWith(old));
        assertTrue(written.contains("[bodiless_numb]"));
        assertFalse("删掉的名单项不补回去", written.contains(VILLAGER_LINE));
        assertEquals(loaded.bodilessNumb(), HumanDamageRules.parse(written).bodilessNumb());
        HumanDamageRules.load(file);
        assertEquals("补齐过的文件再加载不再改动", written, Files.readString(file, StandardCharsets.UTF_8));
    }
}
