# L2 Unity Maps Parser

Java source code for reading Lineage II High Elf `.unr` maps and generating the JSON consumed by **l2-unity**. It exports BSP geometry, floors, terrain, lights, static meshes (including movable actors), original sun masks/shadows, texture animations and emitter parameters. No Unity Editor or game client is launched by this repository.

## Requirements

- JDK 17 or newer.
- Gradle 8 to build `L2Engine.jar` on the first run. After that, the generated jar is reused locally.
- A High Elf client with `Maps`, `system/Core.u` and `system/Engine.u`.
- [UModel](https://www.gildor.org/en/projects/umodel) is required by the wider Unity asset pipeline to extract FBX/textures. It is **not included** here and is not needed by the JSON reader itself.

The repository contains source code only: no UModel binaries, client packages, maps, textures, meshes, jar files or Unity assets.

## Build and export

PowerShell:

```powershell
.\tools\Build-Map-Json.ps1 `
  -MapFile "D:\L2\Client\Maps\20_18_Classic.unr" `
  -OutDir ".\output\20_18" `
  -ClientRoot "D:\L2\Client"
```

Set `JAVA_HOME` if JDK is not on `PATH`. Optional arguments:

- `-SkipEffects` skips emitter JSON.
- `-SkipEngineBuild` does not build/use `L2Engine.jar`; exact StaticMesh sun masks and USX vertices are then skipped.
- `-EngineJar <path>` uses an existing engine build.
- `-UnityTextures <path>` points to Unity's extracted texture directory when available.

Direct Java invocation is also supported:

```text
java -cp SaveMap/out savemap.square.Square map.unr outDir all --system client/system --engine engine/build/libs/L2Engine.jar
```

## Output

`square.json` is the manifest for the generated parts. Depending on map content and options, the output includes `bsp-walls.json`, `floors.json`, `static-meshes.json`, `static-mesh-sun-masks.json`, `static-mesh-vertices.json`, terrain and light JSON, `terrain-shadows.bin`, and `effects.json`.

Coordinates and numeric values remain in Unreal units/space; the Unity importer performs the conversion. Pass the resulting output folder to the corresponding l2-unity map generator together with assets extracted separately by UModel.
