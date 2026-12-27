@echo off
rem The SDLC tools. The program is one file outside this repository, known by its checksum.
setlocal
set "SUM=@SUM@"
set "URL=@URL@"
if defined SDLC_HOME (set "HOME_DIR=%SDLC_HOME%") else (set "HOME_DIR=%USERPROFILE%\.cache\sdlc")
set "JAR=%HOME_DIR%\%SUM%.jar"
if exist "%JAR%" goto run
if not defined URL goto missing
if not exist "%HOME_DIR%" mkdir "%HOME_DIR%"
set "TO=%JAR:'=''%"
powershell -NoProfile -Command "$p='%TO%.part'; Invoke-WebRequest -UseBasicParsing '%URL%' -OutFile $p; if ((Get-FileHash $p -Algorithm SHA256).Hash -ne '%SUM%') { Remove-Item $p; exit 1 }; Move-Item $p '%TO%'"
if exist "%JAR%" goto run
:missing
echo sdlc: its program is not on this computer. Get sdlc.jar from the person who added these files, then run: java -jar sdlc.jar add 1>&2
if /i "%~1 %~2"=="hook pre-tool-use" exit /b 2
if /i "%~1"=="hook" exit /b 0
exit /b 3
:run
java -XX:TieredStopAtLevel=1 -XX:+UseSerialGC "-Dsdlc.command=.agent\bin\sdlc.cmd" -jar "%JAR%" %*
set "RC=%ERRORLEVEL%"
if /i not "%~1 %~2"=="hook pre-tool-use" exit /b %RC%
if "%RC%"=="0" exit /b 0
exit /b 2
