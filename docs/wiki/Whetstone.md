# 磨石

2026-12-07 源码，未发布。用户 12-06 定：三块铁锭合成一块磨石，用磨石修兵器；磨石通用，越磨效果越差。

## 合成与使用

- 物品 `meridian_human_host:whetstone`，三块铁锭横排一行，工作台合成，最多叠 16 块。拿到铁锭时配方书解锁。
- 副手拿磨石、主手拿受损的带刃兵器，按住右键打磨。读满用掉一块磨石，补回兵器的一份耐久；中途松手不补不耗。
- 哪些兵器能磨看物品标签 `meridian_human_host:sharpenable`，随包写了 `#minecraft:swords`、`#minecraft:axes`。以后的新兵器把自己加进这个标签就行。
- 主手拿磨石、兵器满耐久、主手不在标签里：都不接手右键，也不耗磨石。

## 越磨越差

每件兵器在物品上记磨过几次（数据组件 `meridian_human_host:sharpened`）。第 n 次（从 0 数）补回最大耐久的
`基准 × (1 − n × decay_step)`，磨满 `max_sharpenings` 次后磨不动：石头在刃上打滑一下（剪辑 `whetstone_slip`，火星稀、声音发闷），
不耗磨石，磨石冷却 1 秒。

| 兵器 | 基准 | 五次依次补回 | 合计 |
|---|---|---|---|
| 普通兵器（配置 `base_ratio`） | 10% | 10%、8%、6%、4%、2% | 30% |
| 附属登记的兵器（例：剧情的养父旧剑） | 25% | 25%、20%、15%、10%、5% | 75% |

铁砧修理不清这个次数（否则铁砧加磨石能无限续）。物品说明按次数多一句叙事的话（磨过／磨薄／磨不动三档），不出次数和百分比。

附属给自家兵器另定基准：`HumanWhetstone.registerBase(Item, DoubleSupplier)`，同一件只能登记一次，每次打磨时取数，可以接附属自己的配置。物品还须在 `sharpenable` 标签里。

## 动作与身体

- 打磨剪辑 `whetstone_grind`（PA，原长 2.4 秒）、打滑剪辑 `whetstone_slip`，各自一段，不借别的动作。
- 读条长短按双臂六块肌肉（左右肱二头肌、肱三头肌、肱桡肌）此刻的爆发功率 ÷ 基础值求平均，已含成长、疲劳、伤势；夹进 `[burst_minimum, burst_maximum]` 后去除 `use_ticks`：常人 60 tick，最快 48、最慢 80。读条比剪辑长时剪辑按比例放慢。
- 每推一刀（12 tick）一声磨刀声（原版砂轮使用声，压低音量、抬高音调）和几点电火花粒子；读满一声收尾。

## 配置

`config/meridian-human-whetstone.toml`，首次启动写出，损坏拒绝启动：`base_ratio`、`decay_step`、`max_sharpenings`、`use_ticks`、`burst_minimum`、`burst_maximum`，含义见文件内注释。

## 图鉴

暂停菜单的快捷操作里有「磨石」图鉴页（原版对话框 `meridian_human_host:whetstone_guide`），带框 128 图在 `textures/item/guide/whetstone.png`。说明文字待 Gemini 4 起草（语言文件里标〔待 Gemini〕）。

## 测试

- 单测 `HumanWhetstoneRulesTest`：递减、补不过量、身体快慢、坏配置拒绝。
- GameTest `HumanWhetstoneGameTest`：五次递减再打滑不耗；只在副手、只对受损的标签兵器生效；中途松手不补不耗、新鲜身体读条 60 tick。
