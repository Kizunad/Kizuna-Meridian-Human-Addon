# 区域环境服务

Human 为可信服务端宿主提供位置查询、真元释放、交接回收和世界时钟。调用方和玩家使用同一个 Framework Store 与区域库存。

## 发现与协议

按 Framework 的接口类型 `dev.kizuna.meridian.server.EnvironmentHostEntrypoint` 从 Fabric entrypoint `meridian_environment_host` 取出入口，直接调用 `byte[] exchange(byte[])`，不反射查方法。只允许服务器主线程调用，不提供客户端网络频道，调用方不依赖 Human 私有 Java 实现。

协议源为 `shared/src/main/proto/kizuna/meridian/human/environment_host.proto`，包名 `kizuna.meridian.human.v1`，Java 外部类 `EnvironmentHostMessages`。库存、时钟和失败码引用 Framework Protobuf。`protocol_version=1`，非空白的 `request_id` 用于关联响应。

| 操作 | 请求 | 结果 |
|---|---|---|
| `query`（10） | `RegionQuery`：规范维度 ID、方块 X/Z | `region`；没有区域时不设置 result |
| `release`（11） | `RegionRelease`：全局唯一 ID、原位置、库存明细 | `released`：可选来源 ID、`duplicate`、`persisted` |
| `clock`（12） | 必须为 true | `now`：时间域、世界 epoch、毫秒 |
| `forget_release`（新增 13） | 已持久删除原释放的 ID | `forgotten`（新增 15）：`ForgetReleaseResult.persisted` |
| `draw`（新增 14） | `RegionDraw`：全局唯一 ID、装置位置、想取的元数；`keep = true` 是取走，见下 | `drawn`（新增 16）：可选来源 ID、实际取到的明细、`duplicate`、`persisted` |
| `forget_draw`（新增 15） | 持有方已持久记账、删了原请求的取走 ID | `forgotten_draw`（新增 17）：`ForgetDrawResult.persisted` |

`ForgetReleaseResult.persisted` 的字段号为 1，值为 true 才确认遗忘。请求和响应的新增编号分别接原最大号 12、14 之后，不复用编号。`ReleaseResult.persisted` 为字段 3，`duplicate` 语义保持不变。两个必装模块一起更新，无旧接口接线或降级。

尚未绑定世界返回 `unbound=true`；线程错误返回 `ACCESS_DENIED`。非法维度返回 `INVALID_REQUEST`，不存在的维度返回 `ENVIRONMENT_UNAVAILABLE`。

## 查询、受理与入账

查询按方块坐标换算区域，负坐标向下整除。有灵气的维度（地形配置里列出的：随包是主世界和下界，见 Framework 的 `generation.dimension_id`、`extra_dimension_ids`）的区域按固定中心群系初始化一次，后续读取已保存库存。来源 ID 为 `human:world_<epoch>/<维度的命名空间>/<维度名>/<区域X>/<区域Z>`，如 `…/minecraft/overworld/…`、`…/minecraft/the_nether/…`。`RegionView` 包含来源 ID、体积、逐属性/相态库存、浓度、revision 和 `spare_absorption_per_second`，不限制属性命名空间。`spare_absorption_per_second` 是从查询时刻起一秒内还剩的共享速率（元/秒），扣掉了吐纳的身体和装置取用已占的部分，也扣掉了取用规则里防舍入的那点余量，所以等于这一秒装置取用最多能拿到的速率；低于最小可流转量（`QiAccounting.MIN_TRANSFER_QI`）的余数一份也取不出，按 0 报；窗口已到期、还没续上时按当前上限算。Brewing 起熬前用它估环境能给这一锅多少。

释放库存必须非空，数量、密度、相态及重复明细由 Framework 校验。同 ID 同完整内容返回 `duplicate=true`，不重新排队；同 ID 改变位置或库存返回 `REQUEST_ID_CONFLICT`。重试始终携带原内容，释放 ID 不得复用。

首次受理只在内存登记 ID、完整请求及待入账事实，立即返回 `persisted=false`。Human 在 END_SERVER_TICK 把所有未确认释放及待保存遗忘连同整个世界状态截成一份快照，交给写盘线程 `meridian-human-save`；编码、压缩、fsync 和改名都在那条线程上做，趁这一 tick 结束到下一 tick 开始之间的空闲写。下一 tick 的 START_SERVER_TICK 先等这份写完、在主线程收回结果，然后才跑这一 tick 的游戏逻辑。普通世界保存与批量保存共用 tick 限制，**运行中每 tick 最多尝试一次整份保存，失败也不在同 tick 重试**。没有待保存交接时，重复请求只查最近一次成功保存的 ID 集合，不做文件 I/O。

只有该 ID 已包含在一次完整成功的保存中，重发 `release` 才返回 `persisted=true`；加载正式文件时也恢复该确认集合。不能用 `duplicate` 代替持久化确认。正常磁盘、每 tick 重试时，受理到取得确认最多两个服务器 tick，20 TPS 时约 100 毫秒；这包含模组回调顺序及当 tick 已保存的情况。主线程只花截快照的时间（实测约 0.1 毫秒）；两 tick 之间的空闲够写完就不再占主线程，不够时（服务器已经跑不满 20 TPS，或 GameTest 服务端这种 tick 之间不睡眠的情况）下一 tick 开头等剩下的部分，最多等满一次写盘，和同步写盘一样。故障、暂停或低 TPS 下没有有限墙钟保证。

有灵气的维度里，外部释放到对应来源的下一个 30 秒供给窗才入账；别的维度（如末地）到受理后的下一个 30 秒边界进入默认账户。入账失败保留队列，下次续窗重试；本窗内不改变玩家使用的来源 revision。身体、区域、默认账户、`release_ids` 与 `pending_credits` 同存 `data/meridian_human.dat`。

## 装置取用

`draw` 给炼药釜这类装置从所在区域取真元，接 Framework 的[装置取用](https://github.com/Kizunad/Kizuna-Meridian-Mod-Framework/wiki/Environment-Qi#装置取用)：

1. 同 ID 同完整内容返回首次结果和 `duplicate=true`，不再取；同 ID 改了位置或数量返回 `REQUEST_ID_CONFLICT`。`amount` 必须是正有限数，否则 `INVALID_REQUEST`。
2. 没有灵气的维度（地形配置里没列的，如末地）没有区域，返回不设 `source_id` 的空结果。
3. 受理时先结清已到期的供给窗口，再从受理时刻起记一秒区间 `[now, now+1s)`，窗口剩下不到一秒就截到窗尾。
4. 能取的量 = 想取的、`(spareRate − 窗口上限 × 1e-9) × 区间秒数`（速率低于最小可流转量时记 0）、区域实际库存三者取最小（留的一点余量防止按比例分摊的舍入越过上限），按库存里各属性的比例分摊；低于最小可流转量的那份不取。取到多少回多少，可以比想要的少，也可以是零，零不算失败。
5. 取出的真元进 Framework 默认释放账户，同时按区域登记一笔待放回，和玩家释放共用同一队列，到这个区域的下个窗口整批放回原区域。总账守恒，区域不会被熬干，抢的是速率。

取用记录（原请求、结果、受理时刻）和其他交接事实一起存进 `data/meridian_human.dat` 的 `draw_ids`。装置每秒都取，整份保存不能跟着每秒一次，所以只有取用要存时，tick 末等到距上次保存满 100 tick（20 TPS 时 5 秒）才写盘；这期间任何一次保存（释放、遗忘、世界保存）都会顺带写进去。写过一次后重发同一请求才返回 `persisted=true`，正常磁盘下最多约 5 秒。取舍：崩服最多丢这 5 秒里的取用。取用记录和它改动的区域库存、默认账户、待放回同在这个文件里，一起丢，读回来就像这几次取用没发生过，账不会乱；装置用原 ID 重发时 Human 不认识，就按读回的库存重新取，不会多取。锅的进度在区块里，本来就随原版自动保存回退。其他身体变化照旧跟原版世界保存。取用记录在受理后两个供给窗口（60 秒模拟时间）后的续窗时清理，所以重试必须在这之内；这和释放不同，没有 `forget` 操作。旧存档没有 `draw_ids` 时按空表读入。

以后的浓度或密度门槛接在这个操作上，由 Human 判断后少取或不取，调用方的协议不变。

### 取走（RegionTake）

`RegionDraw` 带 `keep = true` 就是取走：给 Human 之外的持有方（例如类人宿主托管的生物身体）从区域拿元，存在它自己的身体里。和取用只差两点：

1. 取到的元**不进默认账户、不登记放回**。Framework 侧走 `InMemoryBodyStore.takeEnvironmentSource`：校验库存、占共享速率，和取用一样，只是不记进默认账户，正好是外部释放 `creditEnvironmentSource` 的反向。
2. 持有方以后把元交回，用的是普通的 `RegionRelease`，比如生物死亡时整具身体的余额。取走和释放成对。

**守恒口径**：区域 + 默认账户 + 放回队列 + 店外持有，四者之和不变。取走时区域少多少，店外持有就多多少；交回时反过来。

其余照取用：同 ID 同完整内容（包括 `keep`）返回首次结果，同 ID 改了 `keep` 返回 `REQUEST_ID_CONFLICT`；一秒区间、共享速率、可以少取也可以取到零；末地这类没有区域的维度返回空结果；去重记录同存在 `draw_ids` 里。

**取走的去重记录不按时间清理**：持有方可能隔很久才用原 ID 重发（实体所在区块卸载几分钟再加载、崩服后读回旧存档），这时 Human 要是已经忘了这笔，就会按库存再扣一次，区域少了两份、持有方只记一份，元就漏了。所以 `keep = true` 的记录一直留着（和取用记录一样随 `draw_ids` 存盘），直到持有方用 `forget_draw` 删除，照 `forget_release` 的做法：

**持有方要等写盘确认再记账**：取用记录最多晚 5 秒写盘，崩服时 Human 读回来就像这笔取走没发生过。持有方如果在拿到结果当场就把元记进身体，崩服后区域没扣、身体里却有，会多出元来。所以持有方要把取走 ID 存在自己那边，用同一个 ID 重发，直到 `persisted = true` 才把元记进身体。崩服把这笔取走连同扣掉的库存一起丢了的话，Human 读回来不认识这个 ID，会按读回的库存重新取一次，区域只扣这一次，账仍然对得上。

生人（Humanoid）出生时的欠账不在这条规定里：生人的身体出生就带着元，记的是「欠所在区域多少」，不是取来的元；它用取走还账，取到的只用来减欠账，也照这条 `persisted` 之后才减。守恒口径是区域 + 身体 − 欠账不变，见 Humanoid wiki「存档边界与回归」的「出生欠区域」一节。

1. 持有方拿到 `persisted = true` 后把元记进身体，删掉原请求、登记「待遗忘 ID」，三件事一起持久保存；保存之前不发遗忘。
2. 之后只重试 `forget_draw`。Human 删记录、写盘后返回 `persisted = true`；ID 已不存在也返回 true，可以幂等重试。删除没写盘前，同 ID 的 `draw` 返回 `REQUEST_ID_CONFLICT`。
3. 对取用（`keep = false`）的 ID 发 `forget_draw` 返回 `INVALID_REQUEST`，取用记录照旧两个窗口后清理。

去重空间为 O(持有方还没遗忘的取走)，量级是「持有方取走的速率 × 它从记账到这次记账落盘所需的时间」。持有方只有确认记账已经随自己的存档落盘才能遗忘，所以这段时间由持有方的存盘决定，不是 Human 能定的。

骷髅（Undead 骨修）的做法和上限：
- 记账后等世界**完整存盘两次**（每个维度都真写了盘，Fabric `ServerLifecycleEvents.AFTER_SAVE`）再发遗忘；26.2 没有逐区块的实体存盘回调，只能按整次存盘数。销毁时直接遗忘。
- 存盘开着：一条记录最多留两到三个存盘间隔。骷髅每 5 秒至多结一笔，原版自动保存 5 分钟一次，所以每只骷髅最多约 180 条（15 分钟 ÷ 5 秒），通常远少于此（区域稀薄、亮处都不取）。
- 存盘关着（该维度 `noSave`）：永远等不到存盘，记录一直不遗忘；骷髅这时只要还有一条没遗忘就不起新的取走，所以每只实体最多一条未遗忘记录。

## 写盘确认

已核对 Minecraft 26.2 源码：原版存档数据由服务器级 `SavedDataStorage` 管理，普通保存把 `NbtIo.writeCompressed` 原位覆盖排到 IO 线程池异步执行，只有 flush 保存才等待写完，也没有刷盘确认。Human 因此不登记为原版存档数据，`setDirty()` 只设自己的标记；宿主在 Fabric `ServerLifecycleEvents.AFTER_SAVE`（包住 `MinecraftServer.saveAllChunks`）里写同一文件：普通自动保存只截快照交给写盘线程，下一 tick 开始前写完；flush 保存（`/save-all flush`、关服）等写完才返回。自动保存按当前 tick 速率每 300 秒执行（20 TPS 下 6000 tick），正常关服也保存；主世界 `noSave` 时只在强制保存时写入，与原版主世界存档数据的旧行为一致。

世界保存与交接写盘走同一流程，保留原版 `data` 与 `DataVersion` 封装，依次执行：

1. 写同目录 `.dat.tmp` 并关闭压缩流。
2. 对临时文件执行 `FileChannel.force(true)`，必须成功。
3. `ATOMIC_MOVE + REPLACE_EXISTING` 原子替换正式文件，必须成功，不回退为普通覆盖。
4. 支持目录 fsync 的平台同步目录和其上级目录；Windows 不打开目录通道，跳过目录同步，使用文件 force 与 NTFS 原子移动的元数据日志保证。

“写盘”指上述适用于该平台的步骤全部收到操作系统成功返回。支持目录同步的平台上，实际 I/O 错误仍使保存失败。失败保留 dirty 和未确认事实，记录日志，后续请求保持 `persisted=false`，下一 tick 重试；异步错误不会倒填此前已发出的受理响应。写盘线程按提交顺序一份一份写；一份写成后只确认截快照那一刻已有的受理、遗忘和取用，之后的变化等下一份。编码出错是程序错误，和同步写盘时一样从 tick 回调抛出，不转成某个请求的失败回执。替换前失败保留旧文件；替换后同步失败可能已更新正式文件，仍不确认。仅从正式文件恢复，临时文件下次覆盖。

关服保存发生在停止 tick 后，仍提交最终脏状态，不受运行中 tick 限制阻止，并等写盘线程把排着的都写完。批量保存不依赖五分钟自动保存或关服。操作系统、文件系统及硬件须兑现同步与原子替换语义；测试不模拟物理控制器故障。

## 调用方交接与遗忘

1. 持久保存全局唯一 ID 和完整待释放请求，使用原内容重发，直到 `released.persisted=true`。
2. 在自己的同一份文件中删除原请求并登记“待遗忘 ID”，持久提交该快照；失败时不得发送遗忘。
3. 之后只重试 `forget_release`。Human 尚有待入账事实时返回 `forgotten.persisted=false` 并保留原请求。
4. 入账后 Human 删除去重项，在 tick 末把余额与删除一起保存。删除未保存时仍返回 false，成功后或 ID 已不存在时返回 true；遗忘幂等，不保留永久墓碑。
5. 调用方收到 true 后删除待遗忘 ID 并保存。响应丢失或这次本地保存失败，重启只重试遗忘。

遗忘请求表示调用方已永久放弃重发原释放，不能在遗忘后重放旧备份中的 release。受理后至发送端删除落盘前崩溃，原请求仍可重放，Human 去重；发送端删除落盘后崩溃，只恢复待遗忘 ID，Human 仍拥有待入账事实或余额。Human 删除落盘前崩溃会恢复旧去重项并接受遗忘重试；删除落盘后丢响应，重复遗忘成功。每个余额和待入账转换均与去重变化同文件提交，不会产生第二次入账或丢失数量。

七个游戏日不再触发清理；**只保留当前未完成交接的历史**。去重空间为 O(未确认释放 + 等待入账/遗忘的释放)，不随已完成的累计死亡数增长。正常情况下入账等待至多 30 秒，之后再用少量 tick 完成遗忘；故障期间必须保留全部积压，无法给任意输入和无限故障下的固定字节上限。

## 玩家归位与时钟

玩家释放按执行时位置排队，默认账户归位按区域合并；续窗使用 Framework 的
`transferReleasedToSources` 从默认账户整批扣除并转入到期区域。外部区域释放使用
`creditEnvironmentSource`，无区域释放使用 `creditReleasedQi`。余额不足等失败保留队列。
肺摄入回执已归还区域的炼化损耗不重复归位。

跨区域归位先按相态、属性统一划分共享账户，分配候选与预检共用 Framework 严格的
`select`、`combine`、`debit` 与最小可流转量规则，再把同一份明细交给批量归位入口。
小份先转，末笔最大份额承接实际余量；
只在区域合计与共享余额的差落于按 ULP 和项数计算的舍入范围内时耗尽账户。
耗尽时末笔先取「账户 − 已分配」，再逐个 ULP 微调，直到按 Framework 同样的合并顺序复算正好等于账户；
两侧都凑不到时取合并后不超过账户的最大值，ULP 级尘埃留在默认账户，等后续同种释放合并后再扫空。
末笔另不超过「账户 − 其余各笔」的精确值：各区域窗口错开、末笔所在区域单独先到期时，扣掉末笔后的账户仍够其余区域，
大数的舍入不会落进后到期的小额区域而报 `INSUFFICIENT_QI`。
可辨认的未排队余额保留，真正缺账继续报错和保留意图，不借其他属性抵扣。
小于 `MIN_TRANSFER_QI` 的区域明细留在默认账户与队列，待同区域同种释放积累后归位。
只向已到期区域入账，未到期区域继续排队。任一目的地失败时保留同种类到期批次的全部意图，
其他种类及外部交接仍可处理；成功后删除对应种类意图并保存。

旧存档只保存 double 合计，未记录每笔累计误差；超过当前舍入界的差异仍按真实缺账保留并报错。
小于一个舍入界的未排队差额与历史尾差无法从该格式区分，归位按共享账户的权威余额分配。

旧算法按区域合并和按共享账户累加的顺序不同，可能使最后一笔略大于余额而持续
`INSUFFICIENT_QI`。真元仍保存在默认账户，属于归位卡住，未直接丢失；修复后的末笔余量分配
也用于加载旧格式的待归位队列，重载不会重复入账。

计划每 tick 都按全部排队意图重算。失败时日志写明失败原因、失败码、共享账户余额和各区域意图；
同一种类同一组数值只记一次 ERROR，数值变了再记。这条路径只推迟归位，不暂停任何身体，
`HostRejected` 的文案也只给原因和失败码；真正暂停玩家身体时另记「人体宿主结算失败，已暂停该身体」。

时钟为主世界累计 tick 乘 50，`/time set` 不改变它，暂停时停止；epoch 随世界保存，比较时间须同时检查 domain 与 epoch。
身体账本在 tick 末交接时就写盘，世界时间只在自动保存时写；崩服重启后世界时间可能早于存档里身体、区域已结清到的时刻。
玩家登录恢复身体时取两者较大的一个，从身体存档时刻接上，不倒退、不暂停身体。
世界时间追上之前，这具身体的结算时刻都按恢复时刻算，不推进也不重复记寿元；追上以后与主世界累计 tick 一致。
只管玩家身体；别的身体、区域和全局时钟不受影响。

## 整体回归与命令

`DurableStateFileTest` 单元测试覆盖不支持目录同步仍可保存、替换，以及文件 force 失败必须拒绝保存。实际 `persisted` 路径另由真实服务端 GameTest 验证。

| HumanReleasePersistenceGameTest 测试 | 验证 |
|---|---|
| `memoryAcceptanceAndDuplicateDoNotConfirmDisk` | 首次及重复内存受理不确认 |
| `durableReleaseSurvivesRepeatedReloadAndCreditsOnce` | 目标先保存、四轮真实文件重载，余额只增加一次 |
| `failedWriteKeepsOldFileAndDuplicateMustRetryDisk` | 写失败保留旧文件和 dirty，恢复后确认 |
| `failedAtomicReplacementDoesNotConfirmDisk` | 临时写完、正式替换失败仍不确认 |
| `unresolvedReleaseSurvivesSevenDaysAndRejectsConflictingContent` | 超过原七日门槛仍去重，位置与库存冲突拒绝 |
| `batchAndWorldSaveShareOneAttemptPerTick` | 32 笔合并保存，同 tick 普通保存不能再次写盘 |
| `failedBatchOnlyRetriesNextTick` | 失败也限每 tick 一次，下 tick 恢复 |
| `unsupportedDirectorySyncStillConfirmsPersistence` | Windows 能力路径实际保存并返回持久化确认 |
| `forgetWaitsForCreditAndDurableDeletionThenReclaimsHistory` | 入账前保留，删除写失败恢复、丢响应重试及余额守恒 |
| `deviceDrawTakesFromRegionAndReturnsNextWindow` | 取到的量按属性比例扣区域、进默认账户，下个窗口放回原区域，总账不变 |
| `deviceDrawIsCappedBySharedRateAndInventory` | 想取很多只拿到一秒的窗口速率，同一秒再取得零、下一秒恢复；查询报的剩余速率取前等于取到的量、占满后为零；窗尾截短，到期窗口先续再取，非主世界不设来源 |
| `deviceDrawDeduplicatesAcrossReloadAndRejectsConflicts` | 同 ID 重发不再取，重载存档后仍去重并确认写盘，改内容拒绝，两窗后清理 |
| `boundDrawsWaitForTheSaveIntervalWhileReleasesSaveAtOnce` | 绑真实服务端时钟：取用当 tick 和半个间隔时都不写盘，满 100 tick 才写并确认；释放紧跟一次保存后的下一 tick 照样当 tick 写 |

执行命令：

```bash
"./gradlew" --offline --console=plain test build demo :fabric:compileGametestJava
"./gradlew" --offline --console=plain :fabric:runGametest
python3 "scripts/check_docs.py"
git diff --check
```

最终结果与两轮真实强退恢复记录见 Humanoid 的 Persistence 页面；本仓日志位于 `fabric/build/persistence-logs/review-final-*.log`。GameTest 的故障写入异常为主动注入，mock 玩家缺 UI 通道属于现有夹具。未运行 Windows 实机、物理断电、网络文件系统及多人长期性能测试。

接入与构建总览见[依赖、构建与宿主接入](Integration.md)。
