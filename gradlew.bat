@echo off
setlocal enabledelayedexpansion

set DIR=%~dp0
set GRADLE_WRAPPER_JAR=%DIR%gradle\wrapper\gradle-wrapper.jar

java -Xmx64m -Xms64m ^
    -Dorg.gradle.appname=gradlew ^
    -classpath "%GRADLE_WRAPPER_JAR%" ^
    org.gradle.wrapper.GradleWrapperMain %*
