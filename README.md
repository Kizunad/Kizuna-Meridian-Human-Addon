# Kizuna's Meridian Human Addon

经脉框架的独立人体附属，提供人体构型、初始状态、基础聚气内容，以及骨架、肌肉、器官和经脉模型。

文档入口：[项目说明](docs/wiki/Home.md) · [人体定义](docs/wiki/Human-Definition.md) · [聚气流程](docs/wiki/Gathering.md) · [人体模型](docs/wiki/Presentation.md) · [依赖与接入](docs/wiki/Integration.md)。

```bash
./gradlew build
./gradlew demo
python3 "scripts/check_docs.py"
```

本地构建默认依赖同级 `Kizuna-Meridian-Mod-Framework` 等相邻仓库；其他路径使用 `-Pkizuna.dir.framework="/path/to/framework"`（其余仓库按装配清单 id 同理）。交付 Java 25 附属库与 Protobuf 内容，客户端可作为 Fabric 资源容器加载；游戏界面由独立 UI 附属实现。

许可：PolyForm Noncommercial 1.0.0，见 [LICENSE](LICENSE)。

## 构建与测试

不需要维护者用的 kz 脚本。装好 JDK 25，把 [Kizuna-Meridian-Mod-Framework](https://github.com/Kizunad/Kizuna-Meridian-Mod-Framework) 和本仓克隆到同一个目录，在本仓目录运行：

```sh
python3 ../Kizuna-Meridian-Mod-Framework/scripts/siblings.py
./gradlew test
```

`siblings.py` 克隆缺的兄弟仓，并编好编译时要读的别的仓 JAR。GameTest、客户端验收和提 PR 的约定见[参与开发](https://github.com/Kizunad/Kizuna-Meridian-Mod-Framework/blob/main/CONTRIBUTING.md)。
