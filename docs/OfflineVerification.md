# 本地文稿与离线验收

## 文件怎么用

在书库点「导入」，用系统文件选择器选择**本机**文件。预览书名、卷章数和开头文字后，点「加入书库」生成新作品。同名也不覆盖；取消预览不写入。导出在书籍「详情」或「设置 → 作品备份与恢复」。应用只申请所选文件的临时访问，不申请整个存储空间的权限。

- **作品备份（.wbook）**：保存一本书的书名、作者、简介、卷章顺序和标题、正文、提纲、完稿标记、待采纳草稿。恢复为新书，不复制数据库 ID。**不包含**历史版本、AI 创作副本、角色、对话、模型、阅读位置和设置。不要把作品备份当成完整的应用备份。
- **正文 TXT**：UTF-8，含书名、作者、卷章标题和正文，不含简介、提纲、草稿。适合阅读与分享，不保证导回后重现原结构。
- **外部 TXT / Markdown**：默认 UTF-8，也支持带 BOM 的 UTF-16。无法按 UTF-8 解码时可选择 GB18030 重读。按「第一卷」「第十章」「第1回」等连续编号标题分段（编号处不加空格）；Markdown 支持 `# 书名`、`## 卷名`、`### 章名`，识别中文章号时优先按章号。普通长文按段落、句号或字符边界切分，单章不超过 25 万 UTF-16 单元。未明确分章的引子单列，不作为书名丢弃。
- 文件均**没有加密**。请选可信的本机目录，避免自动同步目录。备份带 SHA-256，能识别损坏，不能证明来源可信。导出失败时不要使用残缺文件。卸载会失去应用私有数据；先在另一套测试安装中验证需要的作品备份，再决定是否卸载。

### 格式与边界

`.wbook` v1 是按顺序读取的单文件，不解压、不按内部路径创建文件。头为 ASCII `WRTBOOK\n`，接大端 32 位版本号 1。文本为大端 32 位字节数 + 严格 UTF-8 内容。按顺序为书名、作者、简介、卷数；每卷依次为卷名、章节数；每章依次为章名、正文、提纲、1 字节完稿标记（0 或 1）、草稿数及草稿文本。所有计数为大端 32 位非负整数。最后是前面全部字节的 32 字节 SHA-256，禁止额外尾部数据。

文件选择器报告大小时上限 32 MiB。即使无大小信息，仍限制文本总量 800 万 UTF-16 单元、1,000 卷、10,000 章、20,000 条草稿；书名、卷章名、作者各 256，简介和单章提纲各 20,000，单章正文和单条草稿各 250,000。解析并校验完成后才进入写事务。大部头请按卷分册备份。

## 从 OurWorldAndroid 转移旧作

两个应用是不同的 Android 沙盒。本项目不会读取旧应用私有文件，也不需要 root。旧版创作模块没有面向用户的整库导出入口。通常可先将要保留的正文复制为 UTF-8 TXT/Markdown 再导入。

只有在**已经持有自己可信且完整的 v15 创作数据库离线副本**时，才使用下面的可选兼容工具。它不连接手机、不查找文件、不修改旧应用或源库；不使用云端或第三方 Python 包。不要拿数据库原件或还在写入的文件运行。源库必须是已正常关闭、没有待合并 WAL 或事务日志的完整副本，不能单独复制热库主文件。

```powershell
# 在新项目根目录，Python 3.10+
python tools/convert_ourworld.py "样例/ai-creative.db" --list
python tools/convert_ourworld.py "样例/ai-creative.db" --copy 1 --out "旧作.wbook"
```

先核对副本名，再按序号转换一本。目标必须是不存在的新文件。工具按旧目录顺序取已完成的助手正文，跳过空章和未完成消息；不复制用户输入、角色、状态、提示词、摘要或 API 配置。本工具不是完整状态迁移。将输出文件放到本机后，在书库中导入并核对正文，保留原库。

## 可重复的验收

只在无真实数据的隔离模拟器和合成样本上操作。以下是可执行步骤，不是已执行结果。构建依赖和可选本地模型需提前准备；默认离线模式不依赖服务器，API 模式由用户显式启用。下列 UI 测试不涉及模型推理。

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.example.write.transfer.OfflineTransferTest"
python -m unittest discover -s tools -v
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
```

在已安装应用和测试 APK 的隔离模拟器上开启飞行模式，关闭 Wi-Fi，确认仅连接测试模拟器。以下命令第一段从真实 MainActivity 新建书、卷、章，写入并进入阅读器；第二段**在强制停止后**重新进书库检索、核对正文，再做归档双向还原并删除本次创建的合成书。测试还校验 API 未启用、合并清单含 INTERNET 但无 ACCESS_NETWORK_STATE、禁用明文流量和系统备份。`ApiChatTest` 仅使用内存假连接，覆盖流式回复、JSON、协议异常、取消与离线路由。`AiSettingsTest` 在空白隔离设备使用合成密钥验证加密、切回离线、换地址和清除，不连接真实服务。每次使用新的 UUID。

```powershell
$run = [guid]::NewGuid().ToString()
$runner = "com.example.write.test/androidx.test.runner.AndroidJUnitRunner"
adb shell am instrument -w -e class com.example.write.OfflineFlowTest -e offlineStage create -e offlineRun $run $runner
# 仅在看到 OK (1 test) 后继续
adb shell am force-stop com.example.write
adb shell am instrument -w -e class com.example.write.OfflineFlowTest -e offlineStage reopen -e offlineRun $run $runner
```

不传 offlineStage 的普通测试会关闭并重开 Activity，**不等同于进程级重启**。

另需手工核对文件选择器：准备两卷三章的 UTF-8 文稿，取消一次预览，确认没有新增；再导入、另存 .wbook、重新导入，核对同名作品独立；对复制出的损坏备份尝试导入，确认书库未变。最后把带提纲与待采纳草稿的作品导出为 TXT，确认文件中没有这些私有字段。真实设备上本地模型的导入和生成需单独验收。
