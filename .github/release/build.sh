#!/bin/sh
# Builds io.messag:messagio-android-core (JVM jar) and io.messag:messagio-android (AAR) in the
# Maven repository layout. Needs JDK 21 and an Android SDK (ANDROID_HOME; GitHub's Ubuntu runners
# have one). The javadoc jars Maven Central requires carry the README.
#   sh .github/release/build.sh <version> <layout dir>
set -eu
version=$1
layout=$2
core="$layout/io/messag/messagio-android-core/$version"
aar="$layout/io/messag/messagio-android/$version"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT HUP INT TERM
mkdir -p "$core" "$aar" "$work/javadoc"
sh gradlew --no-daemon --console=plain -PwithAndroid=true :core:jar :core:kotlinSourcesJar :android:assembleRelease
cp "core/build/libs/core-$version.jar" "$core/messagio-android-core-$version.jar"
cp "core/build/libs/core-$version-sources.jar" "$core/messagio-android-core-$version-sources.jar"
cp android/build/outputs/aar/android-release.aar "$aar/messagio-android-$version.aar"
jar --create --file "$aar/messagio-android-$version-sources.jar" --date=2000-01-01T00:00:00Z -C android/src/main .
cp README.md "$work/javadoc/README.md"
jar --create --file "$core/messagio-android-core-$version-javadoc.jar" --date=2000-01-01T00:00:00Z -C "$work/javadoc" .
cp "$core/messagio-android-core-$version-javadoc.jar" "$aar/messagio-android-$version-javadoc.jar"
sed "s/@VERSION@/$version/g" .github/release/messagio-android-core.pom > "$core/messagio-android-core-$version.pom"
sed "s/@VERSION@/$version/g" .github/release/messagio-android.pom > "$aar/messagio-android-$version.pom"
ls -1 "$core" "$aar"
