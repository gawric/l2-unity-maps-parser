[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$MapFile,

    [Parameter(Mandatory = $true)]
    [string]$OutDir,

    [Parameter(Mandatory = $true)]
    [string]$ClientRoot,

    [string]$JavaHome = $env:JAVA_HOME,
    [string]$GradleCommand = "gradle",
    [string]$EngineJar,
    [string]$UnityTextures,
    [switch]$SkipEffects,
    [switch]$SkipEngineBuild
)

$ErrorActionPreference = "Stop"
$root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$map = (Resolve-Path $MapFile).Path
$system = (Resolve-Path (Join-Path $ClientRoot "system")).Path
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$out = (Resolve-Path $OutDir).Path

if ([string]::IsNullOrWhiteSpace($JavaHome)) {
    $javacCommand = Get-Command javac -ErrorAction Stop
    $javac = $javacCommand.Source
    $java = (Get-Command java -ErrorAction Stop).Source
} else {
    $javac = Join-Path $JavaHome "bin/javac.exe"
    $java = Join-Path $JavaHome "bin/java.exe"
    if (-not (Test-Path $javac)) {
        $javac = Join-Path $JavaHome "bin/javac"
        $java = Join-Path $JavaHome "bin/java"
    }
}
if (-not (Test-Path $javac) -or -not (Test-Path $java)) {
    throw "JDK 17+ was not found. Set JAVA_HOME or pass -JavaHome."
}

$classes = Join-Path $root "SaveMap/out"
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$sources = @(
    (Join-Path $root "SaveMap/src/savemap/square/Square.java"),
    (Join-Path $root "SaveMap/src/savemap/square/ConstantColors.java"),
    (Join-Path $root "SaveMap/src/savemap/square/MaterialModifiers.java"),
    (Join-Path $root "SaveMap/src/savemap/unr/UnrVertMeshReader.java")
)
& $javac -encoding UTF-8 -sourcepath (Join-Path $root "SaveMap/src") -d $classes @sources
if ($LASTEXITCODE -ne 0) {
    throw "SaveMap compilation failed with exit code $LASTEXITCODE."
}

if ([string]::IsNullOrWhiteSpace($EngineJar)) {
    $EngineJar = Join-Path $root "engine/build/libs/L2Engine.jar"
}
if (-not $SkipEngineBuild -and -not (Test-Path $EngineJar)) {
    $gradle = Get-Command $GradleCommand -ErrorAction SilentlyContinue
    if ($null -eq $gradle) {
        throw "L2Engine.jar is missing and Gradle was not found. Install Gradle 8, pass -GradleCommand, or pass an existing -EngineJar."
    }
    & $gradle.Source --project-dir (Join-Path $root "engine") shadowJar
    if ($LASTEXITCODE -ne 0) {
        throw "L2Engine build failed with exit code $LASTEXITCODE."
    }
}
if (-not $SkipEngineBuild -and -not (Test-Path $EngineJar)) {
    throw "L2Engine.jar was not created: $EngineJar"
}

$arguments = @(
    "-cp", $classes,
    "savemap.square.Square",
    $map, $out, "all",
    "--system", $system
)
if (-not $SkipEngineBuild) {
    $arguments += @("--engine", (Resolve-Path $EngineJar).Path)
}
if (-not [string]::IsNullOrWhiteSpace($UnityTextures)) {
    $arguments += @("--textures", (Resolve-Path $UnityTextures).Path)
}
if ($SkipEffects) {
    $arguments += "--skip-effects"
}

& $java @arguments
if ($LASTEXITCODE -ne 0) {
    throw "Map export failed with exit code $LASTEXITCODE."
}
Write-Host "JSON export completed: $out"
