@echo off
rem 中文目录绕行：cmd 用相对路径调 wrapper，java 只吃 ASCII 参数。
setlocal
set "JAVA_HOME=C:\Users\baby4\Downloads\jdks\jdk-17.0.21.1+2"
set "JAVA_TOOL_OPTIONS=-Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8"
cd /d "%~dp0"
"%JAVA_HOME%\bin\java.exe" -classpath "gradle\wrapper\gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain --project-dir . %*
endlocal
