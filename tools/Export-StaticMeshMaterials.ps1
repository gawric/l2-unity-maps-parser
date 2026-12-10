[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$StaticJson,
    [Parameter(Mandatory = $true)]
    [string]$MapOut,
    [Parameter(Mandatory = $true)]
    [string]$UnityProject,
    [Parameter(Mandatory = $true)]
    [string]$ClientRoot,
    [Parameter(Mandatory = $true)]
    [string]$UModelExe,
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$Workspace = "",
    [string]$CacheId = "map"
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
$MapOut = [IO.Path]::GetFullPath($MapOut)
$UModelExe = [IO.Path]::GetFullPath($UModelExe)

$umodel = $UModelExe
$packageRoot = Join-Path $Workspace "analysis\full-$CacheId-staticmesh-packages"
$extractRoot = Join-Path $Workspace "analysis\full-$CacheId-staticmesh-extract"
$textureExport = Join-Path $Workspace "analysis\full-$CacheId-staticmesh-textures"
$logRoot = Join-Path $Workspace "analysis\full-$CacheId-staticmesh-material-logs"
$sourceFile = Join-Path $Workspace "analysis\full-$CacheId-staticmesh-material-sources.json"
$utf8 = New-Object Text.UTF8Encoding($false)
$pskMaterialReader = Join-Path $PSScriptRoot "PskMaterialSlots.ps1"
if (-not (Test-Path -LiteralPath $pskMaterialReader -PathType Leaf)) {
    throw "Не найден читатель PSKX material slots: $pskMaterialReader"
}
. $pskMaterialReader
$saveMapSource = Join-Path $RepoRoot "SaveMap\src"
$aliasSource = Join-Path $saveMapSource "savemap\square\StaticMeshAliases.java"
$constantColorSource = Join-Path $saveMapSource "savemap\square\ConstantColors.java"
$modifierSource = Join-Path $saveMapSource "savemap\square\MaterialModifiers.java"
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
foreach ($required in @($StaticJson, $umodel, $aliasSource, $constantColorSource, $modifierSource)) {
    if (-not (Test-Path -LiteralPath $required -PathType Leaf)) {
        throw "Не найден файл: $required"
    }
}
foreach ($directory in @($MapOut, $packageRoot, $extractRoot, $textureExport, $logRoot, $aliasClasses)) {
    New-Item -ItemType Directory -Force -Path $directory | Out-Null
}
$previousErrorAction = $ErrorActionPreference
$ErrorActionPreference = "Continue"
& $javac -encoding UTF-8 -sourcepath $saveMapSource -d $aliasClasses $aliasSource $constantColorSource $modifierSource 2>&1 |
    ForEach-Object { Write-Host "$_" }
$aliasCompileExitCode = $LASTEXITCODE
$ErrorActionPreference = $previousErrorAction
if ($aliasCompileExitCode -ne 0) {
    throw "Не удалось скомпилировать StaticMeshAliases.java, ConstantColors.java и MaterialModifiers.java: $aliasCompileExitCode"
}

function Assert-AssetName {
    param([string]$Value, [string]$Kind)
    if ([string]::IsNullOrWhiteSpace($Value) -or $Value -notmatch '^[A-Za-z0-9_.-]+(?: +[A-Za-z0-9_.-]+)* *$') {
        throw "Небезопасное имя ${Kind}: '$Value'"
    }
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
    if ($null -eq $actor -or [string]::IsNullOrWhiteSpace([string]$actor.mesh)) {
        continue
    }
    # Collision-only StaticMeshes are never rendered and need no material graph.
    if ([string]$actor.renderKind -eq "collisionOnly") {
        continue
    }
    $package = [string]$actor.package
    $mesh = [string]$actor.mesh
    $assetMesh = [string]$actor.assetMesh
    if ([string]::IsNullOrWhiteSpace($assetMesh)) {
        $assetMesh = $mesh
    }
    $sourceMesh = [string]$actor.sourceMesh
    if ([string]::IsNullOrWhiteSpace($sourceMesh)) {
        $sourceMesh = "$package.$mesh"
    }
    Assert-AssetName $package "пакета"
    Assert-AssetName $mesh "меша"
    Assert-AssetName $assetMesh "ресурса меша"
    $key = "$package/$assetMesh"
    if (-not $unique.ContainsKey($key)) {
        $unique[$key] = [PSCustomObject]@{
            Package = $package
            Mesh = $assetMesh
            SourceMesh = $sourceMesh
            TextureAnimations = @($actor.textureAnimations)
        }
    }
}
$assets = @($unique.Values | Sort-Object Package, Mesh)
if ($assets.Count -eq 0) {
    throw "В $StaticJson нет StaticMesh."
}

function Test-AssetName {
    param([object]$Value)
    return $Value -is [string] -and $Value -match '^[A-Za-z0-9_.-]+(?: +[A-Za-z0-9_.-]+)* *$'
}

# Fallback key: StaticMesh package / material type / short material name.
# Actual UModel load records preserve consolidated High Elf package remapping;
# qualified props references are used only when no load record is available.
# Some High Elf USX packages embed legacy textures (for example elf_ruins):
# record the containing USX instead of requesting its obsolete qualified UTX.
# Older cache files can contain joined lists instead of scalar asset names.
$materialSources = @{}
$embeddedTexturePackages = @{}
$invalidMaterialSourceRows = 0
if (Test-Path -LiteralPath $sourceFile -PathType Leaf) {
    foreach ($row in @(Get-Content -LiteralPath $sourceFile -Raw | ConvertFrom-Json)) {
        if (-not (Test-AssetName $row.staticPackage) -or
            -not (Test-AssetName $row.type) -or
            -not (Test-AssetName $row.material) -or
            -not (Test-AssetName $row.texturePackage)) {
            $invalidMaterialSourceRows++
            continue
        }
        $key = "$($row.staticPackage)/$($row.type)/$($row.material)"
        $materialSources[$key] = $row.texturePackage
    }
}
if ($invalidMaterialSourceRows -gt 0) {
    Write-Warning "Пропущено повреждённых записей кэша материалов: $invalidMaterialSourceRows. Зависимости будут восстановлены из UModel-журналов."
}

function Register-MaterialLog {
    param([string]$StaticPackage, [string]$LogPath)
    if (-not (Test-Path -LiteralPath $LogPath -PathType Leaf)) {
        return
    }
    $text = [IO.File]::ReadAllText($LogPath)
    $matches = [regex]::Matches(
        $text,
        "WARNING: Import\((?<type>[A-Za-z0-9_]+)'(?<name>[^']+)'\): package (?<package>[A-Za-z0-9_.-]+) was not found")
    foreach ($match in $matches) {
        $type = $match.Groups["type"].Value
        $name = $match.Groups["name"].Value
        $name = $name.Substring($name.LastIndexOf('.') + 1)
        $package = $match.Groups["package"].Value
        $key = "$StaticPackage/$type/$name"
        if (-not $materialSources.ContainsKey($key)) {
            $materialSources[$key] = $package
        }
    }
    # A loaded UTX/USX produces no missing-package warning. Record the actual
    # load too, otherwise consolidated packages and embedded USX textures have
    # no material-source row and their obsolete qualified name wins incorrectly.
    $loads = [regex]::Matches(
        $text,
        "Loading (?<type>[A-Za-z0-9_]+) (?<name>[^\r\n]+?) from package (?<package>[A-Za-z0-9_.-]+)\.(?<format>utx|usx)")
    foreach ($match in $loads) {
        $type = $match.Groups["type"].Value
        if ($type -eq "StaticMesh") {
            continue
        }
        $name = $match.Groups["name"].Value
        $name = $name.Substring($name.LastIndexOf('.') + 1)
        $package = $match.Groups["package"].Value
        $key = "$StaticPackage/$type/$name"
        $materialSources[$key] = $package
        if ($match.Groups["format"].Value -eq "usx") {
            $embeddedTexturePackages[$package] = $true
        }
    }
}

function Save-MaterialSources {
    $rows = @()
    $invalidRows = 0
    foreach ($key in @($materialSources.Keys | Sort-Object)) {
        $parts = $key.Split('/')
        $texturePackage = $materialSources[$key]
        if ($parts.Count -ne 3 -or
            -not (Test-AssetName ($parts[0])) -or
            -not (Test-AssetName ($parts[1])) -or
            -not (Test-AssetName ($parts[2])) -or
            -not (Test-AssetName $texturePackage)) {
            $invalidRows++
            continue
        }
        $rows += [PSCustomObject]@{
            staticPackage = $parts[0]
            type = $parts[1]
            material = $parts[2]
            texturePackage = $texturePackage
        }
    }
    if ($invalidRows -gt 0) {
        Write-Warning "Повреждённые записи не сохранены в кэш материалов: $invalidRows."
    }
    $json = if ($rows.Count -eq 0) { "[]" } else { ConvertTo-Json -InputObject $rows -Depth 3 }
    [IO.File]::WriteAllText($sourceFile, $json, $utf8)
}

function Invoke-UModel {
    param([string]$Package, [string]$Output, [string]$LogPath, [switch]$Png)
    $arguments = @("-path=$packageRoot", "-out=$Output", "-game=l2", "-export")
    if ($Png) {
        $arguments += "-png"
    } else {
        $arguments += "-psk"
    }
    $arguments += $Package
    $previousErrorAction = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & $umodel @arguments 2>&1 | Tee-Object -FilePath $LogPath
    $exitCode = $LASTEXITCODE
    $ErrorActionPreference = $previousErrorAction
    if ($exitCode -ne 0) {
        throw "UModel завершился с ошибкой $exitCode для $Package. Лог: $LogPath"
    }
}

$textureSurfaceFlags = @{}
function Register-TextureSurfaceFlags {
    param([string]$Package)
    $log = Join-Path $logRoot "texture-$Package-dump.log"
    $previousErrorAction = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & $umodel "-path=$packageRoot" "-game=l2" "-dump" $Package 2>&1 |
        Tee-Object -FilePath $log | Out-Null
    $exitCode = $LASTEXITCODE
    $ErrorActionPreference = $previousErrorAction
    if ($exitCode -ne 0) {
        throw "UModel dump завершился с ошибкой $exitCode для $Package. Лог: $log"
    }
    $text = [IO.File]::ReadAllText($log)
    $rows = [regex]::Matches(
        $text,
        '(?ms)^ClassName: Texture ObjectName: (?<name>[^\r\n]+)\r?\n(?<body>.*?)(?=^ClassName: |\z)')
    foreach ($row in $rows) {
        $name = $row.Groups["name"].Value
        $body = $row.Groups["body"].Value
        $textureSurfaceFlags["$Package/$name"] = [PSCustomObject]@{
            alphaTexture = $body -match '(?m)^\s*bAlphaTexture = true\s*$'
            masked = $body -match '(?m)^\s*bMasked = true\s*$'
            twoSided = $body -match '(?m)^\s*bTwoSided = true\s*$'
        }
    }
    # UModel omits .props.txt for objects it cannot export (empty Combiner,
    # some Shader/TexOscillator), although -dump still contains authoritative
    # serialized properties. Restore only missing descriptions from that dump.
    $objects = [regex]::Matches(
        $text,
        '(?ms)^ClassName: (?<type>[A-Za-z0-9_]+) ObjectName: (?<name>[^\r\n]+)\r?\n(?<body>.*?)(?=^ClassName: |\z)')
    foreach ($object in $objects) {
        $type = $object.Groups["type"].Value.Trim()
        $name = $object.Groups["name"].Value
        if ($type -eq "Texture") {
            continue
        }
        Assert-AssetName $type "типа материала"
        Assert-AssetName $name "материала"
        $propsPath = Join-Path $textureExport "$Package\$type\$name.props.txt"
        if (-not (Test-Path -LiteralPath $propsPath -PathType Leaf)) {
            New-Item -ItemType Directory -Force -Path (Split-Path -Parent $propsPath) | Out-Null
            [IO.File]::WriteAllText($propsPath, $object.Groups["body"].Value)
        }
    }
    Write-Host "Флаги поверхности Texture: $Package, объектов $($rows.Count)."
}

$oldLogRoot = Join-Path $Workspace "analysis\full-$CacheId-staticmesh-logs"
foreach ($group in @($assets | Group-Object Package)) {
    $package = $group.Name
    $oldLog = Join-Path $oldLogRoot "umodel-$package.log"
    Register-MaterialLog $package $oldLog
    Write-UModelPackage $package
    $resolved = $false
    for ($attempt = 0; $attempt -lt 4 -and -not $resolved; $attempt++) {
        $log = Join-Path $logRoot "umesh-$package-$attempt.log"
        Write-Host "StaticMesh материалы: $package"
        Invoke-UModel $package $extractRoot $log
        Register-MaterialLog $package $log
        $missingPackages = @()
        foreach ($match in [regex]::Matches(
                [IO.File]::ReadAllText($log),
                'package (?<package>[A-Za-z0-9_.-]+) was not found')) {
            $missingPackages += $match.Groups["package"].Value
        }
        $missingPackages = @($missingPackages | Sort-Object -Unique)
        if ($missingPackages.Count -eq 0) {
            $resolved = $true
            break
        }
        foreach ($texturePackage in $missingPackages) {
            $source = Join-Path $ClientRoot "Textures\$texturePackage.utx"
            if (-not (Test-Path -LiteralPath $source -PathType Leaf)) {
                $source = Join-Path $ClientRoot "SysTextures\$texturePackage.utx"
            }
            if (-not (Test-Path -LiteralPath $source -PathType Leaf)) {
                throw "Для $package не найден текстурный пакет: $source"
            }
            Copy-Item -LiteralPath $source -Destination (Join-Path $packageRoot "$texturePackage.utx") -Force
            Write-Host "Подключён текстурный пакет: $texturePackage"
        }
    }
    if (-not $resolved) {
        throw "Не удалось разрешить текстурные зависимости StaticMesh-пакета $package"
    }
    if ($embeddedTexturePackages.ContainsKey($package)) {
        # The ordinary USX pass writes embedded bitmaps as TGA. Repeat only such
        # packages with PNG output into the material tree used by the resolver.
        Write-Host "Встроенные текстуры USX: $package"
        $embeddedLog = Join-Path $logRoot "embedded-$package.log"
        Invoke-UModel $package $textureExport $embeddedLog -Png
        Register-TextureSurfaceFlags $package
    }
}
Save-MaterialSources

$meshRows = @()
$requiredTexturePackages = @{}
foreach ($asset in $assets) {
    $package = $asset.Package
    $mesh = $asset.Mesh
    $props = Join-Path $extractRoot "$package\StaticMesh\$mesh.props.txt"
    if (-not (Test-Path -LiteralPath $props -PathType Leaf)) {
        throw "После UModel отсутствует описание материалов: $props"
    }
    $slots = @()
    $current = -1
    foreach ($line in [IO.File]::ReadAllLines($props)) {
        if ($line -match '^    Materials\[(?<index>\d+)\]') {
            $current = [int]$Matches["index"]
            while ($slots.Count -le $current) {
                $slots += $null
            }
            $slots[$current] = [PSCustomObject]@{
                material = ""
                type = ""
                materialPackage = ""
            }
            if ($line -match "Material\s*=\s*None") {
                $slots[$current] | Add-Member -NotePropertyName materialNone -NotePropertyValue $true
                $current = -1
                continue
            }
            # UModel may serialize a complete slot inline:
            # Materials[2] = { Material=Texture'DW_dam', EnableCollision=true }.
            # Do not skip that line before reading its Material reference.
        }
        if ($current -ge 0 -and
            $line -match "Material\s*=\s*(?<type>[A-Za-z0-9_]+)'(?<name>[^']+)'") {
            $type = $Matches["type"]
            $reference = $Matches["name"]
            $name = $reference.Substring($reference.LastIndexOf('.') + 1)
            Assert-AssetName $name "материала"
            $sourceKey = "$package/$type/$name"
            $packageEnd = $reference.IndexOf('.')
            if ($materialSources.ContainsKey($sourceKey)) {
                # Prefer the UTX/USX UModel actually loaded. High Elf can
                # consolidate legacy references or embed them in the mesh USX.
                $materialPackage = $materialSources[$sourceKey]
            } elseif ($packageEnd -gt 0) {
                # If no load record exists, preserve the qualified USX reference.
                $materialPackage = $reference.Substring(0, $packageEnd)
            } else {
                throw "Неизвестен исходный пакет материала $sourceKey (меш $package/$mesh)"
            }
            Assert-AssetName $materialPackage "пакета материала"
            $slots[$current] = [PSCustomObject]@{
                material = $name
                type = $type
                materialPackage = $materialPackage
            }
            if (-not $embeddedTexturePackages.ContainsKey($materialPackage)) {
                $requiredTexturePackages[$materialPackage] = $true
            }
            $current = -1
        }
    }
    $psk = Join-Path $extractRoot "$package\StaticMesh\$mesh.pskx"
    if (-not (Test-Path -LiteralPath $psk -PathType Leaf)) {
        throw "После UModel отсутствует PSKX для карты material slots: $psk"
    }
    $usage = Read-PskMaterialUsage -Path $psk -ExpectedMaterialCount $slots.Count
    $fbxSourceSlots = @($usage.SourceSlots)
    foreach ($sourceSlot in $fbxSourceSlots) {
        $slot = $slots[$sourceSlot]
        if ($null -eq $slot) {
            throw "Использованный материал $package/$mesh[$sourceSlot] не найден в props.txt"
        }
        if ([string]::IsNullOrWhiteSpace([string]$slot.material)) {
            $isExplicitNone = $null -ne $slot.PSObject.Properties["materialNone"] -and $slot.materialNone
            if (-not $isExplicitNone) {
                throw "Использованный материал $package/$mesh[$sourceSlot] не распознан в props.txt"
            }
        }
    }
    if ($fbxSourceSlots.Count -ne $slots.Count) {
        Write-Host "StaticMesh compact materials: $package/$mesh FBX=$($fbxSourceSlots.Count), USX=$($slots.Count), source=[$($fbxSourceSlots -join ',')]"
    }
    $meshRows += [PSCustomObject]@{
        package = $package
        mesh = $mesh
        sourceMesh = $asset.SourceMesh
        slots = @($slots)
        fbxSourceSlots = @($fbxSourceSlots)
        textureAnimations = @($asset.TextureAnimations)
    }
}

$rawShaderChannels = @{}
foreach ($texturePackage in @($requiredTexturePackages.Keys | Sort-Object)) {
    $packageFile = Join-Path $packageRoot "$texturePackage.utx"
    if (-not (Test-Path -LiteralPath $packageFile -PathType Leaf)) {
        $source = Join-Path $ClientRoot "Textures\$texturePackage.utx"
        if (-not (Test-Path -LiteralPath $source -PathType Leaf)) {
            $source = Join-Path $ClientRoot "SysTextures\$texturePackage.utx"
        }
        if (-not (Test-Path -LiteralPath $source -PathType Leaf)) {
            throw "Не найден UTX: $source"
        }
        Copy-Item -LiteralPath $source -Destination $packageFile -Force
    }
    Write-Host "Текстуры StaticMesh: $texturePackage"
    $log = Join-Path $logRoot "texture-$texturePackage.log"
    Invoke-UModel $texturePackage $textureExport $log -Png
    Register-TextureSurfaceFlags $texturePackage

    # UModel incorrectly writes Specular=None for FadeColor. Read the serialized
    # object references and modifier properties directly from the original UTX.
    $previousErrorAction = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $modifierJson = & $java -cp $aliasClasses savemap.square.MaterialModifiers $packageFile 2>&1
    $modifierExitCode = $LASTEXITCODE
    $ErrorActionPreference = $previousErrorAction
    if ($modifierExitCode -ne 0) {
        throw "Не удалось прочитать модификаторы ${texturePackage}: $($modifierJson -join ' ')"
    }
    $modifierText = $modifierJson -join [Environment]::NewLine
    [IO.File]::WriteAllText((Join-Path $logRoot "modifiers-$texturePackage.json"), $modifierText, $utf8)
    $modifierData = $modifierText | ConvertFrom-Json
    foreach ($shader in @($modifierData.shaders)) {
        $key = "$($modifierData.package)/$($shader.name)".ToLowerInvariant()
        $rawShaderChannels[$key] = $shader.channels
    }
}

# Resolve an unqualified or legacy-qualified reference through the UTX that
# UModel actually loaded for this StaticMesh package. Do not discard the
# qualifier and accidentally search for Water02 in the parent Shader package.
function Resolve-MaterialPackage {
    param(
        [string]$StaticPackage,
        [string]$Type,
        [string]$Reference,
        [string]$CurrentPackage
    )
    $shortName = $Reference.Substring($Reference.LastIndexOf('.') + 1)
    Assert-AssetName $shortName "материала"
    $sourceKey = "$StaticPackage/$Type/$shortName"
    if ($materialSources.ContainsKey($sourceKey)) {
        return [string]$materialSources[$sourceKey]
    }
    $packageEnd = $Reference.LastIndexOf('.')
    if ($packageEnd -gt 0) {
        $qualified = $Reference.Substring(0, $packageEnd)
        Assert-AssetName $qualified "пакета материала"
        return $qualified
    }
    Assert-AssetName $CurrentPackage "текущего пакета материала"
    return $CurrentPackage
}

function Get-RawShaderChannel {
    param([string]$Package, [string]$Name, [string]$Channel)
    $key = "$Package/$Name".ToLowerInvariant()
    if (-not $rawShaderChannels.ContainsKey($key)) {
        return $null
    }
    $property = $rawShaderChannels[$key].PSObject.Properties[$Channel]
    return $(if ($null -ne $property) { $property.Value } else { $null })
}

function Test-RawBitmapChain {
    param([object]$Descriptor, [int]$Depth = 0)
    if ($null -eq $Descriptor -or $Depth -gt 16) {
        return $false
    }
    if ($Descriptor.type -eq "Texture") {
        return $true
    }
    if ($Descriptor.type -eq "TexRotator" -or $Descriptor.type -eq "TexPanner") {
        return ($null -ne $Descriptor.material -and (Test-RawBitmapChain $Descriptor.material ($Depth + 1)))
    }
    return $false
}

function Resolve-RawBitmap {
    param(
        [string]$StaticPackage,
        [object]$Descriptor,
        [hashtable]$State,
        [int]$Depth = 0
    )
    if ($null -eq $Descriptor) {
        return $null
    }
    if ($Depth -gt 16) {
        throw "Слишком глубокая цепочка raw material: $($Descriptor.package)/$($Descriptor.name)"
    }
    if ($Descriptor.type -eq "TexRotator" -or $Descriptor.type -eq "TexPanner") {
        if ($Descriptor.type -eq "TexPanner") {
            if ($null -ne $State.panner) {
                throw "Несколько TexPanner в одном канале: $($State.panner.name), $($Descriptor.name)"
            }
            $State.panner = $Descriptor
        } else {
            $State.rotator = $Descriptor
        }
        if ($null -eq $Descriptor.material) {
            throw "У $($Descriptor.type) $($Descriptor.package)/$($Descriptor.name) нет Material"
        }
        return Resolve-RawBitmap $StaticPackage $Descriptor.material $State ($Depth + 1)
    }
    if ($Descriptor.type -ne "Texture") {
        throw "Канал $($Descriptor.package)/$($Descriptor.type)/$($Descriptor.name) не является bitmap, TexRotator или TexPanner"
    }
    $package = Resolve-MaterialPackage $StaticPackage "Texture" $Descriptor.name $Descriptor.package
    $flagsKey = "$package/$($Descriptor.name)"
    if (-not $textureSurfaceFlags.ContainsKey($flagsKey)) {
        # A Specular-only modifier can reference a package unused by Diffuse.
        # Export that dependency now, including authoritative Texture flags.
        $packageFile = Join-Path $packageRoot "$package.utx"
        if (-not (Test-Path -LiteralPath $packageFile -PathType Leaf)) {
            $source = Join-Path $ClientRoot "Textures\$package.utx"
            if (-not (Test-Path -LiteralPath $source -PathType Leaf)) {
                $source = Join-Path $ClientRoot "SysTextures\$package.utx"
            }
            if (-not (Test-Path -LiteralPath $source -PathType Leaf)) {
                throw "Для raw material $flagsKey не найден UTX: $source"
            }
            Copy-Item -LiteralPath $source -Destination $packageFile -Force
        }
        Write-Host "Дополнительный пакет модификатора: $package"
        Invoke-UModel $package $textureExport (Join-Path $logRoot "modifier-texture-$package.log") -Png
        Register-TextureSurfaceFlags $package
        $requiredTexturePackages[$package] = $true
    }
    return Resolve-MaterialGraph $StaticPackage $package "Texture" $Descriptor.name $State @{} ($Depth + 1)
}

function Read-MaterialReference {
    param([string]$Path, [string]$Property)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        return $null
    }
    $escaped = [regex]::Escape($Property)
    foreach ($line in [IO.File]::ReadAllLines($Path)) {
        if ($line -match "^\s*$escaped\s*=\s*(?<type>[A-Za-z0-9_]+)'(?<name>[^']+)'") {
            return [PSCustomObject]@{ Type = $Matches["type"]; Name = $Matches["name"] }
        }
    }
    return $null
}

function Read-ConstantOpacity {
    param([string]$StaticPackage, [string]$Reference, [string]$CurrentPackage)
    $package = Resolve-MaterialPackage $StaticPackage "ConstantColor" $Reference $CurrentPackage
    $name = $Reference.Substring($Reference.LastIndexOf('.') + 1)
    $packageFile = Join-Path $packageRoot "$package.utx"
    if (-not (Test-Path -LiteralPath $packageFile -PathType Leaf)) {
        throw "Для Opacity $Reference не найден пакет $packageFile"
    }
    $previousErrorAction = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $json = & $java -cp $aliasClasses savemap.square.ConstantColors $packageFile $name 2>&1
    $colorExitCode = $LASTEXITCODE
    $ErrorActionPreference = $previousErrorAction
    if ($colorExitCode -ne 0) {
        throw "Не удалось прочитать ConstantColor $package/$name`: $($json -join ' ')"
    }
    $data = ($json -join [Environment]::NewLine) | ConvertFrom-Json
    $color = @($data.colors)[0]
    if ($null -eq $color -or @($color.rgba).Count -ne 4) {
        throw "ConstantColor $package/$name не содержит четыре байта RGBA"
    }
    return [double]$color.rgba[3] / 255.0
}

function Resolve-MaterialGraph {
    param(
        [string]$StaticPackage,
        [string]$Package,
        [string]$Type,
        [string]$Name,
        [hashtable]$State,
        [hashtable]$Visited,
        [int]$Depth = 0
    )
    if ($Depth -gt 16) {
        throw "Слишком глубокая цепочка материала: $Package/$Type/$Name"
    }
    # UModel writes each object to <actual package>/<type>/<short name>.
    # Keep the qualifier only for package resolution, never in the file path.
    $Name = $Name.Substring($Name.LastIndexOf('.') + 1)
    Assert-AssetName $Name "материала"
    $visitKey = "$Package/$Type/$Name"
    if ($Visited.ContainsKey($visitKey)) {
        throw "Циклическая ссылка в материале: $visitKey"
    }
    $Visited[$visitKey] = $true
    try {
        if ($Type -eq "Texture") {
            $actualPackage = Resolve-MaterialPackage $StaticPackage $Type $Name $Package
            $shortName = $Name.Substring($Name.LastIndexOf('.') + 1)
            $flagsKey = "$actualPackage/$shortName"
            if (-not $textureSurfaceFlags.ContainsKey($flagsKey)) {
                throw "UModel dump не содержит Texture $flagsKey; нельзя угадать alpha-режим материала."
            }
            $flags = $textureSurfaceFlags[$flagsKey]
            return [PSCustomObject]@{
                Package = $actualPackage
                Name = $shortName
                AlphaTexture = $flags.alphaTexture
                Masked = $flags.masked
                TwoSided = $flags.twoSided
            }
        }
        if ($Depth -eq 0) {
            $State.rootType = $Type
        }
        $props = Join-Path $textureExport "$Package\$Type\$Name.props.txt"
        if ($Type -eq "Shader" -and $Depth -eq 0) {
            $State.rootShader = $visitKey
        }
        if ($Type -eq "Shader" -and $State.rootShader -eq $visitKey) {
            $text = [IO.File]::ReadAllText($props)
            $State.twoSided = $text -match '(?m)^TwoSided = true\s*$'
            $State.zWrite = $text -notmatch '(?m)^ZWrite = false\s*$'
            $State.modulateStaticLighting = $text -match '(?m)^ModulateStaticLighting2X = true\s*$'
            $State.performLightingOnSpecularPass = $text -match '(?m)^PerformLightingOnSpecularPass = true\s*$'
            $State.waterShader = $Name -match '(?i)water' -and -not $State.zWrite
            $outputMatch = [regex]::Match($text, '(?m)^OutputBlending = (?<kind>OB_[A-Za-z]+)')
            $State.outputBlending = if ($outputMatch.Success) { $outputMatch.Groups["kind"].Value } else { "OB_Normal" }
            $State.alphaTest = $text -match '(?m)^AlphaTest = true\s*$'
            $alphaRefMatch = [regex]::Match($text, '(?m)^AlphaRef = (?<value>\d+)\s*$')
            if ($State.alphaTest -and -not $alphaRefMatch.Success) {
                throw "У Shader $visitKey включён AlphaTest, но не экспортирован AlphaRef"
            }
            $State.alphaCutoff = if ($alphaRefMatch.Success) {
                [double]$alphaRefMatch.Groups["value"].Value / 255.0
            } else {
                0.5
            }
            $opacity = Read-MaterialReference $props "Opacity"
            $rawOpacity = Get-RawShaderChannel $Package $Name "Opacity"
            if ($null -ne $opacity -and $opacity.Type -eq "ConstantColor") {
                $State.opacity = Read-ConstantOpacity $StaticPackage $opacity.Name $Package
            }
            $State.unsupportedSelfIllumination = $false
            foreach ($channel in @("SelfIllumination", "SelfIlluminationMask", "Specular", "SpecularityMask")) {
                $rawReference = Get-RawShaderChannel $Package $Name $channel
                $reference = Read-MaterialReference $props $channel
                if ($null -eq $rawReference -and $null -eq $reference) {
                    $State[$channel] = $null
                    continue
                }
                if ($null -ne $rawReference -and $rawReference.type -eq "FadeColor" -and $channel -eq "Specular") {
                    $State.Specular = $null
                    $State.specularFade = $rawReference
                    continue
                }
                $nestedState = @{
                    panU = 0.0
                    panV = 0.0
                    panSource = ""
                    opacity = 1.0
                    twoSided = $false
                    zWrite = $true
                    waterShader = $false
                    modulateStaticLighting = $false
                }
                if ($null -ne $rawReference -and $rawReference.type -eq "Texture") {
                    $State[$channel] = Resolve-RawBitmap $StaticPackage $rawReference $nestedState ($Depth + 1)
                    continue
                }
                if ($null -ne $rawReference -and
                        ($rawReference.type -eq "TexRotator" -or $rawReference.type -eq "TexPanner") -and
                        ($channel -eq "Specular" -or $channel -eq "SpecularityMask")) {
                    # Specular can contain TexEnvMap, TexScaler, TexOscillator or
                    # external modifiers whose nested Material is unavailable. The Unity
                    # pass accepts bitmap/Panner/Rotator chains only; skip just this pass.
                    if (-not (Test-RawBitmapChain $rawReference)) {
                        $State[$channel] = $null
                        $unsupportedShaderChannels += "$Package/$Name $channel=unsupported $($rawReference.type)'$($rawReference.name)' chain"
                        continue
                    }
                    $State[$channel] = Resolve-RawBitmap $StaticPackage $rawReference $nestedState ($Depth + 1)
                    if ($null -ne $nestedState.panner -and $null -ne $nestedState.rotator) {
                        throw "Сочетание TexPanner и TexRotator в $Package/$Name $channel пока не поддержано"
                    }
                    if ($channel -eq "Specular") {
                        $State.specularRotator = $nestedState.rotator
                        $State.specularPanner = $nestedState.panner
                    } else {
                        $State.specularityMaskRotator = $nestedState.rotator
                        $State.specularityMaskPanner = $nestedState.panner
                    }
                    continue
                }
                # Never flatten unsupported modifiers into a static texture.
                if ($null -ne $rawReference) {
                    $reference = [PSCustomObject]@{ Type = $rawReference.type; Name = $rawReference.name }
                }
                if ($null -eq $reference -or $reference.Type -ne "Texture") {
                    $State[$channel] = $null
                    $unsupportedShaderChannels += "$Package/$Name $channel=$($reference.Type)'$($reference.Name)'"
                    if ($channel -eq "SelfIllumination" -or $channel -eq "SelfIlluminationMask") {
                        $State.unsupportedSelfIllumination = $true
                    }
                    continue
                }
                $nestedPackage = Resolve-MaterialPackage $StaticPackage $reference.Type $reference.Name $Package
                $State[$channel] = Resolve-MaterialGraph $StaticPackage $nestedPackage $reference.Type $reference.Name $nestedState @{} ($Depth + 1)
            }
            if ($null -ne $rawOpacity -and $rawOpacity.type -eq "TexRotator") {
                $nestedState = @{
                    panU = 0.0
                    panV = 0.0
                    panSource = ""
                    opacity = 1.0
                    twoSided = $false
                    zWrite = $true
                    waterShader = $false
                    modulateStaticLighting = $false
                }
                $State.opacityTexture = Resolve-RawBitmap $StaticPackage $rawOpacity $nestedState ($Depth + 1)
                $State.opacityRotator = $nestedState.rotator
            } elseif ($null -ne $opacity -and $opacity.Type -ne "ConstantColor") {
                $nestedPackage = Resolve-MaterialPackage $StaticPackage $opacity.Type $opacity.Name $Package
                $nestedState = @{
                    panU = 0.0
                    panV = 0.0
                    panSource = ""
                    opacity = 1.0
                    twoSided = $false
                    zWrite = $true
                    waterShader = $false
                    modulateStaticLighting = $false
                }
                $State.opacityTexture = Resolve-MaterialGraph $StaticPackage $nestedPackage $opacity.Type $opacity.Name $nestedState @{} ($Depth + 1)
            } else {
                $State.opacityTexture = $null
            }
            $State.unlit = -not $State.unsupportedSelfIllumination -and
                $null -ne $State.SelfIllumination -and $null -eq $State.SelfIlluminationMask
        }
        if ($Depth -eq 0 -and $Type -eq "FinalBlend") {
            $text = [IO.File]::ReadAllText($props)
            $State.twoSided = $text -match '(?m)^TwoSided = true\s*$'
            $State.zWrite = $text -notmatch '(?m)^ZWrite = false\s*$'
            $frameBlendMatch = [regex]::Match($text, '(?m)^FrameBufferBlending = (?<kind>FB_[A-Za-z]+)')
            $State.outputBlending = if ($frameBlendMatch.Success) { $frameBlendMatch.Groups["kind"].Value } else { "" }
            $State.alphaTest = $text -match '(?m)^AlphaTest = true\s*$'
            $alphaRefMatch = [regex]::Match($text, '(?m)^AlphaRef = (?<value>\d+)\s*$')
            if ($State.alphaTest -and -not $alphaRefMatch.Success) {
                throw "У FinalBlend $visitKey включён AlphaTest, но не экспортирован AlphaRef"
            }
            $State.alphaCutoff = if ($alphaRefMatch.Success) {
                [double]$alphaRefMatch.Groups["value"].Value / 255.0
            } else {
                0.5
            }
        }
        if ($Type -eq "TexPanner") {
            # A modifier chain is not a static Diffuse fallback: retain its original
            # rotation and speed for the existing L2 water shader in Unity.
            if (-not [string]::IsNullOrWhiteSpace([string]$State.panSource)) {
                throw "Несколько TexPanner в одной Diffuse-цепочке: $($State.panSource), $visitKey"
            }
            $text = [IO.File]::ReadAllText($props)
            $yawMatch = [regex]::Match($text, '(?m)^PanDirection = \{[^\r\n]*Yaw=(?<yaw>-?\d+)')
            $rateMatch = [regex]::Match($text, '(?m)^PanRate = (?<rate>[0-9.eE+-]+)\s*$')
            if (-not $yawMatch.Success -or -not $rateMatch.Success) {
                throw "У TexPanner $visitKey нет PanDirection/PanRate"
            }
            $yaw = [int]$yawMatch.Groups["yaw"].Value
            $rate = [double]::Parse($rateMatch.Groups["rate"].Value, [Globalization.CultureInfo]::InvariantCulture)
            $angle = $yaw * 2.0 * [Math]::PI / 65536.0
            $State.panU = -[Math]::Cos($angle) * $rate
            $State.panV = -[Math]::Sin($angle) * $rate
            $State.panSource = $visitKey
            $material = Read-MaterialReference $props "Material"
            if ($null -eq $material) {
                throw "У TexPanner $visitKey не найден Material"
            }
            $nestedPackage = Resolve-MaterialPackage $StaticPackage $material.Type $material.Name $Package
            return Resolve-MaterialGraph $StaticPackage $nestedPackage $material.Type $material.Name $State $Visited ($Depth + 1)
        }
        if ($Type -eq "Combiner" -and (Test-Path -LiteralPath $props -PathType Leaf)) {
            $combinerText = [IO.File]::ReadAllText($props)
            if ($combinerText -match '(?m)^\s*Material1\s*=\s*None\s*$' -and
                $combinerText -match '(?m)^\s*Material2\s*=\s*None\s*$' -and
                $combinerText -match '(?m)^\s*Mask\s*=\s*None\s*$') {
                return $null
            }
        }
        # OB_Invisible suppresses the Shader diffuse pass. Its Diffuse chain may
        # intentionally end at an empty TexEnvMap (for example waterfall foam),
        # while Opacity/Specular still describe the visible passes. Do not invent
        # a base bitmap for a pass that the original renderer does not draw.
        if ($Type -eq "Shader" -and $State.rootShader -eq $visitKey -and $State.outputBlending -eq "OB_Invisible") {
            return $null
        }
        $rawDiffuse = if ($Type -eq "Shader" -and $State.rootShader -eq $visitKey) {
            Get-RawShaderChannel $Package $Name "Diffuse"
        } else {
            $null
        }
        if ($null -ne $rawDiffuse -and $rawDiffuse.type -eq "TexRotator") {
            $State.diffuseRotator = $rawDiffuse
            return Resolve-RawBitmap $StaticPackage $rawDiffuse $State ($Depth + 1)
        }
        if ($null -ne $rawDiffuse -and ($rawDiffuse.type -eq "Texture" -or $rawDiffuse.type -eq "TexPanner")) {
            $nestedPackage = Resolve-MaterialPackage $StaticPackage $rawDiffuse.type $rawDiffuse.name $rawDiffuse.package
            return Resolve-MaterialGraph $StaticPackage $nestedPackage $rawDiffuse.type $rawDiffuse.name $State $Visited ($Depth + 1)
        }
        # FinalBlend stores its surface in Material, not Diffuse. Preserve the
        # serialized reference instead of relying on UModel's flattened .mat.
        $diffuse = Read-MaterialReference $props $(if ($Type -eq "FinalBlend") { "Material" } else { "Diffuse" })
        if ($null -ne $diffuse) {
            $nestedPackage = Resolve-MaterialPackage $StaticPackage $diffuse.Type $diffuse.Name $Package
            return Resolve-MaterialGraph $StaticPackage $nestedPackage $diffuse.Type $diffuse.Name $State $Visited ($Depth + 1)
        }
        if ((Test-Path -LiteralPath $props -PathType Leaf) -and
            [IO.File]::ReadAllText($props) -match '(?m)^\s*Diffuse\s*=\s*None\s*$') {
            return $null
        }
        # UModel flattens unsupported multi-stage materials into .mat. It is
        # useful for an ordinary bitmap, but never overrides a real TexPanner.
        $mat = Join-Path $textureExport "$Package\$Type\$Name.mat"
        if (Test-Path -LiteralPath $mat -PathType Leaf) {
            foreach ($line in [IO.File]::ReadAllLines($mat)) {
                if ($line -match '^\s*Diffuse\s*=\s*(?<name>[^\r\n]+)') {
                    $nestedName = $Matches["name"]
                    $nestedPackage = Resolve-MaterialPackage $StaticPackage "Texture" $nestedName $Package
                    $shortName = $nestedName.Substring($nestedName.LastIndexOf('.') + 1)
                    return [PSCustomObject]@{ Package = $nestedPackage; Name = $shortName }
                }
            }
        }
        throw "У материала $visitKey не найден Diffuse или Material"
    } finally {
        $Visited.Remove($visitKey)
    }
}

$missing = @()
$unsupportedWater = @()
$unsupportedShaderChannels = @()
$unsupportedSpecular = @()
$textureCount = 0
$waterCount = 0
$alphaCount = 0
foreach ($meshRow in $meshRows) {
    for ($slotIndex = 0; $slotIndex -lt $meshRow.slots.Count; $slotIndex++) {
        $slot = $meshRow.slots[$slotIndex]
        if ($null -eq $slot -or [string]::IsNullOrWhiteSpace($slot.material)) {
            continue
        }
        $slotAnimations = @($meshRow.textureAnimations | Where-Object { $_.SlotIndex -eq $slotIndex })
        $hasDiffuseAnimation = $slotAnimations.Count -gt 0
        $state = @{
            panU = 0.0
            panV = 0.0
            panSource = ""
            opacity = 1.0
            twoSided = $false
            zWrite = $true
            waterShader = $false
            modulateStaticLighting = $false
            performLightingOnSpecularPass = $false
            outputBlending = ""
            alphaTest = $false
            alphaCutoff = 0.5
            unlit = $false
            specularFade = $null
            diffuseRotator = $null
            opacityRotator = $null
            specularRotator = $null
            specularityMaskRotator = $null
            specularPanner = $null
            specularityMaskPanner = $null
        }
        $diffuse = Resolve-MaterialGraph $meshRow.package $slot.materialPackage $slot.type $slot.material $state @{}
        if (-not [string]::IsNullOrWhiteSpace([string]$state.rootShader) -and $null -ne $state.Specular -and
                $null -eq $state.SpecularityMask -and $null -eq $state.specularFade) {
            $unsupportedSpecular += "$($meshRow.package)/$($meshRow.mesh): $($slot.materialPackage)/$($slot.material) has bitmap Specular without SpecularityMask"
        }
        if ($state.waterShader -and [string]::IsNullOrWhiteSpace([string]$state.panSource) -and -not $hasDiffuseAnimation) {
            $unsupportedWater += "$($meshRow.package)/$($meshRow.mesh): $($slot.materialPackage)/$($slot.type)/$($slot.material)"
        }
        $water = $state.waterShader -and $state.modulateStaticLighting -and
            (-not [string]::IsNullOrWhiteSpace([string]$state.panSource) -or $hasDiffuseAnimation)
        $unlit = -not $water -and -not [string]::IsNullOrWhiteSpace([string]$state.rootShader) -and $state.unlit
        $baseTexture = if ($unlit) { $state.SelfIllumination } else { $diffuse }
        $directTexture = $null -ne $diffuse -and $slot.type -eq "Texture"
        $shaderAlphaClip = -not [string]::IsNullOrWhiteSpace([string]$state.rootShader) -and
            ($state.alphaTest -or $state.outputBlending -eq "OB_Masked")
        $finalBlend = $slot.type -eq "FinalBlend"
        $finalBlendAlphaClip = $finalBlend -and $state.alphaTest
        $finalBlendAlphaBlend = $finalBlend -and -not $finalBlendAlphaClip -and
            $state.outputBlending -eq "FB_AlphaBlend" -and
            $null -ne $diffuse -and $diffuse.AlphaTexture
        $alphaClip = ($directTexture -and $diffuse.Masked) -or $shaderAlphaClip -or $finalBlendAlphaClip
        $alphaBlend = -not $alphaClip -and -not $water -and
            (($directTexture -and $diffuse.AlphaTexture) -or $finalBlendAlphaBlend -or
            ($unlit -and $state.outputBlending -eq "OB_Normal" -and $null -ne $state.opacityTexture))
        $twoSided = if ($directTexture) { $diffuse.TwoSided } else { $state.twoSided }
        $renderKind = if ($water) { "water" } elseif ($unlit) { "staticMeshShaderUnlit" } elseif ($alphaBlend) { "staticMeshAlpha" } else { "staticMesh" }
        $actualZWrite = if ($directTexture -and $diffuse.Masked) { $true } elseif ($alphaBlend) { $false } else { $state.zWrite }
        # У UE2 нулевой AlphaRef в OB_Masked и FinalBlend.AlphaTest использует
        # стандартный двоичный порог 127, а не Unity clip(a - 0).
        $effectiveAlphaCutoff = if (($shaderAlphaClip -or $finalBlendAlphaClip) -and $state.alphaCutoff -le 0.0) {
            127.0 / 255.0
        } else {
            $state.alphaCutoff
        }
        $slot | Add-Member -NotePropertyName renderKind -NotePropertyValue $renderKind
        $slot | Add-Member -NotePropertyName panU -NotePropertyValue $state.panU
        $slot | Add-Member -NotePropertyName panV -NotePropertyValue $state.panV
        $slot | Add-Member -NotePropertyName opacity -NotePropertyValue $state.opacity
        $slot | Add-Member -NotePropertyName twoSided -NotePropertyValue $twoSided
        $slot | Add-Member -NotePropertyName zWrite -NotePropertyValue $actualZWrite
        $slot | Add-Member -NotePropertyName alphaClip -NotePropertyValue $alphaClip
        $slot | Add-Member -NotePropertyName alphaCutoff -NotePropertyValue $effectiveAlphaCutoff
        $slot | Add-Member -NotePropertyName alphaSource -NotePropertyValue $(if ($shaderAlphaClip) { "Shader.AlphaTest/OutputBlending+Opacity" } elseif ($finalBlendAlphaClip) { "FinalBlend.AlphaTest+Material" } elseif ($finalBlendAlphaBlend) { "FinalBlend.FrameBufferBlending+Material" } elseif ($directTexture) { "Texture.surfaceFlags" } elseif ($unlit) { "Shader.Opacity" } else { "" })
        $slot | Add-Member -NotePropertyName outputBlending -NotePropertyValue $state.outputBlending
        $slot | Add-Member -NotePropertyName unlit -NotePropertyValue $unlit
        $slot | Add-Member -NotePropertyName performLightingOnSpecularPass -NotePropertyValue $state.performLightingOnSpecularPass
        foreach ($channel in @(
                @{ State = "SelfIllumination"; Property = "selfIllumination" },
                @{ State = "SelfIlluminationMask"; Property = "selfIlluminationMask" },
                @{ State = "opacityTexture"; Property = "opacityTexture" },
                @{ State = "Specular"; Property = "specular" },
                @{ State = "SpecularityMask"; Property = "specularityMask" })) {
            $resolved = $state[$channel.State]
            $slot | Add-Member -NotePropertyName $channel.Property -NotePropertyValue $(if ($null -ne $resolved) { $resolved.Name } else { "" })
            $slot | Add-Member -NotePropertyName ($channel.Property + "Package") -NotePropertyValue $(if ($null -ne $resolved) { $resolved.Package } else { "" })
        }
        foreach ($property in @("specularFade", "diffuseRotator", "opacityRotator", "specularRotator", "specularityMaskRotator", "specularPanner", "specularityMaskPanner")) {
            $slot | Add-Member -NotePropertyName $property -NotePropertyValue $state[$property]
        }
        if ($water) {
            $waterCount++
            Write-Host ("Вода StaticMesh: {0}/{1} {2} -> {3}; panU={4:G9}, panV={5:G9}, opacity={6:G9}, twoSided={7}, zWrite={8}" -f
                $meshRow.package, $meshRow.mesh, $slot.material, $state.panSource,
                $state.panU, $state.panV, $state.opacity, $state.twoSided, $state.zWrite)
        }
        if ($alphaBlend) {
            $alphaCount++
            Write-Host ("Alpha StaticMesh: {0}/{1} {2}; twoSided={3}, ZWrite=false" -f
                $meshRow.package, $meshRow.mesh, $slot.material, $twoSided)
        }
        if ($null -eq $baseTexture) {
            $slot | Add-Member -NotePropertyName texturePackage -NotePropertyValue ""
            $slot | Add-Member -NotePropertyName texture -NotePropertyValue ""
            continue
        }
        $slot | Add-Member -NotePropertyName texturePackage -NotePropertyValue $baseTexture.Package
        $slot | Add-Member -NotePropertyName texture -NotePropertyValue $baseTexture.Name
        $resolvedTextures = @{}
        foreach ($resolved in @($baseTexture, $state.SelfIllumination, $state.SelfIlluminationMask,
                $state.opacityTexture, $state.Specular, $state.SpecularityMask)) {
            if ($null -ne $resolved) {
                $resolvedTextures["$($resolved.Package)/$($resolved.Name)"] = $resolved
            }
        }
        foreach ($animation in $slotAnimations) {
            foreach ($frameReference in @($animation.Frames)) {
                $reference = [string]$frameReference
                $packageEnd = $reference.LastIndexOf('.')
                if ($packageEnd -le 0 -or $packageEnd -ge $reference.Length - 1) {
                    throw "Некорректная ссылка кадра AnimNext '$reference' для $($meshRow.package)/$($meshRow.mesh)"
                }
                $framePackage = $reference.Substring(0, $packageEnd)
                $frameName = $reference.Substring($packageEnd + 1)
                $resolvedTextures["$framePackage/$frameName"] = [PSCustomObject]@{
                    Package = $framePackage
                    Name = $frameName
                }
            }
        }
        foreach ($resolved in @($resolvedTextures.Values)) {
            Assert-AssetName $resolved.Package "текстурного пакета"
            Assert-AssetName $resolved.Name "текстуры"
            $png = Join-Path $textureExport "$($resolved.Package)\Texture\$($resolved.Name).png"
            if (-not (Test-Path -LiteralPath $png -PathType Leaf)) {
                $missing += "$($meshRow.package)/$($meshRow.mesh): $($slot.material) -> $($resolved.Package)/$($resolved.Name).png"
                continue
            }
            $targetDir = Join-Path $UnityProject "Assets\Resources\Data\Textures\$($resolved.Package)"
            New-Item -ItemType Directory -Force -Path $targetDir | Out-Null
            Copy-Item -LiteralPath $png -Destination (Join-Path $targetDir "$($resolved.Name).png") -Force
            $textureCount++
        }
    }
}
if ($missing.Count -gt 0) {
    throw "После экспорта отсутствуют текстуры StaticMesh:`n$($missing -join [Environment]::NewLine)"
}
if ($unsupportedWater.Count -gt 0) {
    Write-Warning ("Многоступенчатые водные материалы пока используют обычную привязку текстуры и не считаются перенесённой анимацией:`n" +
        ($unsupportedWater -join [Environment]::NewLine))
}
$unsupportedShaderChannels = @($unsupportedShaderChannels | Sort-Object -Unique)
if ($unsupportedShaderChannels.Count -gt 0) {
    Write-Warning ("Непрямые SelfIllumination/Specular-каналы не преобразованы в статичные текстуры; прежний основной материал сохранён:`n" +
        ($unsupportedShaderChannels -join [Environment]::NewLine))
}
$unsupportedSpecular = @($unsupportedSpecular | Sort-Object -Unique)
if ($unsupportedSpecular.Count -gt 0) {
    Write-Warning ("Specular без прямой bitmap SpecularityMask не получил дополнительный проход:`n" +
        ($unsupportedSpecular -join [Environment]::NewLine))
}
Write-Host "StaticMesh с исходной анимацией TexPanner: $waterCount слотов."
Write-Host "StaticMesh с Texture.bAlphaTexture: $alphaCount прозрачных слотов."

$root = [PSCustomObject]@{
    format = 4
    kind = "staticMeshMaterials"
    meshes = $meshRows
}
$outFile = Join-Path $MapOut "static-mesh-materials.json"
[IO.File]::WriteAllText($outFile, (ConvertTo-Json -InputObject $root -Depth 8 -Compress), $utf8)
Write-Host "Материалы StaticMesh: мешей $($meshRows.Count), слотов с PNG $textureCount, UTX $($requiredTexturePackages.Count)."
foreach ($name in @("Oren_Darkelf_tree03", "O_DE_MT_obj02", "O_DE_inlet", "O_DE_MT_obj01")) {
    $row = @($meshRows | Where-Object { $_.mesh -eq $name })
    foreach ($meshRow in $row) {
        $textures = @($meshRow.slots | ForEach-Object {
            if ($null -ne $_ -and -not [string]::IsNullOrWhiteSpace($_.texture)) {
                "$($_.texturePackage)/$($_.texture)"
            }
        })
        Write-Host "Проверка ${name}: $($textures -join ', ')"
    }
}
Write-Host "Файл привязки материалов: $outFile"
