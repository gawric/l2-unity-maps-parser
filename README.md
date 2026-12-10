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

# Подробное руководство для разработчиков

## Общая схема

Перенос одного квадрата состоит из трёх этапов:

```text
UNR
  → Java-разбор и JSON
  → FBX / PNG / материалы / ресурсы эффектов через UModel и Blender
  → L2SquareBuilder в Unity
  → Assets/Resources/Scenes/<MapId>.unity
```

Одного JSON недостаточно для построения сцены. Если отсутствуют FBX, PNG или material table, Unity не сможет корректно восстановить карту. Исходный клиент используется только как источник данных: скрипты не изменяют его файлы.

## 1. Настройка путей

Никакой существующий файл редактировать не нужно. Следующий блок вставляется в PowerShell и задаёт переменные только для текущего окна:

```powershell
# Корень клона https://github.com/gawric/l2-unity-maps-parser
$Parser = "D:\work\l2-unity-maps-parser"

# Корень Unity-проекта: именно каталог l2-unity, внутри которого есть Assets.
$UnityProject = "D:\work\Unity-Client-for-L2J\l2-unity"

# Корень клиента High Elf: внутри есть Maps, Textures, StaticMeshes и system.
$ClientRoot = "D:\L2\Client"

$UModelExe = "D:\tools\UModel\umodel_64.exe"
$BlenderExe = "D:\tools\Blender\blender.exe"
$UnityExe = "C:\Program Files\Unity\Hub\Editor\6000.0.68f1\Editor\Unity.exe"
$JavaHome = "C:\Program Files\Java\jdk-17"

$MapId = "20_18"
$MapFile = Join-Path $ClientRoot "Maps\${MapId}_Classic.unr"
$MapOut = Join-Path $UnityProject "Assets\Resources\Data\Maps\$MapId"
```

После закрытия PowerShell эти переменные исчезают. Для нового окна блок нужно вставить заново. Персональные пути не следует вписывать в файлы репозитория.

Идентификатор карты не содержит расширение и суффикс `_Classic`:

```text
20_18_Classic.unr  → MapId = 20_18
Lobby01_Classic.unr → MapId = Lobby01
```

Каталог `Assets/Resources/Data/Maps/<MapId>` должен совпадать с полем `id` в `square.json`.

## 2. Только генерация JSON

Этот вариант нужен для разработки парсера или проверки данных. UModel, Blender и Unity при этом не запускаются:

```powershell
& "$Parser\tools\Build-Map-Json.ps1" `
  -MapFile $MapFile `
  -OutDir $MapOut `
  -ClientRoot $ClientRoot `
  -JavaHome $JavaHome `
  -UnityTextures "$UnityProject\Assets\Resources\Data\Textures"
```

Скрипт компилирует Java-читатели, при необходимости собирает `L2Engine.jar` через Gradle и записывает JSON в `$MapOut`.

Основные результаты:

```text
square.json                    — manifest и порядок частей карты
bsp-walls.json                 — BSP-стены
floors.json                    — BSP-полы
zone-environments.json         — ZoneInfo и BSP-дерево зон
static-meshes.json             — StaticMesh и movable-акторы
static-mesh-sun-masks.json     — исходные солнечные маски
static-mesh-vertices.json      — вершины исходных USX
terrain-quads.json             — геометрия Terrain
terrain-layers.json            — diffuse-слои и AlphaMap
terrain-shadows.json/.bin      — восемь исходных слотов теней
lights.json                    — Light и Corona
effects.json                   — Emitter и их параметры
```

Состав зависит от карты. Успешное завершение содержит:

```text
square=20_18 file=...\square.json
JSON export completed: ...
```

Проверить manifest:

```powershell
Get-Content "$MapOut\square.json"
```

Полезные параметры:

- `-SkipEffects` — не экспортировать Emitter;
- `-SkipEngineBuild` — пропустить engine, точные солнечные маски и USX-вершины;
- `-EngineJar <path>` — использовать уже собранный engine;
- `-GradleCommand <command>` — указать Gradle вручную.

`SkipEngineBuild` предназначен для диагностики, а не для полного переноса с солнечными масками.

## 3. Генерация JSON и всех ресурсов без Unity

Это рекомендуемый первый этап полного переноса. Он заново создаёт JSON, поэтому отдельно запускать `Build-Map-Json.ps1` перед ним необязательно:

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

Помимо JSON скрипт:

1. Находит уникальные StaticMesh в `static-meshes.json`.
2. Экспортирует USX через UModel и конвертирует PSKX в world-space FBX через Blender.
3. Читает исходные слоты материалов и создаёт `static-mesh-materials.json`.
4. Разрешает Diffuse, Shader, Texture, TexPanner, alpha, Specular и другие поддержанные каналы.
5. Экспортирует PNG для StaticMesh, BSP, Terrain и Corona.
6. Подготавливает PSK/PSKX, VertMesh VAT и материалы эффектов, если не задан `-SkipEffects`.

Основные каталоги Unity после этого этапа:

```text
Assets/Resources/Data/Maps/<MapId>/
Assets/Resources/Data/StaticMeshes/<package>/<assetMesh>.fbx
Assets/Resources/Data/Textures/<package>/<texture>.png
SourcePackages/L2ViewerExtract/Meshes/
```

Временные пакеты, PSKX, кеши и логи по умолчанию находятся в `$Parser/.work`. Этот каталог исключён из Git. Другой каталог задаётся параметром `-Workspace`.

## 4. Создание сцены Unity

Перед batch-запуском закройте Unity Editor, если этот проект уже открыт. JSON и все связанные ресурсы должны находиться в каталогах из предыдущего этапа.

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
  throw "Unity завершился с ошибкой $($process.ExitCode). См. $UnityLog"
}
```

`L2SquareBuilder` не читает UNR и не запускает UModel. Он читает `square.json`, последовательно вызывает обработчики `parts[]`, создаёт геометрию и сохраняет сцену:

```text
Assets/Resources/Scenes/<MapId>.unity
```

Сцена автоматически добавляется в Unity Build Settings.

## 5. Полный перенос одной командой

Если отдельный контроль ресурсов не нужен, весь pipeline запускается так:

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

Скрипт последовательно выполняет JSON → ресурсы → Unity scene и проверяет итоговый лог.

## 6. Проверка результата

В логе Unity должна быть строка:

```text
Square <MapId> built
```

Если у карты есть `staticMeshSunMasks`, дополнительно требуется:

```text
Sun masks applied=... unplaced=... missing=... noSource=... failed=0 ...
```

Если есть `terrainShadows`, должна быть подтверждающая строка с исходной сеткой:

```text
Terrain shadows slots=8 ...
```

Также следует искать в логе:

```text
error CS
Shader error in
Scripts have compiler errors
Exception
```

Успешный exit code подтверждает сборку, но не доказывает визуальное совпадение с клиентом. Финальную сцену нужно открыть в Unity и сравнить с оригиналом при одинаковом времени суток.

### Повторная генерация

`L2SquareBuilder` считает `.unity` генерируемым результатом. При повторной сборке он удаляет корневые объекты, не перечисленные в `build.json.preserve`. Ручные объекты нужно хранить отдельно или явно добавить в `preserve`.

---

# Главные файлы проекта

## l2-unity

Все пути ниже относительны к корню `l2-unity`.

### Входная точка и координаторы

| Файл | Назначение |
|---|---|
| `Assets/Editor/L2World/Square/L2SquareBuilder.cs` | Главная точка сборки. Читает `-l2Map`, открывает `square.json`, вызывает обработчики и сохраняет сцену. Batch entry point: `L2SquareBuilder.BuildFromArgs`. |
| `Assets/Editor/L2World/Square/L2SquareMesh.cs` | Размещение BSP-стен и полов, mesh и lightmap UV. |
| `Assets/Editor/L2World/Square/L2SquareActors.cs` | Создание StaticMesh/movable-акторов, transforms и материалов. |
| `Assets/Editor/L2World/Square/L2SquareZones.cs` | Перенос ZoneInfo и исходного BSP zone tree. |

### Terrain, свет и эффекты

| Файл | Назначение |
|---|---|
| `L2SquareTerrain.cs` в том же каталоге | Terrain G16, высоты и отверстия. |
| `L2SquareTerrainLayers.cs` | Diffuse-слои и AlphaMap ландшафта. |
| `L2SquareTerrainShadows.cs` | Исходные восемь слотов теней TerrainSector. |
| `L2SquareSunMasks.cs` | Перенос солнечных масок USX на вершины Unity Mesh. |
| `L2SquareLights.cs` | Исходные Light и видимые Corona. |
| `L2SquareEffects.cs` | Создание картовых Emitter по `effects.json`. |
| `L2SquareTextureAnimation.cs` | Подключение исходных текстурных анимаций. |

### Runtime-компоненты

| Файл | Назначение |
|---|---|
| `Assets/Scripts/Rendering/L2BspLightmapVariants.cs` | Выбор исходного BSP lightmap variant по времени суток. |
| `Assets/Scripts/Rendering/L2StaticMeshActorLight.cs` | Световые параметры StaticMesh-актора. |
| `Assets/Scripts/Rendering/L2StaticMeshLocalLighting.cs` | Пересчёт local-light vertex colors. |
| `Assets/Scripts/Rendering/L2StaticMeshVertexDatabase.cs` | Доступ к исходным USX-вершинам и соответствиям. |
| `Assets/Scripts/Rendering/L2MovableStaticMeshActor.cs` | Движение `L2MovableStaticMeshActor`. |
| `Assets/Scripts/Rendering/L2LegacyMovableStaticMeshActor.cs` | Движение старого `MovableStaticMeshActor`. |
| `Assets/Scripts/Rendering/L2SquareSunMask.cs` | Runtime-диагностика и применение данных солнечных масок. |
| `Assets/Scripts/Rendering/L2ZoneEnvironment.cs` | Выбор ZoneInfo камеры и внутренний туман. |
| `Assets/Scripts/Rendering/L2MapCorona.cs` | Billboard, цвет, fade и occlusion исходной Corona. |
| `Assets/Scripts/Rendering/L2MapEffectBootstrap.cs` | Runtime-подключение картовых эффектов. |
| `Assets/Scripts/Rendering/Sky/DayNightCycle.cs` | Смена времени суток и параметры солнца. |

### Шейдеры

Основные world-шейдеры находятся в:

```text
Assets/Resources/Data/Shaders/World/
```

Наиболее важные:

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

Общие вычисления находятся рядом в `L2Modulate2XLighting.hlsl`, `L2TerrainCommon.hlsl`, `L2TreeCommon.hlsl` и `L2WaterCommon.hlsl`.

## L2unpacker / l2-unity-maps-parser

Новый публичный репозиторий `l2-unity-maps-parser` содержит актуальную переносимую версию Java-кода и скриптов. В исходном `L2unpacker` основные Java-файлы имеют ту же структуру `SaveMap/src`.

### Точка входа и manifest

| Файл | Назначение |
|---|---|
| `SaveMap/src/savemap/square/Square.java` | CLI `Square <map.unr> <outDir> all ...`; разбирает аргументы и запускает экспорт. |
| `SaveMap/src/savemap/square/Catalog.java` | Список и порядок частей карты, создание `square.json`. |
| `SaveMap/src/savemap/square/Job.java` | Контекст одного экспорта: UNR, вывод, client system, textures и engine jar. |
| `SaveMap/src/savemap/square/Part.java` | Общий интерфейс части экспорта. |
| `SaveMap/src/savemap/square/Manifest.java` | Описание одной строки `parts[]` в manifest. |

### Читатели UNR и native-данных

| Файл | Назначение |
|---|---|
| `SaveMap/src/savemap/PackageCrypt.java` | Расшифровка/шифрование пакетов Lineage II. |
| `SaveMap/src/savemap/PackageReader.java` | Чтение таблиц Unreal Package и exports. |
| `SaveMap/src/savemap/MapPackage.java` | Модель прочитанного пакета. |
| `SaveMap/src/savemap/unr/UnrPropertyReader.java` | Tagged properties Unreal. |
| `SaveMap/src/savemap/unr/UnrDefaultsRegistry.java` | Tagged class defaults из `Core.u` и `Engine.u`. |
| `SaveMap/src/savemap/unr/UnrStaticMeshInstanceReader.java` | Native `StaticMeshInstance`, local lights и LightRecordsB. |
| `SaveMap/src/savemap/unr/UnrNative.java` | Безопасный native cursor и учёт прочитанных диапазонов. |
| `SaveMap/src/savemap/unr/UnrVertMeshReader.java` | Исходные VertMesh, кадры и VAT sidecar. |

### Части карты

| Файл | Назначение |
|---|---|
| `SaveMap/src/savemap/BspLightmap.java` | BSP surfaces, исходные Beast-lightmaps, стены, полы и zone environments. |
| `SaveMap/src/savemap/BspSurface.java` | Разбор BSP surface и материальных ссылок. |
| `SaveMap/src/savemap/square/StaticMeshes.java` | StaticMesh и movable-акторы, transforms, local lights и texture animations. |
| `SaveMap/src/savemap/square/SunMasks.java` | Точные солнечные маски LightRecordsB и вызов экспорта USX-вершин. |
| `SaveMap/src/savemap/square/TerrainShadows.java` | Чтение сохранённых окон интенсивности TerrainSector. |
| `SaveMap/src/savemap/square/SquareLights.java` | Свойства Light/Corona и исходные цвета. |
| `SaveMap/src/savemap/square/Effects.java` | Emitter, Sprite/Mesh/VertMeshEmitter и defaults. |
| `SaveMap/src/savemap/unr/UnrTextureAnimations.java` | AnimNext и ссылки кадров. |

### Terrain

```text
SaveMap/src/savemap/TerrainModel.java
SaveMap/src/savemap/TerrainLayers.java
SaveMap/src/savemap/TerrainQuads.java
SaveMap/src/savemap/HeightModel.java
```

Они читают TerrainInfo/TerrainSector, высоты, слои, маски и преобразование координат.

### Engine и PowerShell

| Файл | Назначение |
|---|---|
| `engine/src/main/java/l2unpacker/Main.java` | CLI собранного `L2Engine.jar`. |
| `engine/src/main/java/l2unpacker/PackageCommands.java` | Экспорт StaticMesh-вершин и остальные engine-команды. |
| `engine/build.gradle` | Maven-зависимости и ShadowJar. |
| `tools/Build-Map-Json.ps1` | Только UNR → JSON. |
| `tools/Export-Map.ps1` | Полный UNR → JSON → ресурсы → Unity scene. |
| `tools/Export-StaticMeshes.ps1` | USX → PSKX → world FBX. |
| `tools/Export-StaticMeshMaterials.ps1` | Material graph, слоты и текстуры StaticMesh. |
| `tools/Export-SquareTextures.ps1` | Текстуры BSP, Terrain и Corona. |
| `tools/Export-MapEffectMeshes.ps1` | Mesh и материалы картовых эффектов. |
| `tools/PskMaterialSlots.ps1` | Чтение исходных material indices из PSKX FACE. |
| `tools/blender/psk_to_fbx.py` | Параметры Blender-конвертации PSK/PSKX в FBX. |
| `tools/blender/io_import_scene_unreal_psa_psk_280.py` | Blender-импортёр PSK/PSKX. |
