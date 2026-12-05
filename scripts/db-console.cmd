@echo off
setlocal
set "root=%~dp0.."
set "client=%root%\.tools\pg-client\bin\psql.exe"
if not exist "%client%" (
    where psql.exe >nul 2>nul || (
        echo PostgreSQL client missing. Install psql or use the IDEA Database window.
        exit /b 1
    )
    set "client=psql.exe"
)
if not exist "%root%\.local\db.password" (
    echo Start the APS local development backend in IDEA first.
    exit /b 1
)
set "PGPASSWORD="
set /p "PGPASSWORD="<"%root%\.local\db.password"
set "PGOPTIONS=-c search_path=aps_dev"
"%client%" -X -h 127.0.0.1 -p 55437 -U aps_local -d postgres
exit /b %errorlevel%
