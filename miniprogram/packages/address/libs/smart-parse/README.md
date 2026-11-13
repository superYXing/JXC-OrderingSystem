# smart-parse vendor（M3 智能粘贴）

来源：https://github.com/wzc570738205/smartParsePro（address-smart-parse V4 SDK）

| 项 | 值 |
| --- | --- |
| 锁定版本 | **4.0.3**（上游 commit `13e66da`，tag/版本以 `packages/sdk/package.json` 为准，不使用 latest 浮动引用） |
| 许可 | ISC（见本目录 `LICENSE` 副本，与该 tag 一致） |
| 引入文件 | `index.js`（入口，自上游 `index.cjs` 改名以被小程序打包器识别）、`engine.js`（同上，自 `engine.cjs` 改名）、`data/divisions.json`（行政区划数据）、`LICENSE` |
| 小程序兼容 | 纯 CommonJS、无 DOM/BOM、无 wx API、无网络请求；`require('./data/divisions.json')` 相对引用。注意：`.cjs` 扩展名不被开发者工具打包器计入依赖（ignoreDevUnusedFiles 会剔除），必须用 `.js` |
| 体积 | 约 1.93 MB（divisions.json 1.88 MB 为主）→ 因此本页放在 `packages/address` 分包，主包不受影响 |
| 离线 | 全部本地解析，粘贴原文不上传、不写日志 |

更新步骤：换版本时替换本目录文件、更新上方版本号与 commit，并复跑 `miniprogram/tests/address-parse.test.cjs` 冒烟（≥10 条合成样本）。
