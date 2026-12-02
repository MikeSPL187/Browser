# WebView callbacks are framework subclasses and require no custom keep rules.

-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

