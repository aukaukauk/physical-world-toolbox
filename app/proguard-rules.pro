# release 和 profile 包的 R8 规则。
#
# 用到的库（Compose、Navigation、Lifecycle、CameraX、协程、profileinstaller）都自带 consumer 规则，这里不用重复。
# 本应用自己的代码没有反射：
# - ViewModel 都由 appViewModel { ... } 的 initializer 直接构造（viewModelFactory），不走反射建实例；
# - 枚举按名字存取（SavedStateHandle 里存 name、路由参数里放 name、Category.entries.firstOrNull { it.name == arg }），
#   R8 不改枚举常量的 name() 字符串，values() / valueOf() 由 proguard-android-optimize.txt 保留；
# - 相机只用 CameraX 和 Camera2 的公开接口（Camera2Interop 读写 CaptureRequest.Key），不靠类名或反射；
# - 资源都按 R.xxx 引用，没有 getIdentifier，资源压缩（isShrinkResources）不会删掉用到的字体和文字。
# 以后加了反射、序列化或 JNI，在这里补 keep 规则。

# 崩溃堆栈保留行号，文件名统一写成 SourceFile；用 build/outputs/mapping/<变体>/mapping.txt 还原类名和方法名
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Kotlin 在每个公开函数开头检查参数是不是 null，只有 Java 代码传错时才有用。正式包去掉，代码更小也更快
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNullParameter(...);
    public static void checkParameterIsNotNull(...);
    public static void checkNotNullExpressionValue(...);
    public static void checkExpressionValueIsNotNull(...);
}
