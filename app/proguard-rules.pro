# MiniIME R8 Full-Mode Shrinking & Obfuscation Rules (Tier A Anti-Reverse-Engineering)

-optimizationpasses 5
-allowaccessmodification
-overloadaggressively
-repackageclasses 'a'
-renamesourcefileattribute SourceFile
-keepattributes EnclosingMethod,InnerClasses

# Keep AndroidManifest entrypoints (IME service + Activities)
-keep public class com.minime.ime.ImeService
-keep public class com.minime.ime.SetupActivity
-keep public class com.minime.ime.BackgroundActivity
-keep public class com.minime.ime.VaultActivity
-keep public class com.minime.ime.QuickReplyActivity
-keep public class com.minime.ime.DictManagerActivity

# Keep JNI class name & native method signatures for dynamic RegisterNatives in JNI_OnLoad;
# all other methods/fields inside NeuralReranker are still freely shrunk & obfuscated.
-keep class com.minime.ime.NeuralReranker {
    private static native long nativeCreate(byte[], int, int, int, int, int, int, int, int[]);
    private static native void nativeDestroy(long);
    private static native boolean nativeHasNeon();
    private static native double[] nativeScoreBatch(long, int[], int[], int[], long);
    private static native boolean nativeVerifyApp(java.lang.Object);
    private static native long nativeMencOpen(java.lang.Object, byte[], java.lang.String);
    private static native int nativeMencDecryptChunk(long, int, byte[], int, byte[], boolean);
    private static native void nativeMencClose(long);
}

# Strip verbose debug/info logs in release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
