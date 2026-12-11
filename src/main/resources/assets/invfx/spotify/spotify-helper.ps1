# InvFX Spotify helper.
# Reads the Spotify desktop app through Windows' media controls (the same info as the volume
# flyout), prints one JSON line about every 250 ms and runs commands from stdin:
# toggle | next | prev. Exits when stdin closes (the game quit).
param([string]$CoverDir)

$ErrorActionPreference = 'Continue'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
Add-Type -AssemblyName System.Runtime.WindowsRuntime

$asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
})[0]

function Await($op, [Type]$type) {
    if ($null -eq $op) { return $null }
    $task = $asTask.MakeGenericMethod($type).Invoke($null, @($op))
    $null = $task.Wait(5000)
    if ($task.IsCompleted -and -not $task.IsFaulted) { return $task.Result }
    return $null
}

$null = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType = WindowsRuntime]
$null = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties, Windows.Media.Control, ContentType = WindowsRuntime]
$null = [Windows.Storage.Streams.IRandomAccessStreamWithContentType, Windows.Storage.Streams, ContentType = WindowsRuntime]
$null = [Windows.Storage.Streams.DataReader, Windows.Storage.Streams, ContentType = WindowsRuntime]
$null = [Windows.Storage.Streams.InputStreamOptions, Windows.Storage.Streams, ContentType = WindowsRuntime]
$null = [Windows.Storage.Streams.IInputStream, Windows.Storage.Streams, ContentType = WindowsRuntime]

$mgr = Await ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]::RequestAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager])
if ($null -eq $mgr) {
    [Console]::Out.WriteLine('{"error":"Windows media controls are unavailable"}')
    [Console]::Out.Flush()
    exit 1
}

$stdin = New-Object System.IO.StreamReader([Console]::OpenStandardInput())
$pending = $stdin.ReadLineAsync()
$lastKey = $null
$coverN = 0
$coverPath = ''
$coverTries = 0
$coverWait = 0
New-Item -ItemType Directory -Force -Path $CoverDir | Out-Null

# The thumbnail stream arrives as a bare System.__ComObject: PowerShell can't see its interface
# methods, so the WinRT calls go through reflection (which casts to the interface for us).
$IInputStream = [Windows.Storage.Streams.IInputStream]

function Read-Thumb($ras) {
    # 1) .NET stream bridge: WindowsRuntimeStreamExtensions.AsStreamForRead(IInputStream)
    try {
        $m = [System.IO.WindowsRuntimeStreamExtensions].GetMethod('AsStreamForRead', [Type[]]@($IInputStream))
        $net = $m.Invoke($null, @($ras))
        $ms = New-Object System.IO.MemoryStream
        $net.CopyTo($ms)
        $net.Close()
        if ($ms.Length -gt 0) { return ,$ms.ToArray() }
        [Console]::Error.WriteLine('cover: stream bridge gave 0 bytes')
    } catch {
        [Console]::Error.WriteLine('cover: stream bridge failed: ' + $_.Exception.GetBaseException().Message)
    }
    # 2) DataReader(IInputStream), read in chunks until the end
    try {
        $ctor = [Windows.Storage.Streams.DataReader].GetConstructor([Type[]]@($IInputStream))
        $reader = $ctor.Invoke(@($ras))
        $reader.InputStreamOptions = [Windows.Storage.Streams.InputStreamOptions]::Partial
        $ms = New-Object System.IO.MemoryStream
        for ($i = 0; $i -lt 200; $i++) {
            $n = Await ($reader.LoadAsync([uint32]65536)) ([uint32])
            if ($null -eq $n -or [uint32]$n -eq 0) { break }
            $buf = New-Object byte[] ([int]$n)
            $reader.ReadBytes($buf)
            $ms.Write($buf, 0, $buf.Length)
        }
        try { $reader.Dispose() } catch { }
        if ($ms.Length -gt 0) { return ,$ms.ToArray() }
        [Console]::Error.WriteLine('cover: DataReader gave 0 bytes')
    } catch {
        [Console]::Error.WriteLine('cover: DataReader failed: ' + $_.Exception.GetBaseException().Message)
    }
    return ,([byte[]]@())
}

function Save-Cover($thumb) {
    $script:coverN++
    $path = Join-Path $CoverDir ('cover-' + ($script:coverN % 4) + '.img')
    try {
        $ras = Await ($thumb.OpenReadAsync()) ([Windows.Storage.Streams.IRandomAccessStreamWithContentType])
        if ($null -eq $ras) { [Console]::Error.WriteLine('cover: OpenReadAsync returned nothing'); return '' }
        $bytes = Read-Thumb $ras
        if ($null -eq $bytes -or $bytes.Length -eq 0) { return '' }
        [System.IO.File]::WriteAllBytes($path, $bytes)
        [Console]::Error.WriteLine('cover: saved ' + $bytes.Length + ' bytes')
        return $path
    } catch {
        [Console]::Error.WriteLine('cover: ' + $_.Exception.GetBaseException().Message)
    }
    return ''
}

function Find-Spotify {
    foreach ($s in $mgr.GetSessions()) {
        if ($s.SourceAppUserModelId -like '*Spotify*') { return $s }
    }
    return $null
}

while ($true) {
    $s = Find-Spotify

    if ($pending.IsCompleted) {
        $cmd = $pending.Result
        if ($null -eq $cmd) { exit 0 }
        if ($null -ne $s) {
            switch ($cmd.Trim()) {
                'toggle' { $null = Await ($s.TryTogglePlayPauseAsync()) ([bool]) }
                'next'   { $null = Await ($s.TrySkipNextAsync()) ([bool]) }
                'prev'   { $null = Await ($s.TrySkipPreviousAsync()) ([bool]) }
            }
        }
        $pending = $stdin.ReadLineAsync()
        continue   # report the new state right away
    }

    if ($null -eq $s) {
        $o = @{ running = $false }
    } else {
        $p = Await ($s.TryGetMediaPropertiesAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties])
        $info = $s.GetPlaybackInfo()
        $tl = $s.GetTimelineProperties()
        $title = ''; $artist = ''; $album = ''
        if ($null -ne $p) { $title = "$($p.Title)"; $artist = "$($p.Artist)"; $album = "$($p.AlbumTitle)" }
        $key = "$title|$artist|$album"
        if ($key -ne $lastKey) {
            $lastKey = $key
            $coverPath = ''
            $coverTries = 0
            $coverWait = 0
        }
        # Spotify often publishes the thumbnail a moment after the title: retry for ~10 s
        if ($coverPath -eq '' -and $coverTries -lt 20 -and $null -ne $p) {
            if ($coverWait -le 0) {
                $coverTries++
                $coverWait = 2
                if ($null -ne $p.Thumbnail) {
                    $path = Save-Cover $p.Thumbnail
                    if ($path -ne '') { $coverPath = $path }
                }
            } else {
                $coverWait--
            }
        }
        $updated = 0
        try { $updated = ([DateTimeOffset]$tl.LastUpdatedTime).ToUnixTimeMilliseconds() } catch { }
        $o = @{
            running = $true
            title   = $title
            artist  = $artist
            album   = $album
            playing = ("$($info.PlaybackStatus)" -eq 'Playing')
            pos     = [int64]$tl.Position.TotalMilliseconds
            dur     = [int64]$tl.EndTime.TotalMilliseconds
            at      = [int64]$updated
            now     = [int64]([DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds())
            cover   = $coverPath
            coverId = $coverN
        }
    }
    [Console]::Out.WriteLine(($o | ConvertTo-Json -Compress))
    [Console]::Out.Flush()
    Start-Sleep -Milliseconds 250
}
