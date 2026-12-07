# Lane ui R8 rules (picked up by tools/build_apk.sh when present).
# Lane bindings are looked up by name in ui/port/Backend.kt (so ui compiles before the other lanes publish).
# Only bindings that exist are kept. Lane ui-wire (Nov 11 2026) removed the 4 dead core.{net,ssh,cf,keys}.UiBinding
# rules: no such classes in the tree, and core/** is pure Kotlin/JVM (no android.*), so they can't take a Context.
-keep class com.lulabs.consolu.term.UiBinding { public static ** INSTANCE; public void bind(android.content.Context); }
-keep class com.lulabs.consolu.ui.port.CoreBinding { public static ** INSTANCE; public void bind(android.content.Context); }
# WebView JS bridge: none (the Cloudflare sign-in fallback reads cookies through CookieManager only).
