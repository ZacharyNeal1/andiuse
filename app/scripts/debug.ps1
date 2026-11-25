<#
.SYNOPSIS
    Andiuse ADB Debug Helper.
.DESCRIPTION
    Provides commands to trigger tasks, stream tagged logs, and pull/analyze task execution JSON traces from the attached Android device.
.EXAMPLE
    .\scripts\debug.ps1 -Stream
.EXAMPLE
    .\scripts\debug.ps1 -PullLatest
.EXAMPLE
    .\scripts\debug.ps1 -Run "Text Dad 'Made it home safe'"
.EXAMPLE
    .\scripts\debug.ps1 -Clear
#>

[CmdletBinding()]
param(
    [Parameter(Position = 0)]
    [string]$Run,

    [switch]$Stream,
    [switch]$PullLatest,
    [switch]$Clear,
    [string]$Device
)

$ErrorActionPreference = "Stop"

function Get-AdbDevice {
    param([string]$explicit)
    if (![string]::IsNullOrWhiteSpace($explicit)) {
        return $explicit
    }
    $raw = & adb devices
    $lines = @($raw -split "`r?`n" | Where-Object { $_ -match '\tdevice$' })
    if ($lines.Count -eq 0) {
        throw "No ADB device connected or authorized. Run 'adb devices' to check."
    }
    $target = ($lines[0] -split '\t')[0].Trim()
    return $target
}

function Format-LogLine {
    param([string]$line)
    if ($line -match '\[ERROR\]|\[TASK:FAIL\]|Exception') {
        Write-Host $line -ForegroundColor Red
    } elseif ($line -match '\[TIMING\]|\[TASK:COMPLETE\]') {
        Write-Host $line -ForegroundColor Green
    } elseif ($line -match '\[LLM\]') {
        Write-Host $line -ForegroundColor Yellow
    } elseif ($line -match '\[ACTION\]') {
        Write-Host $line -ForegroundColor Cyan
    } elseif ($line -match '\[STEP\]|--- Step') {
        Write-Host $line -ForegroundColor Magenta
    } elseif ($line -match '\[PERCEPTION\]|\[VISION\]') {
        Write-Host $line -ForegroundColor DarkCyan
    } else {
        Write-Host $line -ForegroundColor Gray
    }
}

function Show-TaskSummary {
    param([string]$jsonPath)
    if (!(Test-Path $jsonPath)) {
        Write-Warning "File not found: $jsonPath"
        return
    }

    $data = Get-Content $jsonPath -Raw | ConvertFrom-Json
    Write-Host "`n========================================================" -ForegroundColor Cyan
    Write-Host " TASK EXECUTION SUMMARY" -ForegroundColor Cyan
    Write-Host "========================================================" -ForegroundColor Cyan
    Write-Host "Task ID:        " -NoNewline; Write-Host $data.taskId -ForegroundColor White
    Write-Host "Prompt:         " -NoNewline; Write-Host $data.userPrompt -ForegroundColor White
    Write-Host "Status:         " -NoNewline
    if ($data.finalStatus -eq "COMPLETE") {
        Write-Host $data.finalStatus -ForegroundColor Green
    } else {
        Write-Host $data.finalStatus -ForegroundColor Red
    }
    Write-Host "Result:         " -NoNewline; Write-Host $data.resultMessage -ForegroundColor White
    Write-Host "Duration:       " -NoNewline; Write-Host "$($data.durationMs) ms" -ForegroundColor White
    Write-Host "Total Steps:    " -NoNewline; Write-Host $data.totalSteps -ForegroundColor White

    if ($null -ne $data.timingsSummary) {
        Write-Host "`n--- LATENCY BREAKDOWN ---" -ForegroundColor Yellow
        $ts = $data.timingsSummary
        $llm = "$($ts.totalLlmMs) ms ($($ts.llmPct))"
        $percept = "$($ts.totalPerceptionMs) ms ($($ts.perceptionPct))"
        $act = "$($ts.totalActionMs) ms ($($ts.actionPct))"
        $stab = "$($ts.totalStabilizeMs) ms ($($ts.stabilizePct))"

        Write-Host "  LLM Inference:  " -NoNewline; Write-Host $llm -ForegroundColor Yellow
        Write-Host "  UI Perception:  " -NoNewline; Write-Host $percept -ForegroundColor Cyan
        Write-Host "  OS Actions:     " -NoNewline; Write-Host $act -ForegroundColor Blue
        Write-Host "  UI Stabilize:   " -NoNewline; Write-Host $stab -ForegroundColor DarkGray
    }

    if ($null -ne $data.turns -and $data.turns.Count -gt 0) {
        Write-Host "`n--- TURN DETAILS ---" -ForegroundColor Yellow
        foreach ($t in $data.turns) {
            $tm = $t.timings
            $reason = if ($t.decision -and $t.decision.status_reason) { $t.decision.status_reason } else { "" }
            Write-Host "  Turn $($t.step): Total=$($tm.turnTotalMs)ms [Perception=$($tm.perceptionMs)ms | LLM=$($tm.llmMs)ms | Action=$($tm.actionMs)ms] $reason" -ForegroundColor Gray
        }
    }
    Write-Host "========================================================`n" -ForegroundColor Cyan
}

try {
    $dev = Get-AdbDevice $Device
    Write-Host "Target Device: $dev" -ForegroundColor Green

    $remotePath = "/sdcard/Android/data/com.nealware.andiuse/files/tasks"
    $localLogsDir = Join-Path $PSScriptRoot "..\task_logs"
    if (!(Test-Path $localLogsDir)) {
        New-Item -ItemType Directory -Path $localLogsDir | Out-Null
    }

    if ($Clear) {
        Write-Host "Clearing device logcat buffer..." -ForegroundColor Yellow
        & adb -s $dev logcat -c
        Write-Host "Clearing remote task traces..." -ForegroundColor Yellow
        & adb -s $dev shell "rm -f $remotePath/*.json"
        Write-Host "Cleared successfully." -ForegroundColor Green
        return
    }

    if ($PullLatest) {
        Write-Host "Finding newest task trace on device..." -ForegroundColor Cyan
        $filesRaw = & adb -s $dev shell "ls -t $remotePath/*.json 2>/dev/null"
        $files = @($filesRaw -split "`r?`n" | Where-Object { $_.Trim().EndsWith(".json") })
        if ($files.Count -eq 0) {
            Write-Warning "No task JSON files found in $remotePath"
            return
        }
        $latest = $files[0].Trim()
        $filename = [System.IO.Path]::GetFileName($latest)
        $localFile = Join-Path $localLogsDir $filename
        Write-Host "Pulling $latest -> $localFile" -ForegroundColor Cyan
        & adb -s $dev pull $latest $localFile
        Show-TaskSummary $localFile
        return
    }

    if ($Stream) {
        Write-Host "Streaming live Andiuse logs (Ctrl+C to stop)...`n" -ForegroundColor Cyan
        & adb -s $dev logcat -v time -s Andiuse:V AdbMainActivity:V | ForEach-Object {
            Format-LogLine $_
        }
        return
    }

    if (![string]::IsNullOrWhiteSpace($Run)) {
        Write-Host "`n>>> Starting Task on Device: '$Run' <<<`n" -ForegroundColor Green
        & adb -s $dev logcat -c
        & adb -s $dev shell "am start --user 0 -n com.nealware.andiuse/.AdbMainActivity --es prompt '$Run'"

        Write-Host "Following task execution in real-time...`n" -ForegroundColor Cyan
        $proc = Start-Process -FilePath "adb" -ArgumentList "-s $dev logcat -v time -s Andiuse:V AdbMainActivity:V" -NoNewWindow -PassThru -RedirectStandardOutput "$localLogsDir\stream.tmp"

        $seenLines = 0
        $finished = $false
        $savedFile = $null

        while (!$finished) {
            Start-Sleep -Milliseconds 250
            if (Test-Path "$localLogsDir\stream.tmp") {
                $content = Get-Content "$localLogsDir\stream.tmp"
                while ($seenLines -lt $content.Count) {
                    $l = $content[$seenLines]
                    $seenLines++
                    Format-LogLine $l

                    if ($l -match 'Task trace saved:\s*(.+?\.json)') {
                        $savedFile = $matches[1].Trim()
                    }
                    if ($l -match '\[TASK:COMPLETE\]|\[TASK:FAIL\]|\[TASK:STOP\]|Agent error:') {
                        $finished = $true
                    }
                }
            }
        }

        # Give 500ms for file write to complete
        Start-Sleep -Milliseconds 600
        try { Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue } catch {}
        Remove-Item "$localLogsDir\stream.tmp" -Force -ErrorAction SilentlyContinue

        if (![string]::IsNullOrWhiteSpace($savedFile)) {
            $fname = [System.IO.Path]::GetFileName($savedFile)
            $destination = Join-Path $localLogsDir $fname
            Write-Host "`nPulling trace: $savedFile..." -ForegroundColor Cyan
            & adb -s $dev pull $savedFile $destination
            Show-TaskSummary $destination
        } else {
            # Fallback to finding latest
            $filesRaw = & adb -s $dev shell "ls -t $remotePath/*.json 2>/dev/null"
            $files = @($filesRaw -split "`r?`n" | Where-Object { $_.Trim().EndsWith(".json") })
            if ($files.Count -gt 0) {
                $latest = $files[0].Trim()
                $fname = [System.IO.Path]::GetFileName($latest)
                $destination = Join-Path $localLogsDir $fname
                & adb -s $dev pull $latest $destination
                Show-TaskSummary $destination
            }
        }
        return
    }

    # Default if no arguments passed: display usage
    Write-Host "Andiuse ADB Debug Helper" -ForegroundColor Cyan
    Write-Host "Usage:"
    Write-Host "  .\scripts\debug.ps1 -Stream              # Live stream tagged logs"
    Write-Host "  .\scripts\debug.ps1 -Run '<prompt>'      # Start task, stream logcat, pull & summarize trace"
    Write-Host "  .\scripts\debug.ps1 -PullLatest          # Pull and display newest task JSON"
    Write-Host "  .\scripts\debug.ps1 -Clear               # Clear logcat and task JSONs on phone"
} catch {
    Write-Error $_
}
