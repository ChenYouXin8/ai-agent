@echo off
setlocal

rem Use the script directory as project root to avoid hard-coded absolute paths.
cd /d "%~dp0"

if "%JAVA_HOME%"=="" (
  echo [ERROR] JAVA_HOME is not set.
  echo         Please install JDK 17+ and point JAVA_HOME to the JDK directory, e.g.:
  echo         set JAVA_HOME=C:\Program Files\Java\jdk-17
  pause
  exit /b 1
)

if not exist "%JAVA_HOME%\bin\java.exe" (
  echo [ERROR] JAVA_HOME is invalid: %JAVA_HOME%
  echo         bin\java.exe was not found. Make sure JAVA_HOME points to a JDK installation.
  pause
  exit /b 1
)

if not exist "%~dp0mvnw.cmd" (
  echo [ERROR] mvnw.cmd was not found. Make sure this script is in the project root.
  pause
  exit /b 1
)

call "%~dp0mvnw.cmd" spring-boot:run "-Dspring-boot.run.arguments=--spring.profiles.active=local"
