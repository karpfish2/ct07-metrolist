# CT07 fork: the ct07 build type has no Compose UI (MainActivity is a stub in src/ct07, KeyActivity is plain Views).
# Fail the build if a change makes the Compose screens reachable again (dex grows from ~8 MB back to ~23 MB).
# Debug a failure with -whyareyoukeeping on the class R8 names.
-checkdiscard class com.metrolist.android.ui.MetrolistAppKt
-checkdiscard class androidx.compose.foundation.**
-checkdiscard class androidx.compose.animation.**
-checkdiscard class androidx.compose.material3.MaterialThemeKt
-checkdiscard class androidx.navigation3.ui.**
