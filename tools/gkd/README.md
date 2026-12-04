# tools/gkd

把 GKD 订阅（json5）精简成须须工具箱内置的开屏规则包。

```powershell
npm install
node prune-gkd-subscription.mjs --input <AIsouler_gkd.json5> --out ../../app/src/main/assets/rules/gkd-splash.json
```

- 只处理「开屏广告」类规则组；
- 详细说明见 `docs/gkd-rules-integration.md`；
- 生成物仅个人自用，不随公开仓库分发。
