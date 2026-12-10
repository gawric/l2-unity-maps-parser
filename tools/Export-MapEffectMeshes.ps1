[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$EffectsJson,
    [Parameter(Mandatory = $true)][string]$UnityProject,
    [Parameter(Mandatory = $true)][string]$ClientRoot,
    [Parameter(Mandatory = $true)][string]$UModel,
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$Workspace = ""
)

$ErrorActionPreference = "Stop"
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
if ([string]::IsNullOrWhiteSpace($Workspace)) {
    $Workspace = Join-Path $RepoRoot ".work"
}
$Workspace = [IO.Path]::GetFullPath($Workspace)
$UnityProject = [IO.Path]::GetFullPath($UnityProject)
$ClientRoot = [IO.Path]::GetFullPath($ClientRoot)
$EffectsJson = [IO.Path]::GetFullPath($EffectsJson)
$UModel = [IO.Path]::GetFullPath($UModel)
foreach ($required in @($EffectsJson, $UModel)) {
    if (-not (Test-Path -LiteralPath $required -PathType Leaf)) {
        throw "Не найден файл: $required"
    }
}

$cacheId = [IO.Path]::GetFileName([IO.Path]::GetDirectoryName($EffectsJson))
$meshPackages = Join-Path $Workspace "analysis\$cacheId-effectmesh-packages"
$texturePackages = Join-Path $Workspace "analysis\$cacheId-effectmesh-texture-packages"
$extractRoot = Join-Path $Workspace "analysis\$cacheId-effectmesh-extract"
$tempMeshes = Join-Path $UnityProject "SourcePackages\L2ViewerExtract\Meshes"
New-Item -ItemType Directory -Force -Path $meshPackages, $texturePackages, $extractRoot, $tempMeshes | Out-Null

foreach ($dependency in @("Core.u", "Engine.u")) {
    $source = Join-Path $ClientRoot "system\$dependency"
    if (Test-Path -LiteralPath $source -PathType Leaf) {
        Copy-Item -LiteralPath $source -Destination (Join-Path $meshPackages $dependency) -Force
    }
}

function Invoke-UModel {
    param(
        [string]$PackageRoot,
        [string]$Output,
        [string]$Package,
        [string]$ObjectName,
        [string]$ClassName,
        [switch]$Texture
    )
    New-Item -ItemType Directory -Force -Path $Output | Out-Null
    $log = Join-Path $Workspace "analysis\$cacheId-effectmesh-$ObjectName-$ClassName.log"
    $args = @("-path=$PackageRoot", "-out=$Output", "-game=l2", "-export")
    if ($Texture) { $args += "-png" } else { $args += "-psk" }
    $args += @($Package, $ObjectName, $ClassName)
    $previous = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & $UModel @args 2>&1 | Tee-Object -FilePath $log
    $exitCode = $LASTEXITCODE
    $ErrorActionPreference = $previous
    if ($exitCode -ne 0) {
        throw "UModel: $Package/$ObjectName ($ClassName), код $exitCode. Лог: $log"
    }
}

function Split-ObjectReference([string]$Reference) {
    $firstDot = $Reference.IndexOf('.')
    $lastDot = $Reference.LastIndexOf('.')
    if ($firstDot -le 0 -or $lastDot -ge $Reference.Length - 1) {
        throw "Ожидалась ссылка Package/Object, получено: $Reference"
    }
    # UE2 allows Package.Group.Object: UModel needs the root package and leaf name.
    return @($Reference.Substring(0, $firstDot), $Reference.Substring($lastDot + 1))
}

$data = Get-Content -LiteralPath $EffectsJson -Raw | ConvertFrom-Json
$unique = @{}
$customByMesh = @{}
foreach ($actor in @($data.actors)) {
    foreach ($part in @($actor.parts)) {
        $reference = [string]$part.definition.StaticMeshReference
        if ([string]::IsNullOrWhiteSpace($reference)) { continue }
        $kind = [string]$part.definition.ClassName
        $unique[$reference] = $kind
        if ($kind -eq "VertMeshEmitter") {
            if (-not $customByMesh.ContainsKey($reference)) { $customByMesh[$reference] = @{} }
            foreach ($material in @($part.definition.CustomMaterials)) {
                $materialRef = [string]$material
                if (-not [string]::IsNullOrWhiteSpace($materialRef)) {
                    $customByMesh[$reference][$materialRef] = $true
                }
            }
        }
    }
}
if ($unique.Count -eq 0) {
    Write-Host "Effect meshes в $EffectsJson не используются."
    exit 0
}

foreach ($reference in @($unique.Keys | Sort-Object)) {
    $parsed = Split-ObjectReference $reference
    $package = $parsed[0]
    $objectName = $parsed[1]
    $kind = [string]$unique[$reference]
    $isVertMesh = $kind -eq "VertMeshEmitter"
    $objectOut = Join-Path $extractRoot $objectName
    if ($isVertMesh) {
        $sourcePackage = Join-Path $ClientRoot "Animations\$package.ukx"
        if (-not (Test-Path -LiteralPath $sourcePackage -PathType Leaf)) {
            throw "Не найден пакет VertMesh: $sourcePackage"
        }
        Copy-Item -LiteralPath $sourcePackage -Destination (Join-Path $meshPackages "$package.ukx") -Force
        $psk = Join-Path $objectOut "$package\VertMesh\$objectName.psk"
        $props = Join-Path $objectOut "$package\VertMesh\$objectName.props.txt"
        $vat = Join-Path $objectOut "$package\VertMesh\$objectName.frames.bin"
        $meshLog = Join-Path $Workspace "analysis\$cacheId-effectmesh-$objectName-VertMesh.log"
        if (-not (Test-Path -LiteralPath $psk -PathType Leaf) -or
            -not (Test-Path -LiteralPath $props -PathType Leaf) -or
            -not (Test-Path -LiteralPath $vat -PathType Leaf)) {
            if ([string]::IsNullOrWhiteSpace($JavaHome)) {
                $java = (Get-Command "java" -ErrorAction Stop).Source
            } else {
                $java = Join-Path $JavaHome "bin\java.exe"
            }
            $classes = Join-Path $RepoRoot "SaveMap\out"
            foreach ($required in @($java, $classes)) {
                if (-not (Test-Path -LiteralPath $required)) { throw "Не найден VertMesh dependency: $required" }
            }
            Write-Host "Effect VertMesh (native High Elf reader): $reference"
            $javaArgs = @("-cp", $classes, "savemap.unr.UnrVertMeshReader",
                (Join-Path $meshPackages "$package.ukx"), $objectName, $objectOut)
            $previous = $ErrorActionPreference
            $ErrorActionPreference = "Continue"
            & $java @javaArgs 2>&1 | Tee-Object -FilePath $meshLog
            $readerExitCode = $LASTEXITCODE
            $ErrorActionPreference = $previous
            if ($readerExitCode -ne 0) {
                throw "VertMesh reader: $reference, код $readerExitCode. Лог: $meshLog"
            }
        }
    } else {
        $sourcePackage = Join-Path $ClientRoot "StaticMeshes\$package.usx"
        if (-not (Test-Path -LiteralPath $sourcePackage -PathType Leaf)) {
            throw "Не найден пакет effect-меша: $sourcePackage"
        }
        Copy-Item -LiteralPath $sourcePackage -Destination (Join-Path $meshPackages "$package.usx") -Force
        $psk = Join-Path $objectOut "$package\StaticMesh\$objectName.pskx"
        $props = Join-Path $objectOut "$package\StaticMesh\$objectName.props.txt"
        $meshLog = Join-Path $Workspace "analysis\$cacheId-effectmesh-$objectName-StaticMesh.log"
        if (-not (Test-Path -LiteralPath $psk -PathType Leaf) -or
            -not (Test-Path -LiteralPath $props -PathType Leaf)) {
            Write-Host "Effect StaticMesh: $reference"
            Invoke-UModel -PackageRoot $meshPackages -Output $objectOut -Package $package `
                -ObjectName $objectName -ClassName "StaticMesh"
        }
    }
    if (-not (Test-Path -LiteralPath $psk -PathType Leaf)) {
        throw "После экспорта отсутствует PSK/PSKX: $psk"
    }
    if (-not (Test-Path -LiteralPath $props -PathType Leaf)) {
        throw "После экспорта отсутствует sidecar: $props"
    }

    # UModel writes Material=None when imported UTX packages are absent. Recover
    # the package names from its own diagnostics, then repeat with dependencies.
    $missingTexturePackages = @()
    if (-not $isVertMesh -and (Test-Path -LiteralPath $meshLog -PathType Leaf)) {
        $missingTexturePackages = @([regex]::Matches((Get-Content -LiteralPath $meshLog -Raw),
            "Import\(Texture'[^']+'\):\s*package\s+(\S+)\s+was not found",
            [Text.RegularExpressions.RegexOptions]::IgnoreCase) |
            ForEach-Object { $_.Groups[1].Value } | Sort-Object -Unique)
    }
    foreach ($texturePackage in $missingTexturePackages) {
        $copied = $false
        foreach ($folder in @("Textures", "SysTextures")) {
            $candidate = Join-Path $ClientRoot "$folder\$texturePackage.utx"
            if (Test-Path -LiteralPath $candidate -PathType Leaf) {
                Copy-Item -LiteralPath $candidate -Destination (Join-Path $meshPackages "$texturePackage.utx") -Force
                $copied = $true
                break
            }
        }
        if (-not $copied) {
            throw "Не найдена зависимость ${objectName}: $texturePackage.utx"
        }
    }
    if ($missingTexturePackages.Count -gt 0 -and
        (Get-Content -LiteralPath $props -Raw) -match "Material\s*=\s*None") {
        Remove-Item -LiteralPath (Join-Path $objectOut $package) -Recurse -Force
        Write-Host "Effect StaticMesh с материалами: $reference"
        Invoke-UModel -PackageRoot $meshPackages -Output $objectOut -Package $package `
            -ObjectName $objectName -ClassName "StaticMesh"
    }

    $propsText = Get-Content -LiteralPath $props -Raw
    $textureRefs = @([regex]::Matches($propsText,
        "Material\s*=\s*Texture'([^']+)'",
        [Text.RegularExpressions.RegexOptions]::IgnoreCase) |
        ForEach-Object { $_.Groups[1].Value })
    if ($customByMesh.ContainsKey($reference)) {
        $textureRefs += @($customByMesh[$reference].Keys)
    }
    $textureRefs = @($textureRefs | Sort-Object -Unique)
    foreach ($textureRef in $textureRefs) {
        $texturePackage = ""
        $textureName = $textureRef
        if ($textureRef.Contains('.')) {
            $textureParsed = Split-ObjectReference $textureRef
            $texturePackage = $textureParsed[0]
            $textureName = $textureParsed[1]
        }
        # High Elf has legacy aliases (Particles/Spark) whose texture objects are
        # loaded from LineageEffectsTextures. Prefer the package proven by UModel.
        if (Test-Path -LiteralPath $meshLog -PathType Leaf) {
            $loaded = [regex]::Match((Get-Content -LiteralPath $meshLog -Raw),
                "Loading Texture\s+" + [regex]::Escape($textureName) +
                "\s+from package\s+(\S+)",
                [Text.RegularExpressions.RegexOptions]::IgnoreCase)
            if ($loaded.Success) {
                $texturePackage = [IO.Path]::GetFileNameWithoutExtension($loaded.Groups[1].Value)
            }
        }
        $sourceTexture = $null
        foreach ($folder in @("Textures", "SysTextures")) {
            $candidate = Join-Path $ClientRoot "$folder\$texturePackage.utx"
            if (Test-Path -LiteralPath $candidate -PathType Leaf) {
                $sourceTexture = $candidate
                break
            }
        }
        if ($null -eq $sourceTexture) {
            throw "Не найден текстурный пакет для ${objectName}: $texturePackage.utx"
        }
        Copy-Item -LiteralPath $sourceTexture -Destination (Join-Path $texturePackages "$texturePackage.utx") -Force
        $png = Join-Path $objectOut "$texturePackage\Texture\$textureName.png"
        if (-not (Test-Path -LiteralPath $png -PathType Leaf)) {
            Write-Host "Effect material: $textureRef -> $objectName"
            Invoke-UModel -PackageRoot $texturePackages -Output $objectOut -Package $texturePackage `
                -ObjectName $textureName -ClassName "Texture" -Texture
        }
        if (-not (Test-Path -LiteralPath $png -PathType Leaf)) {
            throw "После экспорта отсутствует effect-текстура: $png"
        }
    }

    $target = Join-Path $tempMeshes $objectName
    if (Test-Path -LiteralPath $target) {
        Remove-Item -LiteralPath $target -Recurse -Force
    }
    Copy-Item -LiteralPath $objectOut -Destination $target -Recurse -Force
    Write-Host "Подготовлен импорт $reference ($kind); материалов: $($textureRefs.Count)."
}

Write-Host "Effect meshes подготовлены: $($unique.Count). Каталог: $tempMeshes"
