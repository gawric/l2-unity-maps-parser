[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$MapId,
    [Parameter(Mandatory = $true)]
    [string]$UnityProject,
    [Parameter(Mandatory = $true)]
    [string]$ClientRoot,
    [Parameter(Mandatory = $true)]
    [string]$UModelExe,
    [Parameter(Mandatory = $true)]
    [string]$BlenderExe,
    [string]$MapFile = "",
    [string]$Workspace = "",
    [string]$UnityExe = "",
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$GradleCommand = "gradle",
    [string]$DefaultTexturePackage = "",
    [switch]$SkipEffects,
    [switch]$SkipUnityBuild,
    [switch]$AllowStaticMaterialFallback
)

$ErrorActionPreference = "Stop"
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
if ([string]::IsNullOrWhiteSpace($Workspace)) {
    $Workspace = Join-Path $RepoRoot ".work"
}
$Workspace = [IO.Path]::GetFullPath($Workspace)
$UnityProject = [IO.Path]::GetFullPath($UnityProject)
$ClientRoot = [IO.Path]::GetFullPath($ClientRoot)
$UModelExe = [IO.Path]::GetFullPath($UModelExe)
$BlenderExe = [IO.Path]::GetFullPath($BlenderExe)
if ($MapId -notmatch '^[A-Za-z0-9_-]+$') {
    throw "MapId должен содержать только латинские буквы, цифры, '_' и '-': '$MapId'"
}
if ([string]::IsNullOrWhiteSpace($MapFile)) {
    $MapFile = Join-Path $ClientRoot "Maps\$MapId`_Classic.unr"
}
$MapFile = [IO.Path]::GetFullPath($MapFile)
if ([string]::IsNullOrWhiteSpace($DefaultTexturePackage) -and $MapId -eq "20_18") {
    $DefaultTexturePackage = "sylen_temple_t"
}

# Unity Package Manager uses PROGRAMDATA for its local configuration.
if ([string]::IsNullOrWhiteSpace($env:PROGRAMDATA)) {
    $env:PROGRAMDATA = [Environment]::GetFolderPath("CommonApplicationData")
}
if ([string]::IsNullOrWhiteSpace($env:PROGRAMDATA)) {
    $env:PROGRAMDATA = "C:\ProgramData"
}

$analysis = Join-Path $Workspace "analysis"
$exportLog = Join-Path $analysis "$MapId-export.log"
$unityLog = Join-Path $analysis "$MapId-unity.log"
$mapOut = Join-Path $UnityProject "Assets\Resources\Data\Maps\$MapId"
New-Item -ItemType Directory -Force -Path $analysis, $mapOut | Out-Null

foreach ($required in @($MapFile, $UModelExe, $BlenderExe)) {
    if (-not (Test-Path -LiteralPath $required -PathType Leaf)) {
        throw "Не найден файл: $required"
    }
}
if (-not (Test-Path -LiteralPath (Join-Path $UnityProject "Assets") -PathType Container)) {
    throw "В UnityProject нет Assets: $UnityProject"
}
if (-not (Test-Path -LiteralPath (Join-Path $ClientRoot "system") -PathType Container)) {
    throw "В ClientRoot нет system: $ClientRoot"
}

Write-Host "[$MapId] Экспорт UNR в JSON..."
$jsonExporter = Join-Path $PSScriptRoot "Build-Map-Json.ps1"
$jsonArgs = @{
    MapFile = $MapFile
    OutDir = $mapOut
    ClientRoot = $ClientRoot
    JavaHome = $JavaHome
    GradleCommand = $GradleCommand
    UnityTextures = (Join-Path $UnityProject "Assets\Resources\Data\Textures")
    SkipEffects = $SkipEffects
}
& $jsonExporter @jsonArgs 2>&1 | Tee-Object -FilePath $exportLog
if ($LASTEXITCODE -ne 0) {
    throw "Экспорт JSON завершился с ошибкой $LASTEXITCODE. Лог: $exportLog"
}

$manifestPath = Join-Path $mapOut "square.json"
if (-not (Test-Path -LiteralPath $manifestPath -PathType Leaf)) {
    throw "Экспорт не создал square.json: $manifestPath"
}
$manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
if ($manifest.id -ne $MapId) {
    throw "square.json содержит id='$($manifest.id)', ожидался '$MapId'."
}
if ($SkipEffects -and @($manifest.parts | Where-Object { $_.kind -eq "effects" }).Count -ne 0) {
    throw "При -SkipEffects manifest не должен содержать effects."
}

$staticJson = Join-Path $mapOut "static-meshes.json"
Write-Host "[$MapId] Экспорт StaticMesh через UModel и Blender..."
& (Join-Path $PSScriptRoot "Export-StaticMeshes.ps1") `
    -StaticJson $staticJson `
    -Workspace $Workspace `
    -UnityProject $UnityProject `
    -ClientRoot $ClientRoot `
    -JavaHome $JavaHome `
    -UModelExe $UModelExe `
    -BlenderExe $BlenderExe `
    -CacheId $MapId
if ($LASTEXITCODE -ne 0) {
    throw "Перенос StaticMesh завершился с ошибкой: $LASTEXITCODE"
}

Write-Host "[$MapId] Экспорт материалов и текстур StaticMesh..."
& (Join-Path $PSScriptRoot "Export-StaticMeshMaterials.ps1") `
    -StaticJson $staticJson `
    -MapOut $mapOut `
    -Workspace $Workspace `
    -UnityProject $UnityProject `
    -ClientRoot $ClientRoot `
    -JavaHome $JavaHome `
    -UModelExe $UModelExe `
    -CacheId $MapId
if ($LASTEXITCODE -ne 0) {
    throw "Перенос материалов StaticMesh завершился с ошибкой: $LASTEXITCODE"
}

Write-Host "[$MapId] Экспорт текстур BSP, Terrain и Corona..."
& (Join-Path $PSScriptRoot "Export-SquareTextures.ps1") `
    -MapOut $mapOut `
    -MapId $MapId `
    -Workspace $Workspace `
    -UnityProject $UnityProject `
    -ClientRoot $ClientRoot `
    -UModelExe $UModelExe `
    -DefaultTexturePackage $DefaultTexturePackage `
    -AllowStaticMaterialFallback:$AllowStaticMaterialFallback
if ($LASTEXITCODE -ne 0) {
    throw "Перенос текстур BSP/Terrain завершился с ошибкой: $LASTEXITCODE"
}

if (-not $SkipEffects) {
    Write-Host "[$MapId] Подготовка mesh и материалов эффектов..."
    & (Join-Path $PSScriptRoot "Export-MapEffectMeshes.ps1") `
        -EffectsJson (Join-Path $mapOut "effects.json") `
        -Workspace $Workspace `
        -UnityProject $UnityProject `
        -ClientRoot $ClientRoot `
        -JavaHome $JavaHome `
        -UModel $UModelExe
    if ($LASTEXITCODE -ne 0) {
        throw "Подготовка ресурсов эффектов завершилась с ошибкой: $LASTEXITCODE"
    }
}

if ($SkipUnityBuild) {
    Write-Host "[$MapId] JSON и ресурсы готовы. Unity-сборка пропущена."
    Write-Host "Данные: $mapOut"
    Write-Host "Лог экспорта: $exportLog"
    exit 0
}

if ([string]::IsNullOrWhiteSpace($UnityExe)) {
    throw "Для создания сцены укажите -UnityExe или используйте -SkipUnityBuild."
}
$UnityExe = [IO.Path]::GetFullPath($UnityExe)
if (-not (Test-Path -LiteralPath $UnityExe -PathType Leaf)) {
    throw "Не найден Unity.exe: $UnityExe"
}
$builder = Join-Path $UnityProject "Assets\Editor\L2World\Square\L2SquareBuilder.cs"
if (-not (Test-Path -LiteralPath $builder -PathType Leaf)) {
    throw "В l2-unity отсутствует L2SquareBuilder.cs. Обновите Unity-Client-for-L2J."
}

Write-Host "[$MapId] Запуск L2SquareBuilder.BuildFromArgs..."
$unityArgs = @(
    "-batchmode",
    "-projectPath", ('"' + $UnityProject + '"'),
    "-executeMethod", "L2SquareBuilder.BuildFromArgs",
    "-l2Map", $MapId,
    "-logFile", ('"' + $unityLog + '"'),
    "-quit"
)
$process = Start-Process -FilePath $UnityExe -ArgumentList $unityArgs -Wait -PassThru
if ($process.ExitCode -ne 0) {
    throw "Unity завершился с ошибкой: $($process.ExitCode). Лог: $unityLog"
}
if (-not (Test-Path -LiteralPath $unityLog -PathType Leaf)) {
    throw "Unity не создал лог: $unityLog"
}
if (-not (Select-String -LiteralPath $unityLog -SimpleMatch "Square $MapId built" -Quiet)) {
    throw "В логе нет подтверждения 'Square $MapId built'. Лог: $unityLog"
}
$hasSunMasks = @($manifest.parts | Where-Object { $_.kind -eq "staticMeshSunMasks" }).Count -gt 0
$maskPattern = 'Sun masks applied=\d+ unplaced=\d+ missing=\d+ noSource=\d+ failed=0 basis='
if ($hasSunMasks -and -not (Select-String -LiteralPath $unityLog -Pattern $maskPattern -Quiet)) {
    throw "Солнечные маски не подтверждены с failed=0. Лог: $unityLog"
}
$terrainShadowPart = $manifest.parts | Where-Object { $_.kind -eq "terrainShadows" } | Select-Object -First 1
if ($null -ne $terrainShadowPart) {
    $terrainShadow = Get-Content -LiteralPath (Join-Path $mapOut $terrainShadowPart.file) -Raw | ConvertFrom-Json
    $terrainPattern = "Terrain shadows slots=$($terrainShadow.slots) grid=$($terrainShadow.grid) " +
        "sectors=$($terrainShadow.sunSectors)/$($terrainShadow.sectors) valid=$($terrainShadow.validCells) " +
        "zero=$($terrainShadow.zeroCells) changing=$($terrainShadow.changingCells) materials=[1-9]\d* originUE="
    if (-not (Select-String -LiteralPath $unityLog -Pattern $terrainPattern -Quiet)) {
        throw "Оригинальные TerrainSector-тени не подтверждены. Лог: $unityLog"
    }
}

Write-Host "[$MapId] Готово."
Write-Host "Сцена: $(Join-Path $UnityProject "Assets\Resources\Scenes\$MapId.unity")"
Write-Host "Лог экспорта: $exportLog"
Write-Host "Лог Unity: $unityLog"
