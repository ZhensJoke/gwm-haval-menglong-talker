# 2024款哈弗猛龙喊话器、锁车音修改、含多个事件触发音频修改功能

这是一套重新编写的车机喊话程序，带完整源码。
目前测试的车型是2024款的哈弗猛龙，代号B26，实测一切功能正常。内置telnet连接模块，其他车型可自行测试。
底层沿用原来的车外播出方式：车机录音 → 本机 HTTP 提供 WAV → Telnet 登录车内音频模块 → `ftp -o` 拉取 → `wave -a0:4` 从车外喇叭播出。

当前版本：**3.14.1**
包名：`com.zhensjoke.talker`  
界面按横屏车机做了加大按钮和字号。

## 已实现

- 按住说话，松手后从车外喇叭播出
- 首页常用声音，可设置播放次数和音量
- 悬浮球喊话，可调整样式和大小
- 音效库分为原车音效、软件自带、用户导入，可车内或车外试听
- 支持导入 WAV / MP3，也可通过局域网从手机上传音效或音乐
- 可导入歌曲，车内试听或从车外喇叭播放，支持暂停、续播和拖动进度
- 可修改锁车音，以及档位、车门、转向等事件音效
- 开机自启，方向盘语音键长按喊话

## 先留空、等你提供列表后再改

- 在线下载：界面保留入口，但不会访问任何云端地址
- 自带音效清单：`app/src/main/assets/sounds/catalog.json`

清单建议格式：

```json
{
  "version": "1",
  "sounds": [
    {
      "id": "horn_short",
      "name": "短促喇叭",
      "group": "短促音效",
      "url": "https://example.com/horn_short.wav"
    }
  ]
}
```

## 目录

```
喊话器源码/
  README.md
  build.ps1
  app/src/main/AndroidManifest.xml
  app/src/main/java/com/zhensjoke/talker/
  app/src/main/res/
  app/src/main/assets/sounds/catalog.json
```

## 编译

需要：

- JDK 17
- Android SDK：`platforms;android-28`、`build-tools;28.0.3`

Windows 在源码目录执行：

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

默认编译脚本使用：

- `C:\jdk17\out\jdk-17.0.13+11`
- `C:\android-sdk`

如果你的环境不同，改 `build.ps1` 顶部路径即可。生成的安装包是 `talker-3.14.1.apk`。

Linux 或 GitHub Actions 使用：

```bash
export ANDROID_HOME=/path/to/android-sdk
bash build.sh
```

仓库推送后会自动编译。`main` 分支编译成功后，安装包会发布到 Releases，同时保留在该次 Actions 运行的 `talker-apk` 附件里。自动编译使用临时签名，只用于确认源码能编过；车机日常安装仍用本地签名包。

## 安装

这是新包名 `com.zhensjoke.talker`，和旧版可以并存。若车机只留一套，先卸载旧版再装新包。

首次打开请允许录音和存储。随后会询问是否使用悬浮窗喊话；选择需要时再申请悬浮窗权限。

默认 QNX 地址：`193.18.1.200:23`。登录用户是 `root`。若空密码和 `root` 都进不去，到设置里填写这台车的密码。

## 使用注意

- 基于 24 款哈弗猛龙 / B26 车内网开发，其他车型需要自测。
- 车外播放依赖车机和音频模块在同一内部网段。
- 事件音效要先有可用的 WAV（本地导入即可）。
