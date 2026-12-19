# Nothing here is reached by reflection or by name (no Class.forName, no enum valueOf of a
# string, no Parcelable or Serializable; the manifest's activities are kept by AGP's own rules,
# and the Licenses list is read by a hand-written JSON reader), so R8's defaults cover it.
# Three resources are looked up by name (the page arrows' words and the licences' raw file),
# each by a literal name, which the resource shrinker sees and keeps.

# Crash reports stay readable: keep file names and line numbers, and hide the real file name
# behind a fixed one. mapping.txt (app/build/outputs/mapping/release/) turns them back.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
