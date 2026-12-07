# Consolu toolchain environment, sourced by tools/*.sh. Point CONSOLU_TOOLCHAIN at a directory laid out as
#   jdk/<jdk-17>/            (or set JAVA_HOME)
#   android-sdk/             (or set ANDROID_HOME; needs platforms/android-36 and build-tools/36.1.0)
#   kotlinc/bin/kotlinc      (or set KOTLINC; Kotlin 1.9.22, as pinned in tools/ci/setup_toolchain.sh)
#   kotlin-stdlib.jar, annotations.jar   (or set KOTLIN_STDLIB / KOTLIN_ANNOT)
TOOLS="${CONSOLU_TOOLCHAIN:-$HOME/consolu-toolchain}"
if [ -z "${JAVA_HOME:-}" ]; then
  for j in "$TOOLS"/jdk/*/; do [ -x "$j/bin/java" ] && JAVA_HOME="${j%/}" && break; done
fi
export JAVA_HOME="${JAVA_HOME:-$TOOLS/jdk}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_HOME:-$TOOLS/android-sdk}"
PLATFORM="${CONSOLU_ANDROID_PLATFORM:-android-36}"
BT_VER="${CONSOLU_BUILD_TOOLS:-36.1.0}"
BT="$SDK/build-tools/$BT_VER"
ANDROID_JAR="${CONSOLU_ANDROID_JAR:-$SDK/platforms/$PLATFORM/android.jar}"
KOTLINC="${KOTLINC:-$TOOLS/kotlinc/bin/kotlinc}"
KSTDLIB="${KOTLIN_STDLIB:-$TOOLS/kotlin-stdlib.jar}"
ANNOT="${KOTLIN_ANNOT:-$TOOLS/annotations.jar}"
KJ="-J-Xmx${KOTLIN_HEAP:-700m}"
PKG="com.lulabs.consolu"
PKG_PATH="com/lulabs/consolu"
