# FlaK release rules. Room, Hilt, WorkManager, OkHttp, Coil and Compose ship consumer rules.

# Prism4j grammars are generated at compile time and looked up by name.
-keep class io.noties.prism4j.languages.** { *; }
-keep class dev.flak.ai.ui.GeneratedGrammarLocator { *; }

# JLatexMath reflects on NewCommandMacro / NewEnvironmentMacro via MacroInfo(String, String, float).
-keep class org.scilab.forge.jlatexmath.NewCommandMacro { public <init>(); public java.lang.String executeMacro(org.scilab.forge.jlatexmath.TeXParser, java.lang.String[]); }
-keep class org.scilab.forge.jlatexmath.NewEnvironmentMacro { public <init>(); }

# Markwon / commonmark / LaTeX optional integrations reference classes that may be absent.
-dontwarn org.commonmark.ext.gfm.**
-dontwarn ru.noties.jlatexmath.**
-dontwarn io.noties.markwon.**
-dontwarn org.jetbrains.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Workers created reflectively by WorkManager's default factory.
-keep class * extends androidx.work.ListenableWorker { <init>(android.content.Context, androidx.work.WorkerParameters); }

# Keep line numbers for readable crash stack traces (no obfuscated user data involved).
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
