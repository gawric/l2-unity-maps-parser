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
