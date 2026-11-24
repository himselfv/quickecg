#!/bin/sh
# Gradle wrapper script

# Resolve absolute path of this script
PRG="$0"
while [ -h "$PRG" ] ; do
    ls=$(ls -ld "$PRG")
    link=$(expr "$ls" : '.*-> \(.*\)$')
    case "$link" in
        /*) PRG="$link" ;;
        *) PRG=$(dirname "$PRG")/$link ;;
    esac
done
DIR=$(cd -P -- "$(dirname "$PRG")" > /dev/null 2>&1 && pwd)
GRADLE_WRAPPER_JAR="$DIR/gradle/wrapper/gradle-wrapper.jar"

exec java -Xmx64m -Xms64m \
    -Dorg.gradle.appname=gradlew \
    -classpath "$GRADLE_WRAPPER_JAR" \
    org.gradle.wrapper.GradleWrapperMain "$@"
