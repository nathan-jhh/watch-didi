# 第三方组件声明

本项目的源代码使用 [MIT 许可证](LICENSE)。构建出的 APK 还包含下列第三方组件，它们各自遵循自己的许可证。分发 APK 时请连同本文件和 `licenses/` 目录一起提供。

## 开源依赖（Maven）

| 组件 | 版本 | 许可证 | 全文 |
|---|---|---|---|
| AndroidX（appcompat、appcompat-resources、core、fragment、activity、lifecycle、savedstate、legacy-support、constraintlayout、media 等） | 见 `app/build.gradle` 及其传递依赖 | Apache-2.0 | [licenses/Apache-2.0.txt](licenses/Apache-2.0.txt) |
| Kotlin 标准库 `org.jetbrains.kotlin:kotlin-stdlib`、`kotlin-stdlib-common` | 1.4.0 | Apache-2.0 | 同上 |
| JetBrains Annotations `org.jetbrains:annotations` | 13.0 | Apache-2.0 | 同上 |
| Okio `com.squareup.okio:okio` | 2.8.0（另有 1.2.0 传递依赖） | Apache-2.0 | 同上 |
| Wire Runtime `com.squareup.wire:wire-runtime` | 1.6.1 | Apache-2.0 | 同上 |
| EventBus `org.greenrobot:eventbus` | 3.1.1 | Apache-2.0 | 同上 |
| Glide `com.github.bumptech.glide:glide`、`annotations`、`disklrucache`、`gifdecoder` | 4.11.0 | BSD-2-Clause（主体）、Apache-2.0（disklrucache）、MIT（gifdecoder） | [licenses/Glide-4.11.0.txt](licenses/Glide-4.11.0.txt) |

Copyright 2014 Google, Inc.（Glide）；Copyright 2012 Jake Wharton、Copyright 2011 The Android Open Source Project（DiskLruCache）；Copyright (c) 2013 Xcellent Creations, Inc.（GifDecoder）；Copyright Square, Inc.（Okio、Wire）；Copyright Markus Junginger, greenrobot（EventBus）；Copyright JetBrains s.r.o.（Kotlin）；Copyright The Android Open Source Project（AndroidX）。

## 滴图 Android 地图 SDK（闭源）

- 组件：`android-mapsdk-v1.0.477.aar`，北京小桔科技有限公司（滴滴）提供。
- 获取方式：构建时由 `settings.gradle` 从滴滴官方地址下载，**不包含在本仓库中**，以 SHA-256 校验完整性。
- 使用条件：使用者须自行在 [滴滴地图开放平台](https://lbs.xiaojukeji.com/) 申请地图 Key，并遵守其平台规则与 [滴滴地图隐私政策](https://lbs.xiaojukeji.com/docs/privacy/compliance-instructions.html)。

该 SDK 的原生库内嵌了下列开源组件（据对二进制文件的检查，版本以 SDK 实际内容为准）：

| 组件 | 许可证 | 全文 |
|---|---|---|
| OpenSSL 1.1.x | OpenSSL License 与 SSLeay License 双许可 | [licenses/OpenSSL-1.1.1.txt](licenses/OpenSSL-1.1.1.txt) |
| Protocol Buffers | BSD-3-Clause | [licenses/Protobuf-BSD-3-Clause.txt](licenses/Protobuf-BSD-3-Clause.txt) |
| libpng 1.6.10 | libpng License | [licenses/libpng.txt](licenses/libpng.txt) |
| SQLite | 公有领域（Public Domain） | 无需许可证 |
| LLVM libc++（`libc++_shared.so`） | Apache-2.0 WITH LLVM-exception | [licenses/LLVM-libcxx.txt](licenses/LLVM-libcxx.txt) |
| Okio、Wire（重新打包为 `com.dmap.okio`、`com.dmap.wire`） | Apache-2.0 | [licenses/Apache-2.0.txt](licenses/Apache-2.0.txt) |

This product includes software developed by the OpenSSL Project for use in the OpenSSL Toolkit (http://www.openssl.org/).
This product includes cryptographic software written by Eric Young (eay@cryptsoft.com).
This product includes software written by Tim Hudson (tjh@cryptsoft.com).

## 滴滴出行 MCP 服务

应用通过网络调用 [滴滴出行 MCP 开放服务](https://mcp.didichuxing.com/)，不包含其代码。使用者须用自己的滴滴账号申请 MCP Key，并遵守滴滴的用户协议与 MCP 使用规则（例如下单前必须由用户明确确认）。

## 商标

「滴滴」「滴滴出行」「滴图」是北京小桔科技有限公司或其关联公司的商标。本项目是非官方的第三方项目，与滴滴无隶属、授权或背书关系；名称中使用「滴滴」仅为说明本应用对接的服务。
