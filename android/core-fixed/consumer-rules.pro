# MuPDF's native code finds its Java classes, fields and methods by name.
-keep class com.artifex.mupdf.fitz.** { *; }

# The DjVu bridge is found by its JNI names.
-keep class app.inkmode.fixed.DjvuNative { native <methods>; }
