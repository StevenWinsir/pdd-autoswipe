# 第 6 轮：R8 混淆规则。
# 无障碍服务、前台服务、广播接收器、Activity 经清单引用，R8 自动保留。

# 方案/统计/日志按枚举 name 持久化并用 valueOf 还原；保留枚举成员，防止混淆或优化后与已存数据不一致。
-keepclassmembers enum com.pddhelper.autoswipe.** { *; }

# 调试日志与崩溃堆栈保留行号，便于对照（不含个人信息）。
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# 第 13 轮：ML Kit 离线 OCR。
# R8（AGP 9 默认 full mode）混淆/优化后，文字识别器在初始化时 NPE（组件注册表靠清单 meta-data + 反射实例化，
# 原生库 visionkit 通过 JNI 按名字读写 Java 字段/方法），本机自检"离线 OCR"一项失败；debug 版正常。
# 保留 ML Kit 与 visionkit 的类和成员，不改名、不优化掉。
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.libraries.vision.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_** { *; }
-keep class com.google.android.gms.dynamite.descriptors.** { *; }
-keep class com.google.firebase.components.** { *; }
