# runtime-assets 运行时资产

精简版（lean）插件 jar 首次运行时从本目录下载的字体/贴图/背景资产。
完整版 jar 已内置这些文件，无需下载。

## 下载源优先级（启动时自动测速选最快）
1. GitHub raw 直连
2. https://gh-proxy.org/ (前缀)
3. https://v4.gh-proxy.org/ (前缀)
4. https://gh-proxy.com/ (前缀)
5. https://ghfast.top/ (前缀)
6. cdn.jsdelivr.net/gh (raw 镜像)

## 结构
spigot/fonts/     中日韩等内置字体（运行时下载后启用）
spigot/online/    在线面板背景与 HuHo 娘立绘
spigot/inventory/ 物品/盔甲贴图（背包与玩家信息卡片渲染）
