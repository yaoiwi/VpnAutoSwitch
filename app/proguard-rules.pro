# Xposed 入口由 assets/xposed_init 按类名反射加载，类名与方法签名都必须保留
-keep class com.vpnautoswitch.module.ModuleEntry { *; }

# 清单里声明的组件由系统按类名实例化，保留类名与无参构造
-keep class com.vpnautoswitch.module.MainActivity { *; }
-keep class com.vpnautoswitch.module.StatusNotifyReceiver { *; }
-keep class com.vpnautoswitch.module.ExternalCommandReceiver { *; }
-keep class com.vpnautoswitch.module.PackageRemovedReceiver { *; }
-keep class com.vpnautoswitch.module.VpnTileService { *; }
-keep class com.vpnautoswitch.module.ConfigProvider { *; }
-keep class com.vpnautoswitch.module.ConfigSyncService { *; }

# 枚举名会写进 Settings / 配置 JSON 做持久化，改名会让升级后读不懂旧数据
-keepclassmembers enum com.vpnautoswitch.module.** { *; }

-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod

# Xposed API 由 LSPosed 在运行时提供，编译期不可见
-dontwarn de.robv.android.xposed.**
-dontwarn de.robv.android.xposed.callbacks.**
