# Preserve enum names serialized to SharedPreferences via .name / valueOf / entries
-keep enum com.stree.nexo.data.** { *; }
-keep enum com.stree.nexo.panel.** { *; }
-keep enum com.stree.nexo.floating.** { *; }

# Framework hidden/reflection APIs invoked reflectively with graceful fallbacks
-dontwarn android.app.StatusBarManager
