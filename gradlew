#!/bin/sh
#
# Gradle wrapper launcher for Mudif (Gradle 8.7).
#
# NOTE: hand-assembled because `gradle wrapper` cannot run in the
# rescue VM (the Gradle daemon's localhost socket is blocked
# there: "Could not receive a message from the daemon").
# gradle/wrapper/gradle-wrapper.jar is the OFFICIAL wrapper jar
# extracted unchanged from the Gradle 8.7 distribution
# (lib/plugins/gradle-wrapper-8.7.jar -> gradle-wrapper.jar), and
# gradle-wrapper.properties is the standard 8.7-bin configuration.
# This script does exactly what the generated one does at its
# core: locate a JDK, then run GradleWrapperMain from the jar.
# Running `gradle wrapper --gradle-version 8.7` on a normal
# machine regenerates the stock scripts over these files.

set -e

# Resolve the directory this script lives in (project root),
# following symlinks.
APP_HOME=$(dirname "$0")
while [ -h "$APP_HOME" ]; do
    APP_HOME=$(readlink "$APP_HOME")
done
APP_HOME=$(cd "$APP_HOME" && pwd -P)

# Locate java: JAVA_HOME first, then PATH.
if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    JAVACMD="$JAVA_HOME/bin/java"
elif command -v java >/dev/null 2>&1; then
    JAVACMD=$(command -v java)
else
    echo "ERROR: JAVA_HOME is not set and no 'java' command was found in your PATH." >&2
    echo "Please set the JAVA_HOME variable in your environment to match the" >&2
    echo "location of your Java installation." >&2
    exit 1
fi

# Default JVM options for the wrapper client; GRADLE_OPTS and
# JAVA_OPTS from the environment are honoured after these.
DEFAULT_JVM_OPTS="-Xmx64m -Xms64m"

# shellcheck disable=SC2086
exec "$JAVACMD" $DEFAULT_JVM_OPTS $JAVA_OPTS $GRADLE_OPTS \
    -Dorg.gradle.appname=gradlew \
    -classpath "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" \
    org.gradle.wrapper.GradleWrapperMain "$@"
