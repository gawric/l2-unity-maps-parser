function Read-PskMaterialUsage {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Path,
        [int]$ExpectedMaterialCount = -1
    )

    $bytes = [IO.File]::ReadAllBytes($Path)
    $offset = 0
    $materialNames = @()
    $used = @{}
    $faceChunks = 0

    while ($offset + 32 -le $bytes.Length) {
        $chunkId = [Text.Encoding]::ASCII.GetString($bytes, $offset, 20).TrimEnd([char]0)
        $dataSize = [BitConverter]::ToInt32($bytes, $offset + 24)
        $dataCount = [BitConverter]::ToInt32($bytes, $offset + 28)
        $offset += 32
        if ($dataSize -lt 0 -or $dataCount -lt 0) {
            throw "Отрицательный размер chunk $chunkId в $Path"
        }
        $payloadLength = [int64]$dataSize * [int64]$dataCount
        if ($offset + $payloadLength -gt $bytes.Length) {
            throw "Повреждён chunk $chunkId в $Path"
        }

        if ($chunkId -eq "MATT0000") {
            if ($dataSize -ne 88) {
                throw "Неожиданный размер MATT0000=$dataSize в $Path"
            }
            $materialNames = @()
            for ($i = 0; $i -lt $dataCount; $i++) {
                $rawName = [Text.Encoding]::UTF8.GetString($bytes, $offset + $i * $dataSize, 64)
                $materialNames += $rawName.Split([char]0)[0]
            }
        }
        elseif ($chunkId -eq "FACE0000" -or $chunkId -eq "FACE3200") {
            if ($dataSize -ne 12 -and $dataSize -ne 16) {
                throw "Неожиданный размер $chunkId=$dataSize в $Path"
            }
            $faceChunks++
            for ($i = 0; $i -lt $dataCount; $i++) {
                # VFace: three uint16/uint32 wedge indices are followed by
                # byte MatIndex at offset 6 in both the 12- and 16-byte forms.
                $materialIndex = [int]$bytes[$offset + $i * $dataSize + 6]
                $used[$materialIndex] = 1 + [int]($used[$materialIndex])
            }
        }
        $offset += [int]$payloadLength
    }

    if ($ExpectedMaterialCount -ge 0 -and $materialNames.Count -ne $ExpectedMaterialCount) {
        throw "PSKX materials=$($materialNames.Count), USX materials=${ExpectedMaterialCount}: $Path"
    }
    if ($faceChunks -eq 0) {
        throw "В PSKX нет FACE0000/FACE3200: $Path"
    }
    $sourceSlots = @($used.Keys | ForEach-Object { [int]$_ } | Sort-Object)
    foreach ($sourceSlot in $sourceSlots) {
        if ($sourceSlot -lt 0 -or $sourceSlot -ge $materialNames.Count) {
            throw "FACE ссылается на отсутствующий material ${sourceSlot}: $Path"
        }
    }
    $faceCounts = @($sourceSlots | ForEach-Object { [int]$used[$_] })

    [PSCustomObject]@{
        MaterialNames = @($materialNames)
        SourceSlots = @($sourceSlots)
        FaceCounts = @($faceCounts)
    }
}
