<#
Read-only Day-1 bring-up recon for the LinknLink Display iSG (iSG Display / iSG Display Max,
Allwinner A523 / 64-bit Android), for Windows. Same modes and output as recon.sh.
Plan and context: docs/research/linknlink-display-isg-bringup.md.

What this touches:
  - READ-ONLY on the panel. Never flashes, erases, remounts, or reboots it. No setprop.
  - `backup` reads partitions with `dd` as root (adb root) and writes them to the HOST only.
  - Writes output only under .\dumps\linknlink-isg-<timestamp>\ (gitignored; never commit dumps/).
  - The commands that run on the panel live in panel\*.sh, shared with recon.sh.

Usage (Windows PowerShell 5.1 or PowerShell 7, from the repo root):
  powershell -ExecutionPolicy Bypass -File tools\linknlink-isg\recon.ps1 usb
  powershell -ExecutionPolicy Bypass -File tools\linknlink-isg\recon.ps1 adb [serial]
  powershell -ExecutionPolicy Bypass -File tools\linknlink-isg\recon.ps1 backup [serial]
  powershell -ExecutionPolicy Bypass -File tools\linknlink-isg\recon.ps1 fastboot [serial]
  powershell -ExecutionPolicy Bypass -File tools\linknlink-isg\recon.ps1 fel

Needs adb.exe and fastboot.exe (Android SDK platform-tools) on PATH. `fel` needs sunxi-fel.exe on
PATH with WinUSB bound to 1f3a:efe8 by Zadig.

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
$OutBase = if ($env:OUT_DIR) { $env:OUT_DIR } else { Join-Path $RepoRoot "dumps\linknlink-isg-$Stamp" }

function Show-Usage {
  $text = Get-Content -LiteralPath $PSCommandPath -TotalCount 20 | Select-Object -Skip 1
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

# Start a process whose stdin we write raw bytes to without a UTF-8 BOM on Windows PowerShell 5.1.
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
function Invoke-ToFile([string]$Exe, [string[]]$ArgList, [string]$OutFile, [byte[]]$StdinBytes) {
  $psi = New-StartInfo $Exe $ArgList
  $psi.RedirectStandardOutput = $true
  $psi.RedirectStandardInput = ($null -ne $StdinBytes)
  $fs = [System.IO.File]::Create($OutFile)
  try {
    $p = Start-WithoutStdinBom $psi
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

function Get-PanelScriptBytes([string]$Text) {
  $lf = ($Text -replace "`r", '')
  return (New-Object System.Text.UTF8Encoding($false)).GetBytes($lf)
}

function Get-Sha256([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

function Write-LfFile([string]$Path, [string[]]$Lines) {
  $text = ($Lines -join "`n") + "`n"
  [System.IO.File]::WriteAllText($Path, $text, (New-Object System.Text.UTF8Encoding($false)))
}

function Invoke-Usb {
  Write-Host '=== USB (Allwinner VID_1F3A: FEL is PID_EFE8; Google VID_18D1; Rockchip VID_2207) ==='
  $devs = Get-CimInstance Win32_PnPEntity -ErrorAction SilentlyContinue |
    Where-Object { $_.PNPDeviceID -match 'VID_(1F3A|18D1|2207)' }
  if ($devs) {
    foreach ($d in $devs) {
      # Print VID/PID (and interface) only: the rest of a PnP id is the device's serial.
      $id = ([regex]::Match($d.PNPDeviceID, 'VID_[0-9A-F]{4}&PID_[0-9A-F]{4}(&MI_[0-9A-F]{2})?')).Value
      Write-Host ('{0,-28} {1,-40} driver={2} status={3}' -f $id, $d.Name, $d.Service, $d.Status)
    }
  } else {
    Write-Host '(none matched)'
  }
  Write-Host "`n(driver=WinUSB is what sunxi-fel and Chrome's WebUSB need for 1f3a:efe8 FEL.)"

  Write-Host "`n=== sunxi-fel version ==="
  $fel = Find-Tool 'sunxi-fel' -Optional
  if ($fel) { Write-Host (Invoke-Text $fel @('version')) } else { Write-Host '(sunxi-fel not on PATH)' }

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
  Get-Content -LiteralPath (Join-Path $dir '01-identity.txt') -TotalCount 50 | ForEach-Object { Write-Host $_ }
  Write-Host "`nReminder: $dir contains serials, MACs and Wi-Fi names. Never commit dumps/; redact before quoting."
}

function Invoke-Backup {
  $adb = Find-Tool 'adb'
  $dir = New-Dir (Join-Path $OutBase 'backup')

  # adb root must already be active. This script never runs `adb root` itself:
  # restarting adbd as root is a deliberate step you take and write down.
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
  $bootChain = @(
    'bootloader', 'uboot', 'env', 'bootlogo', 'bootlogo_a', 'bootlogo_b',
    'dtbo', 'dtbo_a', 'dtbo_b',
    'vbmeta', 'vbmeta_a', 'vbmeta_b', 'vbmeta_system', 'vbmeta_system_a', 'vbmeta_system_b',
    'vbmeta_vendor', 'vbmeta_vendor_a', 'vbmeta_vendor_b',
    'boot', 'boot_a', 'boot_b', 'init_boot', 'init_boot_a', 'init_boot_b',
    'vendor_boot', 'vendor_boot_a', 'vendor_boot_b', 'recovery', 'recovery_a', 'recovery_b', 'misc'
  )
  foreach ($p in $bootChain) {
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
  Write-Host '(private, frp, security, and any keys/serial-bearing ones) stay local only.'
}

function Invoke-Fastboot {
  $fb = Find-Tool 'fastboot'
  $dir = New-Dir (Join-Path $OutBase 'fastboot')
  $out = Join-Path $dir 'getvar.txt'
  Write-Host "Writing single-var fastboot inventory to: $out (never 'getvar all': it stalls some vendor U-Boots)"
  $vars = @(
    'product', 'variant', 'version', 'version-bootloader', 'secure', 'unlocked', 'max-download-size',
    'slot-count', 'current-slot', 'is-userspace',
    'partition-size:boot', 'partition-size:boot_a', 'partition-size:init_boot', 'partition-size:init_boot_a',
    'partition-size:vendor_boot', 'partition-size:recovery', 'partition-size:misc',
    'partition-size:vbmeta', 'partition-size:vbmeta_a', 'partition-size:bootlogo', 'partition-size:bootloader'
  )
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

function Invoke-Fel {
  $fel = Find-Tool 'sunxi-fel'
  $dir = New-Dir (Join-Path $OutBase 'fel')
  $out = Join-Path $dir 'info.txt'
  Write-Host "Writing read-only Allwinner FEL probe to: $out"
  $lines = @(
    '=== sunxi-fel version ===',
    (Invoke-Text $fel @('version')).TrimEnd(),
    '=== sunxi-fel sid (chip-unique: REDACT before sharing) ===',
    (Invoke-Text $fel @('sid')).TrimEnd()
  )
  $lines | ForEach-Object { Write-Host $_ }
  Write-LfFile $out $lines
  Write-Host "`nReminder: SID is chip-unique. Never commit dumps/ or paste SID values into notes or PRs."
}

switch ($Mode) {
  'usb'      { Invoke-Usb }
  'adb'      { Invoke-Adb }
  'backup'   { Invoke-Backup }
  'fastboot' { Invoke-Fastboot }
  'fel'      { Invoke-Fel }
  default    { Show-Usage }
}
