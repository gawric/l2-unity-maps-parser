[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$MapOut,
    [Parameter(Mandatory = $true)]
    [string]$MapId,
    [Parameter(Mandatory = $true)]
    [string]$UnityProject,
    [Parameter(Mandatory = $true)]
    [string]$ClientRoot,
    [Parameter(Mandatory = $true)]
    [string]$UModelExe,
    [string]$Workspace = "",
    [string]$DefaultTexturePackage = "",
    [switch]$AllowStaticMaterialFallback
)

$ErrorActionPreference = "Stop"
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
if ($MapId -notmatch '^[A-Za-z0-9_-]+$') {
    throw "Недопустимый MapId: '$MapId'"
}
if ([string]::IsNullOrWhiteSpace($Workspace)) {
    $Workspace = Join-Path $RepoRoot ".work"
}
$Workspace = [IO.Path]::GetFullPath($Workspace)
$UnityProject = [IO.Path]::GetFullPath($UnityProject)
$ClientRoot = [IO.Path]::GetFullPath($ClientRoot)
$MapOut = [IO.Path]::GetFullPath($MapOut)
$UModelExe = [IO.Path]::GetFullPath($UModelExe)
$umodel = $UModelExe
$packageRoot = Join-Path $Workspace "analysis\$MapId-texture-packages"
$textureExport = Join-Path $Workspace "analysis\$MapId-square-textures"
$logRoot = Join-Path $Workspace "analysis\$MapId-square-texture-logs"
$unityTextures = Join-Path $UnityProject "Assets\Resources\Data\Textures"
$assetPrefix = "Assets/Resources/Data/Textures/"
$references = @{}
$oceanAtlases = @{}

if (-not (Test-Path -LiteralPath $MapOut -PathType Container)) {
    throw "Не найден каталог JSON карты: $MapOut"
}
if (-not (Test-Path -LiteralPath $umodel -PathType Leaf)) {
    throw "Не найден UModel: $umodel"
}
foreach ($directory in @($packageRoot, $textureExport, $logRoot, $unityTextures)) {
    New-Item -ItemType Directory -Force -Path $directory | Out-Null
}

function Assert-AssetName {
    param([string]$Value, [string]$Kind)
    if ([string]::IsNullOrWhiteSpace($Value) -or $Value -notmatch '^[A-Za-z0-9_.-]+$') {
        throw "Небезопасное имя ${Kind}: '$Value'"
    }
}

function Add-TextureReference {
    param([string]$Package, [string]$Name)
    Assert-AssetName $Package "текстурного пакета"
    Assert-AssetName $Name "текстуры"
    $key = "$Package/$Name"
    if (-not $references.ContainsKey($key)) {
        $references[$key] = [PSCustomObject]@{
            package = $Package
            texture = $Name
        }
    }
}

function Add-UnityTexturePath {
    param([string]$Path, [string]$Role)
    if ([string]::IsNullOrWhiteSpace($Path)) {
        throw "Пустая ссылка на $Role в terrain-layers.json"
    }
    if (-not $Path.StartsWith($assetPrefix, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Неожиданный путь ${Role}: $Path"
    }
    $relative = $Path.Substring($assetPrefix.Length).Replace("\", "/")
    $parts = $relative.Split('/')
    if ($parts.Count -ne 2) {
        throw "Ожидался путь <пакет>/<текстура>.png, получено: $Path"
    }
    if (-not $parts[1].EndsWith(".png", [StringComparison]::OrdinalIgnoreCase)) {
        throw "Ожидался PNG, получено: $Path"
    }
    $name = [IO.Path]::GetFileNameWithoutExtension($parts[1])
    Add-TextureReference $parts[0] $name
}

foreach ($name in @("bsp-walls.json", "floors.json")) {
    $path = Join-Path $MapOut $name
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "Не найдена часть BSP: $path"
    }
    $file = Get-Content -LiteralPath $path -Raw | ConvertFrom-Json
    foreach ($triangle in @($file.triangles)) {
        if ($null -eq $triangle) {
            continue
        }
        $package = [string]$triangle.texturePackage
        if ([string]::IsNullOrWhiteSpace($package)) {
            $package = $DefaultTexturePackage
        }
        if ([string]::IsNullOrWhiteSpace($package)) {
            throw "У BSP-текстуры '$($triangle.texture)' нет пакета. Укажите -DefaultTexturePackage только после проверки источника."
        }
        Add-TextureReference $package ([string]$triangle.texture)
    }
    foreach ($water in @($file.waterMaterials)) {
        if ($null -eq $water) {
            continue
        }
        if ([string]$water.renderKind -ne "bspOcean") {
            throw "Неподдерживаемый BSP water renderKind '$($water.renderKind)' в $path"
        }
        Add-TextureReference ([string]$water.baseTexturePackage) ([string]$water.baseTexture)
        foreach ($frame in @($water.oceanFrames)) {
            $reference = [string]$frame
            $separator = $reference.LastIndexOf('.')
            if ($separator -le 0 -or $separator -eq $reference.Length - 1) {
                throw "Некорректная ссылка на кадр океана '$reference' в $path"
            }
            Add-TextureReference $reference.Substring(0, $separator) $reference.Substring($separator + 1)
        }
        $atlas = ([string]$water.oceanAtlas).Replace("\", "/")
        $atlasParts = $atlas.Split('/')
        if ($atlasParts.Count -ne 3 -or -not $atlas.EndsWith("/ocean_atlas.png", [StringComparison]::OrdinalIgnoreCase)) {
            throw "Некорректный путь океанского атласа '$atlas' в $path"
        }
        Assert-AssetName $atlasParts[0] "пакета океанского атласа"
        Assert-AssetName $atlasParts[1] "набора океанского атласа"
        $oceanAtlases[$atlas] = $true
    }
}

$terrainPath = Join-Path $MapOut "terrain-layers.json"
if (-not (Test-Path -LiteralPath $terrainPath -PathType Leaf)) {
    throw "Не найдены слои Terrain: $terrainPath"
}
$terrain = Get-Content -LiteralPath $terrainPath -Raw | ConvertFrom-Json
foreach ($layer in @($terrain.layers)) {
    if ($null -eq $layer) {
        continue
    }
    Add-UnityTexturePath ([string]$layer.texture) "diffuse-текстуры Terrain"
    if ([int]$layer.index -gt 0) {
        Add-UnityTexturePath ([string]$layer.mask) "AlphaMap Terrain"
    }
}

# Light CoronaSkin is a full Texture reference: <package>.<texture>.
# It is not referenced by BSP/Terrain, so collect it explicitly before UModel export.
$lightsPath = Join-Path $MapOut "lights.json"
if (Test-Path -LiteralPath $lightsPath -PathType Leaf) {
    $lights = Get-Content -LiteralPath $lightsPath -Raw | ConvertFrom-Json
    foreach ($light in @($lights.lights)) {
        if ($null -eq $light -or -not $light.corona) {
            continue
        }
        $skin = [string]$light.coronaSkin
        if ([string]::IsNullOrWhiteSpace($skin)) {
            continue
        }
        $packageSeparator = $skin.IndexOf('.')
        $textureSeparator = $skin.LastIndexOf('.')
        if ($packageSeparator -le 0 -or
            $textureSeparator -le 0 -or
            $textureSeparator -eq $skin.Length - 1) {
            throw "Некорректная ссылка CoronaSkin '$skin' в $lightsPath"
        }
        Add-TextureReference `
            $skin.Substring(0, $packageSeparator) `
            $skin.Substring($textureSeparator + 1)
    }
}

if ($references.Count -eq 0) {
    throw "В $MapOut нет ни одной текстуры BSP или Terrain."
}

function Find-ClientTexturePackage {
    param([string]$Package)
    foreach ($folder in @("Textures", "SysTextures")) {
        $candidate = Join-Path $ClientRoot "$folder\$Package.utx"
        if (Test-Path -LiteralPath $candidate -PathType Leaf) {
            return $candidate
        }
    }
    # Engine.DefaultTexture and other built-in resources live in system/*.u,
    # not in a standalone UTX. UModel exports their Texture objects directly.
    $candidate = Join-Path $ClientRoot "system\$Package.u"
    if (Test-Path -LiteralPath $candidate -PathType Leaf) {
        return $candidate
    }
    throw "Не найден пакет текстур: $Package.utx в Textures/SysTextures или $Package.u в system"
}

$packages = @($references.Values | ForEach-Object { $_.package } | Sort-Object -Unique)
foreach ($package in $packages) {
    $source = Find-ClientTexturePackage $package
    Copy-Item -LiteralPath $source -Destination (Join-Path $packageRoot ([IO.Path]::GetFileName($source))) -Force
    $log = Join-Path $logRoot "$package.log"
    Write-Host "UModel BSP/Terrain: $package"
    $previousErrorAction = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & $umodel "-path=$packageRoot" "-out=$textureExport" "-game=l2" "-export" "-png" $package 2>&1 |
        Tee-Object -FilePath $log
    $umodelExitCode = $LASTEXITCODE
    $ErrorActionPreference = $previousErrorAction
    if ($umodelExitCode -ne 0) {
        throw "UModel завершился с ошибкой $umodelExitCode для $package. Лог: $log"
    }
    $pngDir = Join-Path $textureExport "$package\Texture"
    $targetDir = Join-Path $unityTextures $package
    New-Item -ItemType Directory -Force -Path $targetDir | Out-Null
    if (Test-Path -LiteralPath $pngDir -PathType Container) {
        foreach ($png in Get-ChildItem -LiteralPath $pngDir -Filter "*.png" -File) {
            Copy-Item -LiteralPath $png.FullName -Destination (Join-Path $targetDir $png.Name) -Force
        }
    }
}

$materialFallbacks = @()
if ($AllowStaticMaterialFallback) {
    foreach ($reference in @($references.Values | Sort-Object package, texture)) {
        $target = Join-Path $unityTextures "$($reference.package)\$($reference.texture).png"
        if (Test-Path -LiteralPath $target -PathType Leaf) {
            continue
        }
        $packageDir = Join-Path $textureExport $reference.package
        $propsFiles = @(Get-ChildItem -LiteralPath $packageDir -Recurse -File -Filter "$($reference.texture).props.txt")
        if ($propsFiles.Count -ne 1) {
            throw "Для $($reference.package)/$($reference.texture) найдено описаний материала: $($propsFiles.Count), ожидалось одно."
        }
        $propsFile = $propsFiles[0]
        $matFile = Join-Path $propsFile.DirectoryName "$($reference.texture).mat"
        if (-not (Test-Path -LiteralPath $matFile -PathType Leaf)) {
            throw "У составного материала нет UModel .mat: $matFile"
        }
        $diffuse = $null
        foreach ($line in [IO.File]::ReadAllLines($matFile)) {
            if ($line -match '^\s*Diffuse\s*=\s*(?<name>[A-Za-z0-9_.-]+)\s*$') {
                $diffuse = $Matches["name"]
                break
            }
        }
        if ([string]::IsNullOrWhiteSpace($diffuse)) {
            throw "В $matFile нет статического Diffuse; материал нельзя перенести fallback-копией."
        }
        $source = Join-Path $textureExport "$($reference.package)\Texture\$diffuse.png"
        if (-not (Test-Path -LiteralPath $source -PathType Leaf)) {
            $source = Join-Path $unityTextures "$($reference.package)\$diffuse.png"
        }
        if (-not (Test-Path -LiteralPath $source -PathType Leaf)) {
            throw "Для $($reference.package)/$($reference.texture) не найден Diffuse PNG: $diffuse"
        }
        Copy-Item -LiteralPath $source -Destination $target -Force
        $materialFallbacks += [PSCustomObject]@{
            package = $reference.package
            material = $reference.texture
            materialType = $propsFile.Directory.Name
            diffuse = $diffuse
            limitation = "Static UModel Diffuse only; other inputs, transforms and animation are not baked"
        }
        Write-Warning "Статический fallback $($reference.package)/$($reference.texture) -> $diffuse.png; модификаторы и анимация не запечены."
    }
}

$missing = @()
foreach ($reference in @($references.Values | Sort-Object package, texture)) {
    $png = Join-Path $unityTextures "$($reference.package)\$($reference.texture).png"
    if (-not (Test-Path -LiteralPath $png -PathType Leaf)) {
        $missing += "$($reference.package)/$($reference.texture).png"
    }
}
foreach ($atlas in @($oceanAtlases.Keys | Sort-Object)) {
    $png = Join-Path $unityTextures $atlas.Replace("/", "\")
    if (-not (Test-Path -LiteralPath $png -PathType Leaf)) {
        $missing += $atlas
    }
}
if ($missing.Count -gt 0) {
    throw "После экспорта отсутствуют текстуры BSP/Terrain:`n$($missing -join [Environment]::NewLine)"
}

$validation = [PSCustomObject]@{
    ok = $true
    map = $MapId
    packages = @($packages)
    textureCount = $references.Count
    oceanAtlases = @($oceanAtlases.Keys | Sort-Object)
    staticMaterialFallbackCount = $materialFallbacks.Count
    materialFallbacks = @($materialFallbacks)
    missing = @()
    textures = @($references.Values | Sort-Object package, texture)
}
$validationPath = Join-Path $Workspace "analysis\$MapId-square-texture-validation.json"
$utf8 = New-Object Text.UTF8Encoding($false)
[IO.File]::WriteAllText($validationPath, (ConvertTo-Json -InputObject $validation -Depth 5), $utf8)
Write-Host "Текстуры BSP/Terrain проверены: $($references.Count), пакетов: $($packages.Count), статических fallback: $($materialFallbacks.Count)."
Write-Host "Отчёт: $validationPath"
