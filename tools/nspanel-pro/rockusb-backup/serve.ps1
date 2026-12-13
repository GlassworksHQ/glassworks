<#
Serves the pages in this folder on http://localhost:8123/ (loopback only, GET only, .html files in
this folder only), then opens the backup page. Chrome allows the save dialog the full eMMC backup
needs on http://localhost, not on a page opened from disk. No admin rights needed. Ctrl+C to stop.

  powershell -ExecutionPolicy Bypass -File tools\nspanel-pro\rockusb-backup\serve.ps1
#>
param([int]$Port = 8123)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, $Port)
$listener.Start()
$url = "http://localhost:$Port/rockusb-backup.html"
Write-Host "Serving $root"
Write-Host "  $url"
Write-Host "  http://localhost:$Port/uboot-patch.html"
Write-Host "Ctrl+C to stop."
try { Start-Process $url } catch { }

function Send([System.IO.Stream]$s, [string]$status, [string]$type, [byte[]]$body) {
  $head = [System.Text.Encoding]::ASCII.GetBytes("HTTP/1.1 $status`r`nContent-Type: $type`r`nContent-Length: $($body.Length)`r`nCache-Control: no-store`r`nConnection: close`r`n`r`n")
  $s.Write($head, 0, $head.Length)
  if ($body.Length -gt 0) { $s.Write($body, 0, $body.Length) }
  $s.Flush()
}

try {
  while ($true) {
    if (-not $listener.Pending()) { Start-Sleep -Milliseconds 100; continue }  # lets Ctrl+C through
    $client = $listener.AcceptTcpClient()
    try {
      $stream = $client.GetStream()
      $reader = New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::ASCII, $false, 1024, $true)
      $line = $reader.ReadLine()
      while ($true) { $h = $reader.ReadLine(); if ($null -eq $h -or $h -eq '') { break } }
      $sent = $false
      if ($line -match '^GET (/[^ ?#]*)') {
        $rel = [Uri]::UnescapeDataString($Matches[1]).TrimStart('/')
        if ($rel -eq '') { $rel = 'rockusb-backup.html' }
        $name = [System.IO.Path]::GetFileName($rel)
        $path = Join-Path $root $name
        if ($name -eq $rel -and $name.EndsWith('.html') -and (Test-Path -LiteralPath $path -PathType Leaf)) {
          Send $stream '200 OK' 'text/html; charset=utf-8' ([System.IO.File]::ReadAllBytes($path))
          $sent = $true
        }
      }
      if (-not $sent) { Send $stream '404 Not Found' 'text/plain' ([System.Text.Encoding]::ASCII.GetBytes('not found')) }
    } catch {
    } finally {
      $client.Close()
    }
  }
} finally {
  $listener.Stop()
}
