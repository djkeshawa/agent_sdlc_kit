@echo off
setlocal
java -jar "%~dp0sdlc-init.jar" %*
exit /b %errorlevel%
