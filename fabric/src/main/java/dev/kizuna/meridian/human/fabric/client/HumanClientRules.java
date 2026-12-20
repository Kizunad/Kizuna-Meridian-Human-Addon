package dev.kizuna.meridian.human.fabric.client;

import dev.kizuna.meridian.config.TomlFile;

import java.nio.file.Path;
import java.util.Set;

/** 只影响本机画面的设置；启动时读一次。 */
record HumanClientRules(double drillCameraTravel) {
    static final String FILE_NAME = "meridian-human-client.toml";
    private static final String TRAVEL_KEY = "drill_camera_travel";

    /** 首次启动写出可编辑配置，损坏配置明确拒绝启动，与其他人体配置一致。 */
    static HumanClientRules load(Path file) {
        return TomlFile.load(file, HumanClientRules.class, "/" + FILE_NAME, HumanClientRules::parse);
    }

    /** 读随包默认值，不碰配置目录。 */
    static HumanClientRules defaults() {
        return parse(TomlFile.resource(HumanClientRules.class, "/" + FILE_NAME));
    }

    /** 幅度要在 0 到 1 之间，拼错的键也拒绝。 */
    static HumanClientRules parse(String text) {
        var data = TomlFile.parse(text, FILE_NAME);
        TomlFile.checkKeys(data, Set.of(TRAVEL_KEY), FILE_NAME, "");
        double travel = TomlFile.finiteNumber(data, TRAVEL_KEY, FILE_NAME, TRAVEL_KEY);
        if (travel < 0 || travel > 1) {
            throw TomlFile.invalid(FILE_NAME, TRAVEL_KEY + " 必须在 0 到 1 之间");
        }
        return new HumanClientRules(travel);
    }
}
