# Core's VitroSentinel tells Vitro's crashes from the rest by the package in a stack frame's class name
# (dev.glassworks.engine.vitro), so a shrinking app keeps the package name. Don't repackage classes either.
-keeppackagenames dev.glassworks.engine.vitro.**

# MarkdownRenderer's in-place updates compare two MdStyle values field by field, finding the fields by reflection
# (MdTreeCompare): a field R8 removed or merged would make two different styles look the same.
-keepclassmembers class dev.glassworks.engine.vitro.cards.MdStyle {
    <fields>;
}
