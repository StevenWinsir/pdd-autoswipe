# 第 6 轮：R8 混淆规则。
# 无障碍服务、前台服务、广播接收器、Activity 经清单引用，R8 自动保留。

# 方案/统计/日志按枚举 name 持久化并用 valueOf 还原；保留枚举成员，防止混淆或优化后与已存数据不一致。
-keepclassmembers enum com.pddhelper.autoswipe.** { *; }

# 调试日志与崩溃堆栈保留行号，便于对照（不含个人信息）。
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
