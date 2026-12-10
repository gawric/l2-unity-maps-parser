[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$StaticJson,
    [Parameter(Mandatory = $true)]
    [string]$UnityProject,
    [Parameter(Mandatory = $true)]
    [string]$ClientRoot,
    [Parameter(Mandatory = $true)]
    [string]$UModelExe,
    [Parameter(Mandatory = $true)]
    [string]$BlenderExe,
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$Workspace = "",
    [string]$OutputRoot = "",
    [string]$CacheId = "map",
    [string]$OnlyPackage = "",
    [string]$OnlyMesh = ""
)

$ErrorActionPreference = "Stop"
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
if ($CacheId -notmatch '^[A-Za-z0-9_-]+$') {
    throw "Недопустимый CacheId: '$CacheId'"
}
if ([string]::IsNullOrWhiteSpace($Workspace)) {
    $Workspace = Join-Path $RepoRoot ".work"
}
$Workspace = [IO.Path]::GetFullPath($Workspace)
$UnityProject = [IO.Path]::GetFullPath($UnityProject)
$ClientRoot = [IO.Path]::GetFullPath($ClientRoot)
$StaticJson = [IO.Path]::GetFullPath($StaticJson)
$UModelExe = [IO.Path]::GetFullPath($UModelExe)
$BlenderExe = [IO.Path]::GetFullPath($BlenderExe)
if ([string]::IsNullOrWhiteSpace($OutputRoot)) {
    $OutputRoot = Join-Path $UnityProject "Assets\Resources\Data\StaticMeshes"
}
$OutputRoot = [IO.Path]::GetFullPath($OutputRoot)

$umodel = $UModelExe
$blenderDir = Join-Path $RepoRoot "tools\blender"
$converter = Join-Path $blenderDir "psk_to_fbx.py"
$addon = Join-Path $blenderDir "io_import_scene_unreal_psa_psk_280.py"
$metaTemplate = Join-Path $RepoRoot "tools\templates\world-staticmesh.fbx.meta"
$packageRoot = Join-Path $Workspace "analysis\full-$CacheId-staticmesh-packages"
$extractRoot = Join-Path $Workspace "analysis\full-$CacheId-staticmesh-extract"
$stageRoot = Join-Path $Workspace "analysis\full-$CacheId-staticmesh-fbx"
$logRoot = Join-Path $Workspace "analysis\full-$CacheId-staticmesh-logs"
$saveMapSource = Join-Path $RepoRoot "SaveMap\src"
$aliasSource = Join-Path $saveMapSource "savemap\square\StaticMeshAliases.java"
$aliasClasses = Join-Path $Workspace "analysis\staticmesh-alias-classes"

function Find-JavaTool {
    param([string]$Name)
    if (-not [string]::IsNullOrWhiteSpace($JavaHome)) {
        $candidate = Join-Path $JavaHome "bin\$Name.exe"
        if (-not (Test-Path -LiteralPath $candidate -PathType Leaf)) {
            throw "Не найден $candidate. Укажите JDK 17 через -JavaHome или передайте -JavaHome '' для поиска в PATH."
        }
        return $candidate
    }
    $command = Get-Command $Name -ErrorAction SilentlyContinue
    if ($null -eq $command) {
        throw "Не найден $Name. Укажите JDK 17 через -JavaHome."
    }
    return $command.Source
}

$java = Find-JavaTool "java"
$javac = Find-JavaTool "javac"
foreach ($required in @($StaticJson, $umodel, $BlenderExe, $converter, $addon, $metaTemplate, $aliasSource)) {
    if (-not (Test-Path -LiteralPath $required -PathType Leaf)) {
        throw "Не найден файл: $required"
    }
}
foreach ($directory in @($OutputRoot, $packageRoot, $extractRoot, $stageRoot, $logRoot, $aliasClasses)) {
    New-Item -ItemType Directory -Force -Path $directory | Out-Null
}
$previousErrorAction = $ErrorActionPreference
$ErrorActionPreference = "Continue"
& $javac -encoding UTF-8 -sourcepath $saveMapSource -d $aliasClasses $aliasSource 2>&1 |
    ForEach-Object { Write-Host "$_" }
$aliasCompileExitCode = $LASTEXITCODE
$ErrorActionPreference = $previousErrorAction
if ($aliasCompileExitCode -ne 0) {
    throw "Не удалось скомпилировать StaticMeshAliases.java: $aliasCompileExitCode"
}

function Assert-AssetName {
    param([string]$Value, [string]$Kind)
    if ([string]::IsNullOrWhiteSpace($Value) -or $Value -notmatch '^[A-Za-z0-9_.-]+$') {
        throw "Небезопасное имя ${Kind}: '$Value'"
    }
}

function Test-NonEmptyFile {
    param([string]$Path)
    return (Test-Path -LiteralPath $Path -PathType Leaf) -and
        ((Get-Item -LiteralPath $Path).Length -gt 0)
}

function Ensure-WorldMeta {
    param([string]$FbxPath)
    $metaPath = "$FbxPath.meta"
    if (Test-Path -LiteralPath $metaPath -PathType Leaf) {
        $existing = [IO.File]::ReadAllText($metaPath)
        if ($existing -notmatch '(?m)^\s+globalScale: 0\.019\s*$' -or
            $existing -notmatch '(?m)^\s+useFileScale: 0\s*$' -or
            $existing -notmatch '(?m)^\s+bakeAxisConversion: 0\s*$') {
            throw "Существующий meta не соответствует мировому StaticMesh: $metaPath"
        }
        return
    }
    $template = [IO.File]::ReadAllText($metaTemplate)
    $matches = [regex]::Matches($template, '(?m)^guid: [0-9a-f]{32}')
    if ($matches.Count -ne 1) {
        throw "Неожиданный шаблон ModelImporter: $metaTemplate"
    }
    $guid = [guid]::NewGuid().ToString("N")
    $content = [regex]::Replace(
        $template,
        '(?m)^guid: [0-9a-f]{32}',
        "guid: $guid")
    [IO.File]::WriteAllText($metaPath, $content)
    Write-Host "Создан ModelImporter meta: $metaPath"
}

function Write-UModelPackage {
    param([string]$Package)
    $source = Join-Path $ClientRoot "StaticMeshes\$Package.usx"
    if (-not (Test-Path -LiteralPath $source -PathType Leaf)) {
        throw "Не найден исходный USX: $source"
    }
    $target = Join-Path $packageRoot "$Package.usx"
    $bytes = [IO.File]::ReadAllBytes($source)
    if ($bytes.Length -ge 4 -and
        $bytes[0] -eq 0xC1 -and $bytes[1] -eq 0x83 -and
        $bytes[2] -eq 0x2A -and $bytes[3] -eq 0x9E) {
        Copy-Item -LiteralPath $source -Destination $target -Force
    } else {
        if ($bytes.Length -lt 32) {
            throw "Слишком короткий USX: $source"
        }
        $header = [Text.Encoding]::Unicode.GetString($bytes, 0, 28)
        if ($header -cne "Lineage2Ver111") {
            throw "Неизвестный заголовок пакета ${Package}: '$header'"
        }
        $decodedLength = $bytes.Length - 28
        $decoded = New-Object byte[] $decodedLength
        for ($i = 0; $i -lt $decodedLength; $i++) {
            $decoded[$i] = $bytes[$i + 28] -bxor 0xAC
        }
        if ($decoded[0] -ne 0xC1 -or $decoded[1] -ne 0x83 -or
            $decoded[2] -ne 0x2A -or $decoded[3] -ne 0x9E) {
            throw "После расшифровки неверная сигнатура USX: $Package"
        }
        [IO.File]::WriteAllBytes($target, $decoded)
        Write-Host "Расшифрован USX для UModel: $Package"
    }
    $previousErrorAction = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & $java -cp $aliasClasses savemap.square.StaticMeshAliases $target 2>&1 |
        ForEach-Object { Write-Host "$_" }
    $aliasExitCode = $LASTEXITCODE
    $ErrorActionPreference = $previousErrorAction
    if ($aliasExitCode -ne 0) {
        throw "Не удалось развести одноимённые StaticMesh в ${Package}: $aliasExitCode"
    }
}

$data = Get-Content -LiteralPath $StaticJson -Raw | ConvertFrom-Json
$unique = @{}
foreach ($actor in @($data.actors)) {
    if ($null -eq $actor) {
        continue
    }
    $package = [string]$actor.package
    $mesh = [string]$actor.mesh
    $assetMesh = [string]$actor.assetMesh
    if ([string]::IsNullOrWhiteSpace($assetMesh)) {
        $assetMesh = $mesh
    }
    Assert-AssetName $package "пакета"
    Assert-AssetName $mesh "меша"
    Assert-AssetName $assetMesh "ресурса меша"
    if (-not [string]::IsNullOrWhiteSpace($OnlyPackage) -and $package -ne $OnlyPackage) {
        continue
    }
    if (-not [string]::IsNullOrWhiteSpace($OnlyMesh) -and $mesh -ne $OnlyMesh -and $assetMesh -ne $OnlyMesh) {
        continue
    }
    $key = "$package/$assetMesh"
    if (-not $unique.ContainsKey($key)) {
        $unique[$key] = [PSCustomObject]@{ Package = $package; Mesh = $assetMesh }
    }
}
$assets = @($unique.Values | Sort-Object Package, Mesh)
if ($assets.Count -eq 0) {
    throw "В $StaticJson нет мешей по заданному фильтру."
}

# A converter change can alter material slots or axis baking even when the FBX exists.
# The output directory may be shared, but each unfiltered export covers only one map.
# Keep the marker per CacheId and output root: neither another map nor a sandbox
# export can validate stale FBX in this output directory.
$converterFingerprint = (@(
    (Get-FileHash -LiteralPath $converter -Algorithm SHA256).Hash,
    (Get-FileHash -LiteralPath $addon -Algorithm SHA256).Hash,
    (Get-FileHash -LiteralPath $aliasSource -Algorithm SHA256).Hash
) -join ":")
$fingerprintPath = Join-Path $OutputRoot ".l2-converter-$CacheId.sha256"
$converterChanged = -not (Test-Path -LiteralPath $fingerprintPath -PathType Leaf) -or
    [IO.File]::ReadAllText($fingerprintPath).Trim() -cne $converterFingerprint
$filtered = -not [string]::IsNullOrWhiteSpace($OnlyPackage) -or
    -not [string]::IsNullOrWhiteSpace($OnlyMesh)
if ($converterChanged -and -not $filtered) {
    Write-Host "Конвертер StaticMesh изменился: существующие FBX будут обновлены."
}

$pending = @()
foreach ($asset in $assets) {
    $fbx = Join-Path $OutputRoot "$($asset.Package)\$($asset.Mesh).fbx"
    if ((Test-NonEmptyFile $fbx) -and -not $converterChanged) {
        Ensure-WorldMeta $fbx
    } else {
        $pending += $asset
    }
}
Write-Host "StaticMesh: требуется $($assets.Count), уже готово $($assets.Count - $pending.Count), конвертировать $($pending.Count)."

# Core и Engine помогают UModel разрешить ссылки пакетов, но не изменяют исходный клиент.
foreach ($dependency in @("Core.u", "Engine.u")) {
    $source = Join-Path $ClientRoot "system\$dependency"
    if (Test-Path -LiteralPath $source -PathType Leaf) {
        Copy-Item -LiteralPath $source -Destination (Join-Path $packageRoot $dependency) -Force
    }
}

foreach ($group in @($pending | Group-Object Package)) {
    $package = $group.Name
    $needsExtract = $false
    foreach ($asset in @($group.Group)) {
        $psk = Join-Path $extractRoot "$package\StaticMesh\$($asset.Mesh).pskx"
        if (-not (Test-NonEmptyFile $psk)) {
            $needsExtract = $true
            break
        }
    }
    if ($needsExtract) {
        Write-UModelPackage $package
        $umodelLog = Join-Path $logRoot "umodel-$package.log"
        Write-Host "UModel: экспорт пакета $package..."
        $previousErrorAction = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        & $umodel "-path=$packageRoot" "-out=$extractRoot" "-game=l2" "-export" "-psk" $package 2>&1 |
            Tee-Object -FilePath $umodelLog
        $umodelExitCode = $LASTEXITCODE
        $ErrorActionPreference = $previousErrorAction
        if ($umodelExitCode -ne 0) {
            throw "UModel завершился с ошибкой $umodelExitCode для $package. Лог: $umodelLog"
        }
    }

    foreach ($asset in @($group.Group)) {
        $mesh = $asset.Mesh
        $psk = Join-Path $extractRoot "$package\StaticMesh\$mesh.pskx"
        if (-not (Test-NonEmptyFile $psk)) {
            throw "После UModel отсутствует PSKX: $package/StaticMesh/$mesh.pskx"
        }
        $stageFbx = Join-Path $stageRoot "$package\$mesh.fbx"
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $stageFbx) | Out-Null
        if (Test-Path -LiteralPath $stageFbx -PathType Leaf) {
            Remove-Item -LiteralPath $stageFbx -Force
        }
        $blenderLog = Join-Path $logRoot "blender-$package-$mesh.log"
        Write-Host "Blender world: $package/$mesh"
        $blenderArgs = @(
            "-b",
            "--python-exit-code", "1",
            "-P", $converter,
            "--",
            $psk,
            $stageFbx,
            $addon,
            "world"
        )
        $previousErrorAction = $ErrorActionPreference
        # Blender 3.6 writes a harmless TBBmalloc notice to stderr on this host.
        $ErrorActionPreference = "SilentlyContinue"
        & $BlenderExe @blenderArgs 2>&1 | Tee-Object -FilePath $blenderLog
        $blenderExitCode = $LASTEXITCODE
        $ErrorActionPreference = $previousErrorAction
        if ($blenderExitCode -ne 0 -or -not (Test-NonEmptyFile $stageFbx) -or
            -not (Select-String -LiteralPath $blenderLog -SimpleMatch "[world]" -Quiet)) {
            throw "Blender не создал корректный world FBX для $package/$mesh. Лог: $blenderLog"
        }
        $targetFbx = Join-Path $OutputRoot "$package\$mesh.fbx"
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $targetFbx) | Out-Null
        Copy-Item -LiteralPath $stageFbx -Destination $targetFbx -Force
        Ensure-WorldMeta $targetFbx
    }
}

$missing = @()
foreach ($asset in $assets) {
    $fbx = Join-Path $OutputRoot "$($asset.Package)\$($asset.Mesh).fbx"
    if (-not (Test-NonEmptyFile $fbx)) {
        $missing += "$($asset.Package)/$($asset.Mesh).fbx"
    } elseif (-not (Test-Path -LiteralPath "$fbx.meta" -PathType Leaf)) {
        $missing += "$($asset.Package)/$($asset.Mesh).fbx.meta"
    }
}
if ($missing.Count -gt 0) {
    throw "Не все StaticMesh готовы: $($missing -join ', ')"
}
if (-not $filtered) {
    [IO.File]::WriteAllText($fingerprintPath, $converterFingerprint + [Environment]::NewLine,
        [Text.Encoding]::ASCII)
}
Write-Host "StaticMesh готовы: $($assets.Count)/$($assets.Count). Каталог: $OutputRoot"
