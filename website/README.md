# 北邮人信息软件介绍页

页面基于同学的 [byrnews 页面](https://jing-1218.github.io/byrnews/) 接入现有 Cloudflare Pages 项目 `byr-info`。来源版本记录在 `upstream.json`，编辑入口为 `index.html`。

2026-11-14 已发布到 https://byr-info.pages.dev/，生产部署为 `be0c050f`，预览部署为 `cd79fc4a`。已从正式 `/download` 下载 APK 并校验 SHA-256。页面沿用同学的设计，接入下载与版本信息，并将实时提醒、反馈提交和标签数量的文案按当前应用能力修正。

目前按 `upstream.json` 指定的仓库版本导入。后续同学修改仓库后，需将改动合并到本目录，再构建发布。

## 本地打包

在活动仓库 `D:\Codex_school\source` 执行

```powershell
python website/build.py
```

默认读取已有的 `hosting/byr-info/dist/` 中安装包与 `release.json`，检查大小、哈希和 APK 完整性，输出 `source/dist/website/` 与 `artifacts/byr-info-cloudflare.zip`。

更新安装包时，通过 `--apk` 和 `--release` 传入对应文件。版本信息中的大小、SHA-256、版本号需与新 APK 一致。页面里的版本占位符在构建时填入。

## 发布到现有项目

在 Cloudflare 的 `byr-info` 项目上传 `artifacts/byr-info-cloudflare.zip`，或在此目录使用已有 Wrangler 登录发布

```powershell
npx wrangler pages deploy ../dist/website --project-name byr-info --branch main
```

预览可使用其他分支名。项目实际生产分支以 Cloudflare 项目配置为准。

## 同学后续更新

将更新后的 HTML 合并到这里，下载按钮链接使用 `/download`。保留 `_headers`、`_redirects`、版本占位符以及构建时加入的 `downloads/` 与 `release.json`。

此目录是应用介绍页。`web/` 继续作为校园阅读网页版的工程目录。
