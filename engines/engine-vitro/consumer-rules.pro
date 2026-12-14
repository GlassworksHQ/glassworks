# Core's VitroSentinel tells Vitro's crashes from the rest by the package in a stack frame's class name
# (dev.glassworks.engine.vitro): a late crash counts only when it's Vitro's. A shrinking app keeps that true.
# - The package name stays, and nothing is repackaged.
-keeppackagenames dev.glassworks.engine.vitro.**
# - Vitro's code stays in Vitro's classes. Without this, R8 inlines Vitro methods into callers elsewhere and merges
#   Vitro's lambdas into other packages' classes (1,444 methods in the Play build, #2287), and a card's timer that throws
#   there would show another class's name. R8 still removes what's unused and renames the rest. The Play bundle check
#   (tools/release/check-play-bundle.sh) fails if any Vitro method lands outside the package again.
-keep,allowshrinking,allowobfuscation class dev.glassworks.engine.vitro.** { *; }

# MarkdownRenderer's in-place updates compare two MdStyle values field by field, finding the fields by reflection
# (MdTreeCompare): a field R8 removed or merged would make two different styles look the same.
-keepclassmembers class dev.glassworks.engine.vitro.cards.MdStyle {
    <fields>;
}
