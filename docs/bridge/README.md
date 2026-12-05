# 跨服务端桥（Cross-Server Bridge）

让 Nukkit / Allay / Forge / Fabric / PMMP 等任意服务端通过轻量桥客户端接入
本插件的 QQ 互通（聊天、进出服事件）。

## 协议

TCP + JSON Lines（每行一个 JSON 对象，UTF-8）。默认端口 `bridge.port`（config.yml）。

```
客户端 → {"type":"hello","token":"<bridge.token>","server":"<名称>"}
服务端 → {"type":"hello-ok"}
客户端 → {"type":"chat","player":"Steve","message":"大家好"}
客户端 → {"type":"join","player":"Steve"}
客户端 → {"type":"quit","player":"Steve"}
客户端 → {"type":"ping"}   服务端 → {"type":"pong"}
令牌错误 → {"type":"error","message":"令牌无效"}（并断开）
```

## 客户端示例

- [Nukkit（Java）](nukkit/BridgeClient.java)
- [Fabric（Java 模组）](fabric/BridgeClient.java)
- [PMMP（PHP）](pocketmine/BridgeClient.php)

## 能力边界（如实说明）

- 桥接模式提供：聊天互通 + 进出服播报。
- 不提供：背包图片、绑定卡、查在线图片等依赖 Bukkit API 的功能（非 Bukkit 端不可用）。
- QQ → 服务端方向的远程指令执行：规划中，尚未实现。
