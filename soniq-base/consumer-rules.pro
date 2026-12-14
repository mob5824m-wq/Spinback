# Consumer rules shipped with :soniq-base.
#
# Keep manifest-referenced components, host-app base classes, and readable stack
# traces in minified release builds. Apps that minify can add their own
# provider-specific rules on top.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

-keep public class com.soniq.base.SoniqApp { *; }
-keep public class * extends com.soniq.base.SoniqApp { *; }
-keep public class com.soniq.base.ui.MusicActivity { *; }
-keep public class * extends com.soniq.base.ui.MusicActivity { *; }
-keep public class com.soniq.base.playback.PlaybackService { *; }
-keep public class com.soniq.base.playback.MediaButtonReceiver { *; }
-keep public class com.soniq.base.playback.SoniqWidgetProvider { *; }
-keep public class * extends com.soniq.base.playback.SoniqWidgetProvider { *; }
-keep public class com.soniq.base.playback.SoniqMediaBrowserService { *; }
-keep public class * extends com.soniq.base.playback.SoniqMediaBrowserService { *; }
-keep public class com.soniq.base.data.SoniqUpdateProvider { *; }
