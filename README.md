# L2 Unity Maps Parser

Source-only pipeline for importing Lineage II High Elf `.unr` maps into **l2-unity**. It supports both JSON-only export and the complete workflow: UNR parsing, UModel/Blender asset extraction and Unity scene generation through `L2SquareBuilder`.

No UModel binaries, client packages, maps, textures, meshes, jar files or Unity assets are stored in this repository.

## Requirements

- Windows PowerShell 5.1 or newer.
- JDK 17 or newer.
- Gradle 8 for the first `L2Engine.jar` build; subsequent runs reuse the local jar.
- A High Elf client with `Maps`, `Textures`, `SysTextures`, `StaticMeshes`, `Animations` and `system`.
- [UModel](https://www.gildor.org/en/projects/umodel) (`umodel_64.exe`) for USX/UTX extraction.
- Blender 3.6 for PSKX to FBX conversion.
- A current **l2-unity** project containing `Assets/Editor/L2World/Square/L2SquareBuilder.cs`.
- Unity matching that project when a scene is built (the current project uses `6000.0.68f1`).

All machine-specific locations are command-line parameters. Do not edit the scripts to set personal paths.

## Complete map export

```powershell
.\tools\Export-Map.ps1 `
  -MapId "20_18" `
  -UnityProject "D:\work\Unity-Client-for-L2J\l2-unity" `
  -ClientRoot "D:\L2\Client" `
  -UModelExe "D:\tools\UModel\umodel_64.exe" `
  -BlenderExe "D:\tools\Blender\blender.exe" `
  -UnityExe "C:\Program Files\Unity\Hub\Editor\6000.0.68f1\Editor\Unity.exe"
```

By default the input is `<ClientRoot>/Maps/<MapId>_Classic.unr`. Use `-MapFile <path>` to select another UNR. The manifest ID must match `MapId`: `20_18_Classic.unr` becomes `20_18`.

The command performs these stages:

1. Compile the Java readers and build `L2Engine.jar` when needed.
2. Export JSON into `Assets/Resources/Data/Maps/<MapId>`.
3. Extract StaticMeshes and convert them to world-space FBX.
4. Resolve material graphs and export required PNG files.
5. Export BSP, Terrain and Corona textures.
6. Prepare mesh/effect resources unless `-SkipEffects` is specified.
7. Run `L2SquareBuilder.BuildFromArgs` and save `Assets/Resources/Scenes/<MapId>.unity`.

Close Unity Editor before the batch scene build if it already has the project open.

Useful options:

- `-SkipUnityBuild` exports JSON and assets without launching Unity; `-UnityExe` is then unnecessary.
- `-SkipEffects` skips emitter data and effect assets.
- `-Workspace <path>` changes the temporary extraction/log directory. The default is `.work`, which is ignored by Git.
- `-JavaHome <path>` selects a JDK; otherwise `JAVA_HOME`/`PATH` is used.
- `-GradleCommand <command>` selects Gradle.
- `-AllowStaticMaterialFallback` explicitly permits documented static Diffuse fallbacks for unsupported composite materials.
- `-DefaultTexturePackage <name>` supplies a verified package only for BSP triangles that lack one.

## JSON only

```powershell
.\tools\Build-Map-Json.ps1 `
  -MapFile "D:\L2\Client\Maps\20_18_Classic.unr" `
  -OutDir ".\output\20_18" `
  -ClientRoot "D:\L2\Client"
```

Optional arguments:

- `-SkipEffects` skips emitter JSON.
- `-SkipEngineBuild` does not build/use `L2Engine.jar`; exact StaticMesh sun masks and USX vertices are skipped.
- `-EngineJar <path>` uses an existing engine build.
- `-UnityTextures <path>` points to Unity's extracted texture directory when available.

UModel and Blender are not used by this JSON-only command.

## Unity scene only

When JSON and all referenced assets already exist:

```powershell
& "C:\Program Files\Unity\Hub\Editor\6000.0.68f1\Editor\Unity.exe" `
  -batchmode `
  -projectPath "D:\work\Unity-Client-for-L2J\l2-unity" `
  -executeMethod L2SquareBuilder.BuildFromArgs `
  -l2Map 20_18 `
  -logFile "D:\work\20_18-unity.log" `
  -quit
```

The successful log contains `Square 20_18 built`. Maps with sun masks must also report `failed=0`; terrain maps report the imported eight-slot TerrainShadows data.

## Output contract

`square.json` is the manifest. Depending on map content and options, output includes `bsp-walls.json`, `floors.json`, `static-meshes.json`, `static-mesh-sun-masks.json`, `static-mesh-vertices.json`, terrain and light JSON, `terrain-shadows.bin`, and `effects.json`.

Coordinates and numeric values remain in Unreal units/space; the Unity importer performs the conversion. A JSON folder alone is not a complete scene: all referenced FBX, PNG and material data must also be present.

`L2SquareBuilder` treats the generated scene as reproducible output. On rebuild it removes roots not listed in `build.json.preserve`; do not keep unlisted manual changes in that scene.

---

# Detailed developer guide

## Overview

Importing one map square consists of three stages:

```text
UNR
  → Java parsing and JSON
  → FBX / PNG / materials / effect assets through UModel and Blender
  → L2SquareBuilder in Unity
  → Assets/Resources/Scenes/<MapId>.unity
```

JSON alone is not enough to build a scene. If FBX, PNG or material table data is missing, Unity cannot correctly reconstruct the map. The source client is used only as a data source: the scripts do not modify its files.

## 1. Configuring paths

You do not need to edit any existing file. Paste the following block into PowerShell to define variables for the current window only:

```powershell
# Root of the https://github.com/gawric/l2-unity-maps-parser clone
$Parser = "D:\work\l2-unity-maps-parser"

# Unity project root: the l2-unity directory itself, containing Assets.
$UnityProject = "D:\work\Unity-Client-for-L2J\l2-unity"

# High Elf client root: contains Maps, Textures, StaticMeshes and system.
$ClientRoot = "D:\L2\Client"

$UModelExe = "D:\tools\UModel\umodel_64.exe"
$BlenderExe = "D:\tools\Blender\blender.exe"
$UnityExe = "C:\Program Files\Unity\Hub\Editor\6000.0.68f1\Editor\Unity.exe"
$JavaHome = "C:\Program Files\Java\jdk-17"

$MapId = "20_18"
$MapFile = Join-Path $ClientRoot "Maps\${MapId}_Classic.unr"
$MapOut = Join-Path $UnityProject "Assets\Resources\Data\Maps\$MapId"
```

These variables disappear when PowerShell is closed. Paste the block again in each new window. Do not write personal paths into repository files.

The map ID contains neither the extension nor the `_Classic` suffix:

```text
20_18_Classic.unr  → MapId = 20_18
Lobby01_Classic.unr → MapId = Lobby01
```

The `Assets/Resources/Data/Maps/<MapId>` directory must match the `id` field in `square.json`.

## 2. JSON generation only

Use this option for parser development or data inspection. UModel, Blender and Unity are not launched:

```powershell
& "$Parser\tools\Build-Map-Json.ps1" `
  -MapFile $MapFile `
  -OutDir $MapOut `
  -ClientRoot $ClientRoot `
  -JavaHome $JavaHome `
  -UnityTextures "$UnityProject\Assets\Resources\Data\Textures"
```

The script compiles the Java readers, builds `L2Engine.jar` through Gradle when necessary, and writes JSON to `$MapOut`.

Main outputs:

```text
square.json                    — manifest and map part order
bsp-walls.json                 — BSP walls
floors.json                    — BSP floors
zone-environments.json         — ZoneInfo and the BSP zone tree
static-meshes.json             — StaticMesh and movable actors
static-mesh-sun-masks.json     — original sun masks
static-mesh-vertices.json      — original USX vertices
terrain-quads.json             — Terrain geometry
terrain-layers.json            — diffuse layers and AlphaMap
terrain-shadows.json/.bin      — eight original shadow slots
lights.json                    — Light and Corona
effects.json                   — Emitters and their parameters
```

The exact outputs depend on the map. Successful completion includes:

```text
square=20_18 file=...\square.json
JSON export completed: ...
```

Inspect the manifest:

```powershell
Get-Content "$MapOut\square.json"
```

Useful options:

- `-SkipEffects` — do not export Emitters;
- `-SkipEngineBuild` — skip the engine, exact sun masks and USX vertices;
- `-EngineJar <path>` — use an existing engine build;
- `-GradleCommand <command>` — specify Gradle manually.

`SkipEngineBuild` is intended for diagnostics, not for a complete import with sun masks.

## 3. Generating JSON and all assets without Unity

This is the recommended first stage of a complete import. It regenerates the JSON, so running `Build-Map-Json.ps1` separately beforehand is unnecessary:

```powershell
& "$Parser\tools\Export-Map.ps1" `
  -MapId $MapId `
  -MapFile $MapFile `
  -UnityProject $UnityProject `
  -ClientRoot $ClientRoot `
  -UModelExe $UModelExe `
  -BlenderExe $BlenderExe `
  -JavaHome $JavaHome `
  -SkipUnityBuild
```

In addition to JSON, the script:

1. Finds unique StaticMeshes in `static-meshes.json`.
2. Exports USX through UModel and converts PSKX to world-space FBX through Blender.
3. Reads original material slots and creates `static-mesh-materials.json`.
4. Resolves Diffuse, Shader, Texture, TexPanner, alpha, Specular and other supported channels.
5. Exports PNG files for StaticMesh, BSP, Terrain and Corona.
6. Prepares PSK/PSKX, VertMesh VAT and effect materials unless `-SkipEffects` is specified.

Main Unity directories after this stage:

```text
Assets/Resources/Data/Maps/<MapId>/
Assets/Resources/Data/StaticMeshes/<package>/<assetMesh>.fbx
Assets/Resources/Data/Textures/<package>/<texture>.png
SourcePackages/L2ViewerExtract/Meshes/
```

Temporary packages, PSKX files, caches and logs are stored in `$Parser/.work` by default. This directory is excluded from Git. Use `-Workspace` to select another directory.

## 4. Building the Unity scene

Close Unity Editor before the batch run if this project is already open. JSON and all referenced assets must be in the directories created during the previous stage.

```powershell
$UnityLog = Join-Path $Parser ".work\analysis\$MapId-unity.log"
New-Item -ItemType Directory -Force -Path (Split-Path $UnityLog) | Out-Null

$unityArgs = @(
  "-batchmode",
  "-projectPath", "`"$UnityProject`"",
  "-executeMethod", "L2SquareBuilder.BuildFromArgs",
  "-l2Map", $MapId,
  "-logFile", "`"$UnityLog`"",
  "-quit"
)

$process = Start-Process `
  -FilePath $UnityExe `
  -ArgumentList $unityArgs `
  -Wait `
  -PassThru

if ($process.ExitCode -ne 0) {
  throw "Unity exited with error $($process.ExitCode). See $UnityLog"
}
```

`L2SquareBuilder` does not read UNR or launch UModel. It reads `square.json`, calls the `parts[]` handlers in sequence, creates geometry and saves the scene:

```text
Assets/Resources/Scenes/<MapId>.unity
```

The scene is automatically added to Unity Build Settings.

## 5. Complete import with one command

If you do not need to inspect assets separately, run the entire pipeline as follows:

```powershell
& "$Parser\tools\Export-Map.ps1" `
  -MapId $MapId `
  -MapFile $MapFile `
  -UnityProject $UnityProject `
  -ClientRoot $ClientRoot `
  -UModelExe $UModelExe `
  -BlenderExe $BlenderExe `
  -UnityExe $UnityExe `
  -JavaHome $JavaHome
```

The script performs JSON → assets → Unity scene in sequence and checks the final log.

## 6. Verifying the result

The Unity log must contain:

```text
Square <MapId> built
```

If the map has `staticMeshSunMasks`, the log must also contain:

```text
Sun masks applied=... unplaced=... missing=... noSource=... failed=0 ...
```

If it has `terrainShadows`, there must be a confirmation line with the original grid:

```text
Terrain shadows slots=8 ...
```

Also search the log for:

```text
error CS
Shader error in
Scripts have compiler errors
Exception
```

A successful exit code confirms the build but does not prove a visual match with the client. Open the final scene in Unity and compare it with the original at the same time of day.

### Regeneration

`L2SquareBuilder` treats `.unity` as generated output. On rebuild it removes root objects not listed in `build.json.preserve`. Keep manually added objects separately or explicitly add them to `preserve`.

---

# Main project files

## l2-unity

All paths below are relative to the `l2-unity` root.

### Entry point and coordinators

| File | Purpose |
|---|---|
| `Assets/Editor/L2World/Square/L2SquareBuilder.cs` | Main build entry point. Reads `-l2Map`, opens `square.json`, invokes handlers and saves the scene. Batch entry point: `L2SquareBuilder.BuildFromArgs`. |
| `Assets/Editor/L2World/Square/L2SquareMesh.cs` | Placement of BSP walls and floors, meshes and lightmap UVs. |
| `Assets/Editor/L2World/Square/L2SquareActors.cs` | Creation of StaticMesh/movable actors, transforms and materials. |
| `Assets/Editor/L2World/Square/L2SquareZones.cs` | Import of ZoneInfo and the original BSP zone tree. |

### Terrain, lighting and effects

| File | Purpose |
|---|---|
| `L2SquareTerrain.cs` in the same directory | Terrain G16, heights and holes. |
| `L2SquareTerrainLayers.cs` | Landscape diffuse layers and AlphaMap. |
| `L2SquareTerrainShadows.cs` | Original eight TerrainSector shadow slots. |
| `L2SquareSunMasks.cs` | Transfer of USX sun masks to Unity Mesh vertices. |
| `L2SquareLights.cs` | Original Lights and visible Coronas. |
| `L2SquareEffects.cs` | Creation of map Emitters from `effects.json`. |
| `L2SquareTextureAnimation.cs` | Connection of original texture animations. |

### Runtime components

| File | Purpose |
|---|---|
| `Assets/Scripts/Rendering/L2BspLightmapVariants.cs` | Selection of the original BSP lightmap variant by time of day. |
| `Assets/Scripts/Rendering/L2StaticMeshActorLight.cs` | StaticMesh actor lighting parameters. |
| `Assets/Scripts/Rendering/L2StaticMeshLocalLighting.cs` | Recalculation of local-light vertex colors. |
| `Assets/Scripts/Rendering/L2StaticMeshVertexDatabase.cs` | Access to original USX vertices and mappings. |
| `Assets/Scripts/Rendering/L2MovableStaticMeshActor.cs` | Movement of `L2MovableStaticMeshActor`. |
| `Assets/Scripts/Rendering/L2LegacyMovableStaticMeshActor.cs` | Movement of the legacy `MovableStaticMeshActor`. |
| `Assets/Scripts/Rendering/L2SquareSunMask.cs` | Runtime diagnostics and application of sun-mask data. |
| `Assets/Scripts/Rendering/L2ZoneEnvironment.cs` | Camera ZoneInfo selection and interior fog. |
| `Assets/Scripts/Rendering/L2MapCorona.cs` | Billboard, color, fade and occlusion of the original Corona. |
| `Assets/Scripts/Rendering/L2MapEffectBootstrap.cs` | Runtime connection of map effects. |
| `Assets/Scripts/Rendering/Sky/DayNightCycle.cs` | Time-of-day changes and sun parameters. |

### Shaders

The main world shaders are located in:

```text
Assets/Resources/Data/Shaders/World/
```

The most important ones are:

```text
L2StaticMeshModulate2X.shader
L2StaticMeshUnlit.shader
L2TreeModulate2X.shader
L2TreeLeafModulate2X.shader
L2TerrainSplatModulate2X.shader
L2TerrainLayerModulate2X.shader
L2WaterModulate2X.shader
L2Corona.shader
```

Shared calculations are located nearby in `L2Modulate2XLighting.hlsl`, `L2TerrainCommon.hlsl`, `L2TreeCommon.hlsl` and `L2WaterCommon.hlsl`.

## L2unpacker / l2-unity-maps-parser

The new public `l2-unity-maps-parser` repository contains the current portable version of the Java code and scripts. In the original `L2unpacker`, the main Java files use the same `SaveMap/src` structure.

### Entry point and manifest

| File | Purpose |
|---|---|
| `SaveMap/src/savemap/square/Square.java` | CLI `Square <map.unr> <outDir> all ...`; parses arguments and starts the export. |
| `SaveMap/src/savemap/square/Catalog.java` | List and order of map parts, and creation of `square.json`. |
| `SaveMap/src/savemap/square/Job.java` | Context of a single export: UNR, output, client system, textures and engine jar. |
| `SaveMap/src/savemap/square/Part.java` | Common interface for an export part. |
| `SaveMap/src/savemap/square/Manifest.java` | Definition of one `parts[]` entry in the manifest. |

### UNR and native-data readers

| File | Purpose |
|---|---|
| `SaveMap/src/savemap/PackageCrypt.java` | Decryption/encryption of Lineage II packages. |
| `SaveMap/src/savemap/PackageReader.java` | Reading Unreal Package tables and exports. |
| `SaveMap/src/savemap/MapPackage.java` | Model of a parsed package. |
| `SaveMap/src/savemap/unr/UnrPropertyReader.java` | Unreal tagged properties. |
| `SaveMap/src/savemap/unr/UnrDefaultsRegistry.java` | Tagged class defaults from `Core.u` and `Engine.u`. |
| `SaveMap/src/savemap/unr/UnrStaticMeshInstanceReader.java` | Native `StaticMeshInstance`, local lights and LightRecordsB. |
| `SaveMap/src/savemap/unr/UnrNative.java` | Safe native cursor and tracking of consumed ranges. |
| `SaveMap/src/savemap/unr/UnrVertMeshReader.java` | Original VertMesh, frames and VAT sidecar. |

### Map parts

| File | Purpose |
|---|---|
| `SaveMap/src/savemap/BspLightmap.java` | BSP surfaces, original Beast lightmaps, walls, floors and zone environments. |
| `SaveMap/src/savemap/BspSurface.java` | Parsing BSP surfaces and material references. |
| `SaveMap/src/savemap/square/StaticMeshes.java` | StaticMesh and movable actors, transforms, local lights and texture animations. |
| `SaveMap/src/savemap/square/SunMasks.java` | Exact LightRecordsB sun masks and invocation of USX vertex export. |
| `SaveMap/src/savemap/square/TerrainShadows.java` | Reading saved TerrainSector intensity windows. |
| `SaveMap/src/savemap/square/SquareLights.java` | Light/Corona properties and original colors. |
| `SaveMap/src/savemap/square/Effects.java` | Emitter, Sprite/Mesh/VertMeshEmitter and defaults. |
| `SaveMap/src/savemap/unr/UnrTextureAnimations.java` | AnimNext and frame references. |

### Terrain

```text
SaveMap/src/savemap/TerrainModel.java
SaveMap/src/savemap/TerrainLayers.java
SaveMap/src/savemap/TerrainQuads.java
SaveMap/src/savemap/HeightModel.java
```

These files read TerrainInfo/TerrainSector, heights, layers, masks and coordinate conversion.

### Engine and PowerShell

| File | Purpose |
|---|---|
| `engine/src/main/java/l2unpacker/Main.java` | CLI of the built `L2Engine.jar`. |
| `engine/src/main/java/l2unpacker/PackageCommands.java` | StaticMesh vertex export and other engine commands. |
| `engine/build.gradle` | Maven dependencies and ShadowJar. |
| `tools/Build-Map-Json.ps1` | UNR → JSON only. |
| `tools/Export-Map.ps1` | Complete UNR → JSON → assets → Unity scene. |
| `tools/Export-StaticMeshes.ps1` | USX → PSKX → world FBX. |
| `tools/Export-StaticMeshMaterials.ps1` | StaticMesh material graph, slots and textures. |
| `tools/Export-SquareTextures.ps1` | BSP, Terrain and Corona textures. |
| `tools/Export-MapEffectMeshes.ps1` | Map effect meshes and materials. |
| `tools/PskMaterialSlots.ps1` | Reading original material indices from PSKX FACE. |
| `tools/blender/psk_to_fbx.py` | Blender PSK/PSKX-to-FBX conversion parameters. |
| `tools/blender/io_import_scene_unreal_psa_psk_280.py` | Blender PSK/PSKX importer. |
