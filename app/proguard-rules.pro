# FFmpeg's native code looks these up by name.
-keep class io.github.anilbeesetti.nextlib.media3ext.** { *; }
-keep class androidx.media3.decoder.** { *; }
# Readable crash reports.
-keepattributes SourceFile,LineNumberTable
-keepnames class com.streambox.player.**
# Saved to disk as JSON by field name, so these names must survive shrinking.
-keep class com.streambox.player.Profile { *; }
-keep class com.streambox.player.Account { *; }
-keep class com.streambox.player.Progress { *; }
-keep class com.streambox.player.Item { *; }
-keep class com.streambox.player.Kind { *; }
-keep class com.streambox.player.Server { *; }
-keep class com.streambox.player.PanelInfo { *; }
-keep class com.streambox.player.Update { *; }
-keep class com.streambox.player.Addon { *; }
-keep class com.streambox.player.Watching { *; }
-keep class com.streambox.player.Title { *; }
-keep class com.streambox.player.Video { *; }
-keep class com.streambox.player.Link { *; }
-keep class com.streambox.player.Settings { *; }
-keep class com.streambox.player.Buffer { *; }
-keep class com.streambox.player.Picture { *; }
-keep class com.streambox.player.RowSize { *; }
-keep class com.streambox.player.PosterSize { *; }
-keep class com.streambox.player.LastChannel { *; }
-keep class com.streambox.player.Reminder { *; }
-keep class com.streambox.player.Viewed { *; }
-keep class com.streambox.player.Arrangement { *; }
