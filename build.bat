@echo off
setlocal
cd /d "%~dp0" || exit /b 1
if not exist build\classes mkdir build\classes
del /s /q build\classes\*.class >NUL 2>&1
if exist build\sources.list del build\sources.list
for /r src %%f in (*.java) do call :add "%%f"
javac --release 17 -encoding UTF-8 -d build\classes @build\sources.list
if errorlevel 1 exit /b 1
jar --create --file tetris2026.jar --main-class Main -C build\classes .
if errorlevel 1 exit /b 1
echo Built tetris2026.jar
exit /b 0

:add
rem javac reads this list as UTF-8 and treats "\" inside quotes as an escape,
rem so write each path quoted, relative to this folder and with "/".
set "file=%~1"
call set "file=%%file:%CD%\=%%"
set "file=%file:\=/%"
>>build\sources.list echo "%file%"
exit /b 0
