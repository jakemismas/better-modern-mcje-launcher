# MCJE Launcher Windows Installer Build Script
# This script:
# 1. Downloads Adoptium Temurin Java 21 JRE
# 2. Builds the launcher bootstrap
# 3. Creates the EXE wrapper using Launch4j
# 4. Builds the installer using Inno Setup
#
# -SkipJavaDownload  no internet: keeps the jre folder, or unpacks the newest downloaded zip when the folder is not usable
# -SkipBuild         takes the newest launcher-bootstrap jar that is already built

param(
    [switch]$SkipJavaDownload,
    [switch]$SkipBuild,
    [string]$JavaVersion = "21"
)

$ErrorActionPreference = "Stop"

# Configuration
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ProjectRoot = Resolve-Path "$ScriptDir\..\.."
$JreDir = "$ScriptDir\jre"
$ResourcesDir = "$ScriptDir\resources"
$DistDir = "$ProjectRoot\dist\windows"

# URLs
$AdoptiumApiUrl = "https://api.adoptium.net/v3/assets/latest/$JavaVersion/hotspot"

function Stop-Build([string]$Message) {
    Write-Host ""
    Write-Host "  BUILD STOPPED: $Message" -ForegroundColor Red
    exit 1
}

function Test-Jre {
    # The program only looks for jre\bin\javaw.exe, the game needs jre\bin\java.exe
    return (Test-Path "$JreDir\bin\javaw.exe") -and (Test-Path "$JreDir\bin\java.exe") -and (Test-Path "$JreDir\lib\modules")
}

function Expand-Jre([string]$ZipPath) {
    Write-Host "  Extracting $ZipPath..."
    $tempDir = "$ScriptDir\temp_jre"
    foreach ($dir in @($JreDir, $tempDir)) {
        if (Test-Path $dir) {
            Remove-Item -Recurse -Force $dir
        }
    }

    Expand-Archive -Path $ZipPath -DestinationPath $tempDir -Force

    # The target has to exist: moving several folders to a missing one turns the first of them (bin) into jre itself
    New-Item -ItemType Directory -Force -Path $JreDir | Out-Null
    $extractedDir = Get-ChildItem $tempDir -Directory | Select-Object -First 1
    Move-Item -Path "$($extractedDir.FullName)\*" -Destination $JreDir -Force
    Remove-Item -Recurse -Force $tempDir

    Write-Host "  JRE extracted to: $JreDir" -ForegroundColor Green
}

Write-Host "========================================" -ForegroundColor Cyan
Write-Host "  MCJE Launcher Windows Installer Build" -ForegroundColor Cyan
Write-Host "========================================" -ForegroundColor Cyan
Write-Host ""

# Create directories
Write-Host "[1/5] Creating directories..." -ForegroundColor Yellow
New-Item -ItemType Directory -Force -Path $JreDir | Out-Null
New-Item -ItemType Directory -Force -Path $ResourcesDir | Out-Null
New-Item -ItemType Directory -Force -Path $DistDir | Out-Null

# Step 1: Download Java 21 JRE
if (-not $SkipJavaDownload) {
    Write-Host "[2/5] Downloading Adoptium Temurin Java $JavaVersion JRE..." -ForegroundColor Yellow

    # Get the latest JRE download URL from Adoptium API
    $apiUrl = "$AdoptiumApiUrl`?architecture=x64&image_type=jre&os=windows&vendor=eclipse"
    Write-Host "  Fetching from: $apiUrl"

    try {
        $response = Invoke-RestMethod -Uri $apiUrl -Method Get
        $downloadUrl = $response[0].binary.package.link
        $fileName = $response[0].binary.package.name
        $checksum = $response[0].binary.package.checksum

        Write-Host "  Download URL: $downloadUrl"
        Write-Host "  File: $fileName"

        $zipPath = "$ScriptDir\$fileName"

        if (-not (Test-Path $zipPath)) {
            Write-Host "  Downloading..."
            Invoke-WebRequest -Uri $downloadUrl -OutFile $zipPath -UseBasicParsing
        } else {
            Write-Host "  Using cached download: $zipPath"
        }

        Expand-Jre $zipPath
    }
    catch {
        Write-Host "  Error downloading Java: $_" -ForegroundColor Red
        exit 1
    }
} else {
    Write-Host "[2/5] Skipping Java download (using existing)" -ForegroundColor Gray
    if (-not (Test-Jre)) {
        $cachedZip = Get-ChildItem "$ScriptDir\OpenJDK${JavaVersion}U-jre_x64_windows_hotspot_*.zip" |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if ($cachedZip) {
            Expand-Jre $cachedZip.FullName
        }
    }
}

if (-not (Test-Jre)) {
    Stop-Build "The bundled Java is not complete. $JreDir\bin\javaw.exe, bin\java.exe and lib\modules must exist. Run this script again without -SkipJavaDownload."
}

# Step 2: Build launcher bootstrap
if (-not $SkipBuild) {
    Write-Host "[3/5] Building launcher bootstrap..." -ForegroundColor Yellow
    Push-Location $ProjectRoot
    try {
        & .\gradlew.bat :launcher-bootstrap:clean :launcher-bootstrap:shadowJar --no-daemon
        if ($LASTEXITCODE -ne 0) {
            throw "Gradle build failed"
        }
        Write-Host "  Bootstrap built successfully" -ForegroundColor Green
    }
    finally {
        Pop-Location
    }
} else {
    Write-Host "[3/5] Skipping build (using existing)" -ForegroundColor Gray
}

# Copy bootstrap JAR to a fixed name for Inno Setup. The newest one: jars of earlier versions may still lie beside it
$bootstrapJar = Get-ChildItem "$ProjectRoot\launcher-bootstrap\build\libs\launcher-bootstrap-*.jar" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if ($bootstrapJar) {
    Copy-Item $bootstrapJar.FullName "$ScriptDir\launcher-bootstrap.jar" -Force
    Write-Host "  Copied $($bootstrapJar.Name) to: $ScriptDir\launcher-bootstrap.jar" -ForegroundColor Green
} else {
    Stop-Build "No launcher-bootstrap jar in $ProjectRoot\launcher-bootstrap\build\libs. Run this script again without -SkipBuild."
}

# Step 3: Check for icon file
Write-Host "[4/5] Checking resources..." -ForegroundColor Yellow
$iconPath = "$ResourcesDir\icon.ico"
if (-not (Test-Path $iconPath)) {
    Write-Host "  You can create an ICO file from a PNG using online tools like:" -ForegroundColor Cyan
    Write-Host "  - https://convertico.com/" -ForegroundColor Cyan
    Write-Host "  - https://icoconvert.com/" -ForegroundColor Cyan
    Write-Host ""
    Write-Host "  Use the icon from: launcher\src\main\resources\com\skcraft\launcher\icon.png" -ForegroundColor Cyan
    Stop-Build "The icon is missing: $iconPath"
}

# Step 4: Create EXE wrapper
Write-Host "[5/5] Creating launcher executable..." -ForegroundColor Yellow

$launch4jPath = "C:\Program Files (x86)\Launch4j\launch4jc.exe"
$launch4jAltPath = "C:\Program Files\Launch4j\launch4jc.exe"

if (-not (Test-Path $launch4jPath)) {
    $launch4jPath = $launch4jAltPath
}
if (-not (Test-Path $launch4jPath)) {
    Stop-Build "Launch4j not found. Install it from https://launch4j.sourceforge.net/"
}

Write-Host "  Using Launch4j at: $launch4jPath"
& $launch4jPath "$ScriptDir\launch4j-config.xml"
if ($LASTEXITCODE -ne 0) {
    # Otherwise the setup would silently carry the program of an earlier build
    Stop-Build "Launch4j failed with code $LASTEXITCODE"
}

# Step 5: Build installer with Inno Setup
Write-Host ""
Write-Host "[FINAL] Building installer with Inno Setup..." -ForegroundColor Yellow

$innoPath = "C:\Program Files (x86)\Inno Setup 6\ISCC.exe"
$innoAltPath = "C:\Program Files\Inno Setup 6\ISCC.exe"

if (-not (Test-Path $innoPath)) {
    $innoPath = $innoAltPath
}
if (-not (Test-Path $innoPath)) {
    Stop-Build "Inno Setup 6 not found. Install it from https://jrsoftware.org/isinfo.php"
}

& $innoPath "$ScriptDir\MCJELauncher.iss"
if ($LASTEXITCODE -ne 0) {
    Stop-Build "Inno Setup failed with code $LASTEXITCODE"
}

Write-Host ""
Write-Host "========================================" -ForegroundColor Green
Write-Host "  Build Complete!" -ForegroundColor Green
Write-Host "========================================" -ForegroundColor Green
Write-Host ""
Write-Host "Installer created at: $DistDir\MCJE-Launcher-Setup.exe" -ForegroundColor Cyan
