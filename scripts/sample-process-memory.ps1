param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateRange(1, 2147483647)]
    [int]$ProcessId,

    [Parameter(Mandatory = $true, Position = 1)]
    [string]$OutputCsv,

    [Parameter(Position = 2)]
    [ValidateRange(0.05, 3600)]
    [double]$IntervalSeconds = 1
)

$ErrorActionPreference = 'Stop'

if (Test-Path -LiteralPath $OutputCsv) {
    throw "Refusing to overwrite existing file: $OutputCsv"
}

$parent = Split-Path -Parent $OutputCsv
if ($parent) {
    New-Item -ItemType Directory -Path $parent -Force | Out-Null
}

$process = Get-Process -Id $ProcessId -ErrorAction Stop
$started = [DateTimeOffset]::UtcNow
$file = [System.IO.File]::Open(
    $OutputCsv,
    [System.IO.FileMode]::CreateNew,
    [System.IO.FileAccess]::Write,
    [System.IO.FileShare]::Read)
$writer = [System.IO.StreamWriter]::new($file, [System.Text.UTF8Encoding]::new($true))
$writer.AutoFlush = $true
$count = 0
try {
    $writer.WriteLine('timestamp_utc,elapsed_seconds,pid,working_set_bytes,peak_working_set_bytes,private_bytes,paged_bytes')
    while ($true) {
        try {
            $process.Refresh()
            $sample = [pscustomobject]@{
                Timestamp = [DateTimeOffset]::UtcNow
                WorkingSet = [int64]$process.WorkingSet64
                PeakWorkingSet = [int64]$process.PeakWorkingSet64
                PrivateBytes = [int64]$process.PrivateMemorySize64
                PagedBytes = [int64]$process.PagedMemorySize64
            }
        }
        catch [System.ArgumentException] {
            break
        }
        catch [System.InvalidOperationException] {
            break
        }
        catch [System.ComponentModel.Win32Exception] {
            break
        }

        $elapsed = ($sample.Timestamp - $started).TotalSeconds.ToString(
            'F3', [System.Globalization.CultureInfo]::InvariantCulture)
        $workingSet = $sample.WorkingSet.ToString([System.Globalization.CultureInfo]::InvariantCulture)
        $peakWorkingSet = $sample.PeakWorkingSet.ToString([System.Globalization.CultureInfo]::InvariantCulture)
        $privateBytes = $sample.PrivateBytes.ToString([System.Globalization.CultureInfo]::InvariantCulture)
        $pagedBytes = $sample.PagedBytes.ToString([System.Globalization.CultureInfo]::InvariantCulture)
        $writer.WriteLine(('"{0}",{1},{2},{3},{4},{5},{6}' -f
            $sample.Timestamp.ToString('o'), $elapsed, $ProcessId, $workingSet,
            $peakWorkingSet, $privateBytes, $pagedBytes))
        $count++
        Start-Sleep -Seconds $IntervalSeconds
    }
}
finally {
    try {
        $writer.Dispose()
    }
    finally {
        $process.Dispose()
    }
}

Write-Output "Process $ProcessId exited; $count samples saved to $OutputCsv"
