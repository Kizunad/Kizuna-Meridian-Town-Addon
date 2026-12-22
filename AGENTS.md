# 仓库协作约定

- 本仓负责 Minecraft Java 版 26.2 的江湖城镇：选址、布局、分台整地、建筑模板和登记。玩家看得到的规则写在 `docs/wiki/Home.md`。
- 建筑模板不许手改、不许用脚本改；改建筑回 Archivox，再用 `scripts/import-buildings.py` 重新导入。`worldgen/structure/town.json` 由脚本生成，不手改。
- `layout` 包是纯函数，不碰世界、不碰可变的静态状态，世界生成线程上会调。
- 镇址一经挑定记进存档就不再变；改候选点的算法会影响还没定镇址的世界，改之前先想清楚老存档。
- Meridian 各附属按完整装配运行；不得添加缺少必需附属时的替代路径、降级或可选依赖判断。
- 简体中文沟通、文档与函数内意图注释；公开标识符用英文。文档唯一编辑源为 `docs/wiki/`，README 仅作入口。
- 未获授权不提交、推送或远端建仓。许可为 PolyForm Noncommercial 1.0.0。
- 构建、测试一律走工作区的 `kz`，不直接运行 `./gradlew`：`kz test <本仓的树>`，客户端走查 `kz client <本仓的树> town`。
