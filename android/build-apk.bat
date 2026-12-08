@echo off
chcp 65001 >nul
cd /d "%~dp0"

set "JAVA_HOME=E:\jdk21\jdk-21.0.13.1+2"
set "ANDROID_HOME=E:\android-sdk"
set "ANDROID_SDK_ROOT=E:\android-sdk"

set "GRADLE=%USERPROFILE%\.gradle\wrapper\dists\gradle-9.8.1-bin\a2l6ltp3k1vth6lwipzm5p2jp\gradle-9.8.1\bin\gradle.bat"

if not exist "%GRADLE%" (
  echo 找不到 Gradle，请检查路径：%GRADLE%
  pause
  exit /b 1
)

echo 正在构建 APK...
call "%GRADLE%" assembleRelease
if errorlevel 1 (
  echo 构建失败
  pause
  exit /b 1
)

echo.
echo 构建完成：
echo   %~dp0app\build\outputs\apk\release\app-release.apk
pause
