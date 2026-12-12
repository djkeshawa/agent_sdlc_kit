@echo off
setlocal
"%~dp0runtime\bin\java.exe" -jar "%~dp0sdlc-pilot.jar" %*
exit /b %errorlevel%
