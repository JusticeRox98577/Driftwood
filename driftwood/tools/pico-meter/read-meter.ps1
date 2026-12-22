# Shows the Pico meter's readings. Run: powershell -ExecutionPolicy Bypass -File read-meter.ps1
# Finds the meter by its USB ID (Raspberry Pi 2E8A:000A, the Pico SDK's serial port); Ctrl+C stops.
$dev = Get-PnpDevice -Class Ports -PresentOnly | Where-Object { $_.InstanceId -match 'VID_2E8A&PID_000A' } | Select-Object -First 1
if (-not $dev) { Write-Host "Pico meter not found. Is it plugged in, with pico_meter.uf2 (README.md) on it?"; exit 1 }
$com = [regex]::Match($dev.FriendlyName, 'COM\d+').Value
Write-Host "Pico meter on $com (Ctrl+C to stop)"
$p = New-Object System.IO.Ports.SerialPort $com, 115200
$p.DtrEnable = $true
$p.Open()
try { while ($true) { Write-Host $p.ReadLine() } } finally { $p.Close() }
