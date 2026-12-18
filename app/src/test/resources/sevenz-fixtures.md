# 7z 加密夹具

- `sevenz-encrypted-header.7z` — 7z **加密文件名（头部加密）**模式，密码 `PjmHeaderSecret`。
  整个头部都被加密：没有密码时连条目表都读不出来。
- `sevenz-encrypted-content.7z` — 7z **只加密内容**模式，密码 `PjmContentSecret`。
  条目表可读，内容需要密码。

生成方式：`7z a -mhe=on -pPjmHeaderSecret` / `7z a -pPjmContentSecret`。
内容为一行 `encrypted-header-7z-payload`。
