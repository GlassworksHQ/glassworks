<#
Read-only Day-1 bring-up recon for the SONOFF NSPanel Pro 120 (NSPanel120PW / NSPanel120PB,
Rockchip RK3326-S, Android 8.1), for Windows. Same modes and output as recon.sh.
Plan and context: frames/sonoff-nspanel-pro-120/research/hardware.md.

What this touches:
  - READ-ONLY on the panel. Never flashes, erases, remounts, or reboots it. No setprop.
  - `backup` reads partitions with `dd` as root (adb root) and writes them to the HOST only.
  - Writes output only under .\dumps\nspanel-pro-120-<timestamp>\ (gitignored; never commit dumps/).
  - The commands that run on the panel live in panel\*.sh, shared with recon.sh.

Usage (Windows PowerShell 5.1 or PowerShell 7, from the repo root):
  powershell -ExecutionPolicy Bypass -File tools\nspanel-pro\recon.ps1 usb
  powershell -ExecutionPolicy Bypass -File tools\nspanel-pro\recon.ps1 adb [serial]
  powershell -ExecutionPolicy Bypass -File tools\nspanel-pro\recon.ps1 backup [serial]
  powershell -ExecutionPolicy Bypass -File tools\nspanel-pro\recon.ps1 fastboot [serial]
  powershell -ExecutionPolicy Bypass -File tools\nspanel-pro\recon.ps1 rockusb

Needs adb.exe and fastboot.exe (Android SDK platform-tools) on PATH. `rockusb` needs an
rkdeveloptool.exe on PATH (a libusb build, e.g. from MSYS2) with WinUSB bound to 2207:330d by
Zadig. Zadig replaces Rockchip's own driver, so RKDevTool won't see the panel until you roll it back.

Every native call goes through System.Diagnostics.Process, never PowerShell's pipeline: Windows
PowerShell 5.1 re-encodes native output as text, which corrupts a partition image.
#>
param(
  [Parameter(Position = 0)][string]$Mode,
  [Parameter(Position = 1)][string]$Serial
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 2

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$PanelDir = Join-Path $PSScriptRoot 'panel'
$Stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$OutBase = if ($env:OUT_DIR) { $env:OUT_DIR } else { Join-Path $RepoRoot "dumps\nspanel-pro-120-$Stamp" }

function Show-Usage {
  $text = Get-Content -LiteralPath $PSCommandPath -TotalCount 21 | Select-Object -Skip 1
  $text | ForEach-Object { Write-Host $_ }
  exit 1
}

function Find-Tool([string]$Name, [switch]$Optional) {
  $cmd = Get-Command $Name -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($cmd) { return $cmd.Source }
  if ($Optional) { return $null }
  throw "'$Name' not found on PATH"
}

function New-Dir([string]$Path) {
  New-Item -ItemType Directory -Force -Path $Path | Out-Null
  return $Path
}

# Quote one argument for the MS C runtime's argv parser (what adb.exe and fastboot.exe use).
function ConvertTo-Arg([string]$Arg) {
  if ($Arg -eq '') { return '""' }
  if ($Arg -notmatch '[\s"]') { return $Arg }
  $escaped = $Arg -replace '(\\*)"', '$1$1\"'
  $escaped = $escaped -replace '(\\+)$', '$1$1'
  return '"' + $escaped + '"'
}

function New-StartInfo([string]$Exe, [string[]]$ArgList, [switch]$NoAndroidSerial) {
  $psi = New-Object System.Diagnostics.ProcessStartInfo
  $psi.FileName = $Exe
  $psi.Arguments = ($ArgList | ForEach-Object { ConvertTo-Arg $_ }) -join ' '
  $psi.UseShellExecute = $false
  $psi.CreateNoWindow = $true
  if ($NoAndroidSerial -and $psi.EnvironmentVariables.ContainsKey('ANDROID_SERIAL')) {
    $psi.EnvironmentVariables.Remove('ANDROID_SERIAL')
  }
  return $psi
}

# Run a tool and return stdout and stderr together as text.
function Invoke-Text([string]$Exe, [string[]]$ArgList, [switch]$NoAndroidSerial) {
  $psi = New-StartInfo $Exe $ArgList -NoAndroidSerial:$NoAndroidSerial
  $psi.RedirectStandardOutput = $true
  $psi.RedirectStandardError = $true
  $p = [System.Diagnostics.Process]::Start($psi)
  $out = $p.StandardOutput.ReadToEndAsync()
  $err = $p.StandardError.ReadToEndAsync()
  $p.WaitForExit()
  return ($out.Result + $err.Result)
}

# Start a process whose stdin we write raw bytes to. On .NET Framework (Windows PowerShell 5.1),
# Process.Start wraps a redirected stdin in an auto-flushing StreamWriter in Console.InputEncoding,
# which writes that encoding's preamble into the pipe at once: a UTF-8 BOM wherever the console code
# page is 65001 (Windows' "Use Unicode UTF-8" setting), seen on Windows 11 on 2026-12-11. mksh then
# reads line 1 as "<BOM>exec 2>&1". So hand it a UTF-8 encoding with no preamble while it starts.
# PowerShell 7 (.NET Core) writes no preamble.
# Only an encoding with a preamble needs swapping: with no console at all, .NET reports one without
# (and the setter fails with "The handle is invalid"), so there is nothing to fix or warn about.
$script:BomWarned = $false
function Start-WithoutStdinBom([System.Diagnostics.ProcessStartInfo]$Psi) {
  $saved = $null
  if ($Psi.RedirectStandardInput -and $PSVersionTable.PSEdition -ne 'Core' -and
      [Console]::InputEncoding.GetPreamble().Length -gt 0) {
    try {
      $saved = [Console]::InputEncoding
      [Console]::InputEncoding = New-Object System.Text.UTF8Encoding($false)
    } catch {
      $saved = $null
      if (-not $script:BomWarned) {
        $script:BomWarned = $true
        Write-Warning ("Couldn't set the console input encoding, so panel scripts may arrive with a BOM: " +
          $_.Exception.Message.Trim() + ' Run recon.ps1 from PowerShell 7 to avoid it.')
      }
    }
  }
  try {
    return [System.Diagnostics.Process]::Start($Psi)
  } finally {
    if ($null -ne $saved) { try { [Console]::InputEncoding = $saved } catch { } }
  }
}

# Run a tool, optionally feeding $StdinBytes, and copy its stdout byte for byte into $OutFile.
# Stderr goes to the console. Returns the exit code.
function Invoke-ToFile([string]$Exe, [string[]]$ArgList, [string]$OutFile, [byte[]]$StdinBytes) {
  $psi = New-StartInfo $Exe $ArgList
  $psi.RedirectStandardOutput = $true
  $psi.RedirectStandardInput = ($null -ne $StdinBytes)
  $fs = [System.IO.File]::Create($OutFile)
  try {
    $p = Start-WithoutStdinBom $psi
    # Start draining stdout before writing stdin, so a chatty script can't deadlock the pipes.
    $copy = $p.StandardOutput.BaseStream.CopyToAsync($fs)
    if ($null -ne $StdinBytes) {
      $p.StandardInput.BaseStream.Write($StdinBytes, 0, $StdinBytes.Length)
      $p.StandardInput.Close()
    }
    $p.WaitForExit()
    $copy.Wait()
    return $p.ExitCode
  } finally {
    $fs.Dispose()
  }
}

function Get-AdbArgs([string[]]$Rest) {
  $a = @()
  if ($Serial) { $a += @('-s', $Serial) }
  return $a + $Rest
}

# A panel script as LF-only UTF-8 bytes (a Windows editor may have added CR; mksh chokes on it).
function Get-PanelScriptBytes([string]$Text) {
  $lf = ($Text -replace "`r", '')
  return (New-Object System.Text.UTF8Encoding($false)).GetBytes($lf)
}

function Get-Sha256([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

# Write lines with LF endings and no BOM, so the files match recon.sh's byte for byte.
function Write-LfFile([string]$Path, [string[]]$Lines) {
  $text = ($Lines -join "`n") + "`n"
  [System.IO.File]::WriteAllText($Path, $text, (New-Object System.Text.UTF8Encoding($false)))
}

function Invoke-Usb {
  Write-Host '=== USB (Rockchip VID_2207: RK3326/PX30 MaskROM and Loader are both PID_330D; Google VID_18D1) ==='
  $devs = Get-CimInstance Win32_PnPEntity -ErrorAction SilentlyContinue |
    Where-Object { $_.PNPDeviceID -match 'VID_(2207|18D1)' }
  if ($devs) {
    foreach ($d in $devs) {
      # Print VID/PID (and interface) only: the rest of a PnP id is the device's serial.
      $id = ([regex]::Match($d.PNPDeviceID, 'VID_[0-9A-F]{4}&PID_[0-9A-F]{4}(&MI_[0-9A-F]{2})?')).Value
      Write-Host ('{0,-28} {1,-40} driver={2} status={3}' -f $id, $d.Name, $d.Service, $d.Status)
    }
  } else {
    Write-Host '(none matched)'
  }
  Write-Host "`n(driver=WinUSB is what rkdeveloptool and Chrome's WebUSB need; a Rockchip 'rockusb' driver is RKDevTool's.)"

  Write-Host "`n=== rkdeveloptool ld ==="
  $rk = Find-Tool 'rkdeveloptool' -Optional
  if ($rk) { Write-Host (Invoke-Text $rk @('ld')) } else { Write-Host '(rkdeveloptool not on PATH)' }

  Write-Host "`n=== adb devices -l ==="
  $adb = Find-Tool 'adb' -Optional
  if ($adb) { Write-Host (Invoke-Text $adb @('devices', '-l')) } else { Write-Host '(adb not on PATH)' }

  Write-Host "`n=== fastboot devices ==="
  $fb = Find-Tool 'fastboot' -Optional
  if ($fb) { Write-Host (Invoke-Text $fb @('devices') -NoAndroidSerial) } else { Write-Host '(fastboot not on PATH)' }

  Write-Host "`nReminder: the serial numbers adb and fastboot print are device-unique. Don't paste them into notes or PRs."
}

function Invoke-Adb {
  $adb = Find-Tool 'adb'
  $dir = New-Dir (Join-Path $OutBase 'adb')
  Write-Host "Writing read-only adb recon to: $dir"

  foreach ($f in Get-ChildItem -LiteralPath $PanelDir -Filter '*.sh' | Sort-Object Name) {
    $name = [System.IO.Path]::GetFileNameWithoutExtension($f.Name) + '.txt'
    Write-Host "  -> $name"
    $bytes = Get-PanelScriptBytes ([System.IO.File]::ReadAllText($f.FullName))
    [void](Invoke-ToFile $adb (Get-AdbArgs @('shell', 'sh')) (Join-Path $dir $name) $bytes)
  }

  Write-Host "`nDone. Summary:"
  Get-Content -LiteralPath (Join-Path $dir '01-identity.txt') -TotalCount 45 | ForEach-Object { Write-Host $_ }
  Write-Host "`nReminder: $dir contains serials, MACs and Wi-Fi names. Never commit dumps/; redact before quoting."
}

function Invoke-Backup {
  $adb = Find-Tool 'adb'
  $dir = New-Dir (Join-Path $OutBase 'backup')

  # adb root must already be active (the stock build is reportedly userdebug). This script never runs
  # `adb root` itself: restarting adbd as root is a deliberate step you take and write down.
  $uid = (Invoke-Text $adb (Get-AdbArgs @('shell', 'id -u'))).Trim()
  if ($uid -ne '0') {
    throw "adb shell is not root (id -u = '$uid'). Run 'adb root' yourself (and record that you did), then retry."
  }

  $findByName = 'for d in /dev/block/by-name /dev/block/platform/*/by-name; do [ -d "$d" ] && { echo "$d"; break; }; done'
  $byName = (Invoke-Text $adb (Get-AdbArgs @('shell', $findByName))).Trim()
  if (-not $byName) { throw 'no by-name directory on the panel' }
  Write-Host "Partitions from $byName -> $dir"

  # userdata holds the owner's data and cache is scratch: skip both.
  $parts = (Invoke-Text $adb (Get-AdbArgs @('shell', "ls $byName"))) -split '\s+' |
    Where-Object { $_ -and $_ -notin @('userdata', 'cache') }

  foreach ($p in $parts) {
    Write-Host "  -> $p"
    $code = Invoke-ToFile $adb (Get-AdbArgs @('exec-out', "dd if=$byName/$p bs=1048576 2>/dev/null")) (Join-Path $dir "$p.img") $null
    if ($code -ne 0) { Write-Warning "$p : adb exited $code" }
  }

  # The boot chain is what a later write touches: read it a second time and compare.
  Write-Host 'Second read of the boot chain:'
  foreach ($p in @('uboot', 'trust', 'misc', 'resource', 'kernel', 'dtb', 'dtbo', 'vbmeta', 'boot', 'recovery')) {
    $first = Join-Path $dir "$p.img"
    if (-not (Test-Path -LiteralPath $first)) { continue }
    $second = "$first.read2"
    [void](Invoke-ToFile $adb (Get-AdbArgs @('exec-out', "dd if=$byName/$p bs=1048576 2>/dev/null")) $second $null)
    if ((Get-Sha256 $first) -eq (Get-Sha256 $second)) {
      Write-Host "  $p : identical"
      Remove-Item -LiteralPath $second
    } else {
      Write-Warning "  $p : READS DIFFER - keep both, do not write anything until this is explained"
    }
  }

  # The panel's own hash of each partition, to compare with the host's.
  $tmpl = @'
exec 2>&1
cd {0} || exit 1
for p in {1}; do sha256sum "$(readlink -f "$p")" | sed "s|  .*|  $p.img|"; done
'@
  $sumScript = $tmpl -f $byName, ($parts -join ' ')
  $panelSums = Join-Path $dir 'sha256.panel.txt'
  [void](Invoke-ToFile $adb (Get-AdbArgs @('shell', 'sh')) $panelSums (Get-PanelScriptBytes $sumScript))

  $hostLines = Get-ChildItem -LiteralPath $dir -Filter '*.img' | Sort-Object Name |
    ForEach-Object { '{0}  {1}' -f (Get-Sha256 $_.FullName), $_.Name }
  Write-LfFile (Join-Path $dir 'sha256.txt') $hostLines

  $panelLines = @(Get-Content -LiteralPath $panelSums | Where-Object { $_ -match '^[0-9a-f]{64}  ' } | Sort-Object { $_.Substring(66) })
  $hostSorted = @($hostLines | Sort-Object { $_.Substring(66) })
  Write-Host ''
  if ($panelLines.Count -gt 0 -and (($panelLines -join "`n") -ceq ($hostSorted -join "`n"))) {
    Write-Host 'Host and panel SHA-256 agree for every partition.'
  } else {
    Write-Host 'Compare sha256.txt with sha256.panel.txt by hand (the panel may lack sha256sum).'
  }
  Write-Host "`nNext: copy $dir to the off-repo archive before any write. Unit-unique partitions"
  Write-Host '(security, frp, and any keys/serial-bearing ones) stay local only.'
}

function Invoke-Fastboot {
  $fb = Find-Tool 'fastboot'
  $dir = New-Dir (Join-Path $OutBase 'fastboot')
  $out = Join-Path $dir 'getvar.txt'
  Write-Host "Writing single-var fastboot inventory to: $out (never 'getvar all': it stalls some Rockchip U-Boots)"
  $vars = @('product', 'variant', 'version', 'version-bootloader', 'secure', 'unlocked', 'max-download-size',
    'slot-count', 'is-userspace', 'partition-size:boot', 'partition-size:recovery', 'partition-size:misc',
    'partition-size:vbmeta')
  $lines = foreach ($v in $vars) {
    $a = @()
    if ($Serial) { $a += @('-s', $Serial) }
    $text = (Invoke-Text $fb ($a + @('getvar', $v)) -NoAndroidSerial) -replace '\r?\n', ' '
    $line = '{0,-28} -> {1}' -f $v, $text.Trim()
    Write-Host $line
    $line
  }
  Write-LfFile $out $lines
}

function Invoke-Rockusb {
  $rk = Find-Tool 'rkdeveloptool'
  $dir = New-Dir (Join-Path $OutBase 'rockusb')
  $low = New-Dir (Join-Path $dir 'low')
  Write-Host "Writing read-only RockUSB inventory to: $dir"

  $info = foreach ($c in @('ld', 'rid', 'rfi', 'rci', 'ppt')) {
    "=== $c ==="
    (Invoke-Text $rk @($c)).TrimEnd()
  }
  $info | ForEach-Object { Write-Host $_ }
  Write-LfFile (Join-Path $dir 'info.txt') $info

  # GPT or Rockchip parameter block, then one probe just past 32 MiB to see whether Sonoff's U-Boot
  # fills reads with 0xCC like Shelly's does (docs/research/bringup.md, RK3566 notes).
  Write-Host "`nReading LBA 0..63 (GPT / parameter) and 16 sectors at LBA 65536 (32 MiB wall probe)..."
  $lba0 = Join-Path $low 'lba0-64.bin'
  $probe = Join-Path $low 'probe-over-32m.bin'
  Write-Host (Invoke-Text $rk @('rl', '0', '64', $lba0))
  Write-Host (Invoke-Text $rk @('rl', '65536', '16', $probe))

  $sums = Get-ChildItem -LiteralPath $low -Filter '*.bin' | Sort-Object Name |
    ForEach-Object { '{0}  {1}' -f (Get-Sha256 $_.FullName), $_.Name }
  if ($sums) { Write-LfFile (Join-Path $low 'sha256.txt') $sums }

  if (Test-Path -LiteralPath $probe) {
    $bytes = [System.IO.File]::ReadAllBytes($probe)
    Format-Hex -LiteralPath $probe | Select-Object -First 4 | Out-String | Write-Host
    $allCC = $bytes.Length -gt 0 -and -not ($bytes | Where-Object { $_ -ne 0xCC } | Select-Object -First 1)
    if ($allCC) { Write-Host 'Every byte is 0xCC: the 32 MiB read wall is present.' }
    else { Write-Host 'Real bytes past 32 MiB: no read wall.' }
  }
  Write-Host "`nLeave Loader with: rkdeveloptool rd   (plain reset; do NOT try 'rd 3' warm MaskROM - it wedged USB on RK3566)"
}

switch ($Mode) {
  'usb'      { Invoke-Usb }
  'adb'      { Invoke-Adb }
  'backup'   { Invoke-Backup }
  'fastboot' { Invoke-Fastboot }
  'rockusb'  { Invoke-Rockusb }
  default    { Show-Usage }
}
