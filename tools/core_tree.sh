# Consolu - lane app-core: the ONE definition of "the tree" a compiled classes.jar belongs to. Sourced library (no
# `set` here), used by tools/build_apk.sh (local) and the remote compile step (a build host) so both hash the same thing.
#   source tools/env.sh; source tools/core_tree.sh
#   core_runtime_jars <root>       runtime jars (dexed + shrunk into the APK): libs/*.jar, build-term/termux.jar
#   core_compile_only_jars <root>  compile-only jars (kotlinc classpath, R8 --classpath): libs/compile-only/*.jar
#   core_tree_hash <root> <R.java> sha256 over (every app/src/main/java/**/*.kt|*.java sha256 line, C-sorted) +
#                                  R.java + every runtime/compile-only jar (path + sha256)
core_runtime_jars() {
  local root="$1" f
  for f in "$root"/libs/*.jar; do [ -f "$f" ] && echo "$f"; done | LC_ALL=C sort
  [ -f "$root/build-term/termux.jar" ] && echo "$root/build-term/termux.jar"
  return 0
}
core_compile_only_jars() {
  local root="$1" f
  for f in "$root"/libs/compile-only/*.jar; do [ -f "$f" ] && echo "$f"; done | LC_ALL=C sort
  return 0
}
core_tree_hash() {
  local root="$1" rj="$2" f
  local -a srcs jars
  mapfile -t srcs < <(cd "$root" && find app/src/main/java \( -name '*.kt' -o -name '*.java' \) | LC_ALL=C sort)
  mapfile -t jars < <( { core_runtime_jars "$root"; core_compile_only_jars "$root"; } | sed "s#^$root/##")
  ( cd "$root" && for f in "${srcs[@]}"; do sha256sum "$f"; done
    for f in "${jars[@]}"; do sha256sum "$f"; done
    sha256sum < "$rj" ) | sha256sum | cut -c1-64
}
