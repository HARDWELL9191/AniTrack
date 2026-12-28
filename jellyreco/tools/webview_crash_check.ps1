# Starts the built app on Windows and kills its web view, the way RivaTuner's hook once crashed it:
# the app must draw its page, come back by itself each time, and give up (not loop) when it goes on.
#
# The window is transparent, so a lost page shows what's behind it. A magenta window is put behind the
# app: magenta inside the app's window means it's see-through.
#
# Usage: webview_crash_check.ps1 <jellyreco.exe> <folder for screenshots and the log>
param([Parameter(Mandatory)][string]$Exe, [Parameter(Mandatory)][string]$Out)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
Add-Type -Namespace JR -Name Win -MemberDefinition @'
[StructLayout(LayoutKind.Sequential)] public struct RECT { public int L, T, R, B; }
[StructLayout(LayoutKind.Sequential)] public struct POINT { public int X, Y; }
[DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern IntPtr FindWindowW(string cls, string title);
[DllImport("user32.dll")] public static extern bool GetClientRect(IntPtr h, out RECT r);
[DllImport("user32.dll")] public static extern bool ClientToScreen(IntPtr h, ref POINT p);
[DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int w, int hgt, uint flags);
'@

New-Item -ItemType Directory -Force $Out | Out-Null
$logs = Join-Path $env:LOCALAPPDATA 'com.jelly.jellyreco\logs'
$log = Join-Path $logs 'jellyreco.log'
Remove-Item -Recurse -Force $logs -ErrorAction SilentlyContinue

function Fail([string]$why) {
  if (Test-Path $log) { Get-Content $log | Write-Host }
  throw $why
}
function Wait-Seconds([double]$s) {
  $end = (Get-Date).AddSeconds($s)
  while ((Get-Date) -lt $end) { [System.Windows.Forms.Application]::DoEvents(); Start-Sleep -Milliseconds 50 }
}
function Wait-For([string]$what, [int]$seconds, [scriptblock]$test) {
  $end = (Get-Date).AddSeconds($seconds)
  while ((Get-Date) -lt $end) {
    $r = & $test
    if ($r) { return $r }
    Wait-Seconds 0.3
  }
  Fail "Timed out after $seconds s: $what"
}
function Get-LogCount([string]$text) {
  if (-not (Test-Path $log)) { return 0 }
  @(Get-Content $log | Where-Object { $_.Contains($text) }).Count
}
function Get-App { Get-Process jellyreco -ErrorAction SilentlyContinue | Where-Object { -not $_.HasExited } | Select-Object -First 1 }

# How much of the app's window is see-through (0 to 1), and how many colours it shows.
function Get-Look([string]$save) {
  # By title: the process also has invisible helper windows.
  $h = [JR.Win]::FindWindowW([NullString]::Value, "JellyReco")
  if ($h -eq [IntPtr]::Zero) { return $null }
  [void][JR.Win]::SetWindowPos($h, [IntPtr](-1), 0, 0, 0, 0, 0x13)  # on top, same place and size, not activated
  $r = New-Object JR.Win+RECT; $p = New-Object JR.Win+POINT
  if (-not [JR.Win]::GetClientRect($h, [ref]$r) -or -not [JR.Win]::ClientToScreen($h, [ref]$p)) { return $null }
  $area = [System.Drawing.Rectangle]::Intersect([System.Windows.Forms.Screen]::PrimaryScreen.Bounds, [System.Drawing.Rectangle]::new($p.X, $p.Y, $r.R, $r.B))
  if ($area.Width -lt 100 -or $area.Height -lt 100) { return $null }
  $bmp = [System.Drawing.Bitmap]::new($area.Width, $area.Height)
  $g = [System.Drawing.Graphics]::FromImage($bmp)
  try {
    $g.CopyFromScreen($area.Location, [System.Drawing.Point]::Empty, $area.Size)
    $magenta = 0; $n = 0; $colours = @{}
    for ($x = 5; $x -lt $area.Width; $x += 12) { for ($y = 5; $y -lt $area.Height; $y += 12) {
      $c = $bmp.GetPixel($x, $y); $n++; $colours[$c.ToArgb()] = 1
      if ($c.R -gt 200 -and $c.G -lt 60 -and $c.B -gt 200) { $magenta++ }
    } }
    if ($save) { $bmp.Save((Join-Path $Out $save)) }
    [pscustomobject]@{ SeeThrough = $magenta / $n; Colours = $colours.Count }
  } finally { $g.Dispose(); $bmp.Dispose() }
}
function Wait-Drawn([string]$name) {
  $look = Wait-For "$name`: the page isn't drawn in the window" 60 { $l = Get-Look "$name.png"; if ($l -and $l.SeeThrough -lt 0.02 -and $l.Colours -ge 8) { $l } }
  Write-Host ("{0}: drawn ({1:p1} see-through, {2} colours)" -f $name, $look.SeeThrough, $look.Colours)
}
function Get-WebView([string]$type) {
  $app = Get-App
  if (-not $app) { return }
  $all = @(Get-CimInstance Win32_Process -Filter "Name='msedgewebview2.exe'")
  $browser = $all | Where-Object { $_.ParentProcessId -eq $app.Id } | Select-Object -First 1
  # Restarted fast, the app gets the web view process the one before it started (same data folder, still open).
  if (-not $browser) { $browser = $all | Where-Object { $_.CommandLine -match 'com\.jelly\.jellyreco' -and $_.CommandLine -notmatch '--type=' } | Select-Object -First 1 }
  if (-not $browser) { return }
  if ($type -eq 'browser') { return $browser }
  $all | Where-Object { $_.ParentProcessId -eq $browser.ProcessId -and $_.CommandLine -match "--type=$type" }
}
function Stop-WebView([string]$type) {
  # (Right after a restart the old app may still be closing: look again for a moment.)
  $targets = @(); $end = (Get-Date).AddSeconds(20)
  while ((Get-Date) -lt $end) { $targets = @(Get-WebView $type); if ($targets.Count) { break }; Wait-Seconds 0.3 }
  if ($targets.Count -eq 0) {
    Get-CimInstance Win32_Process -Filter "Name='msedgewebview2.exe' or Name='jellyreco.exe'" | ForEach-Object { Write-Host "$($_.Name) $($_.ProcessId), started by $($_.ParentProcessId): $("$($_.CommandLine)".Substring(0, [Math]::Min(300, "$($_.CommandLine)".Length)))" }
    Fail "No WebView2 $type process found"
  }
  $targets | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
}

$back = New-Object System.Windows.Forms.Form -Property @{
  FormBorderStyle = 'None'; StartPosition = 'Manual'; ShowInTaskbar = $false; BackColor = [System.Drawing.Color]::Magenta
  Bounds = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
}
try {
  $back.Show(); Wait-Seconds 1
  Start-Process $Exe
  [void](Wait-For 'the app did not load its page' 90 { (Get-LogCount 'page loaded') -ge 1 })
  Wait-Drawn '1-start'

  $round = 1
  foreach ($type in 'renderer', 'browser', 'browser') {
    $round++
    $old = (Get-App).Id; $loaded = Get-LogCount 'page loaded'
    Stop-WebView $type
    # What the window looks like without its web view, before the app is back (for the record).
    $worst = 0.0; $until = (Get-Date).AddSeconds(2)
    while ((Get-Date) -lt $until) {
      $now = Get-App
      if (-not $now -or $now.Id -ne $old) { break }
      $l = Get-Look $null
      if ($l -and $l.SeeThrough -gt $worst) { $worst = $l.SeeThrough; [void](Get-Look "$round-killed.png") }
      Wait-Seconds 0.02
    }
    [void](Wait-For "the app did not restart after its $type process was killed" 60 { $a = Get-App; $a -and $a.Id -ne $old })
    [void](Wait-For "no page after the restart ($type killed)" 90 { (Get-LogCount 'page loaded') -gt $loaded })
    Wait-Drawn "$round-after-$type"
    Write-Host ("{0} killed: window up to {1:p0} see-through, then the app came back" -f $type, $worst)
  }

  # The fourth within ten minutes: it must stop and say so.
  $old = (Get-App).Id
  Stop-WebView 'browser'
  [void](Wait-For 'the app did not give up after repeated crashes' 60 { (Get-LogCount 'not restarting again') -ge 1 })
  Wait-Seconds 5
  $now = Get-App
  if (-not $now -or $now.Id -ne $old) { Fail 'The app restarted again, or closed without its message' }
  $shot = [System.Drawing.Bitmap]::new($back.Width, $back.Height)
  $g = [System.Drawing.Graphics]::FromImage($shot); $g.CopyFromScreen(0, 0, 0, 0, $shot.Size); $shot.Save((Join-Path $Out '5-message.png')); $g.Dispose(); $shot.Dispose()
  if ((Get-LogCount 'restarting JellyReco') -ne 3) { Fail 'Expected exactly three restarts in the log' }
  Write-Host '--- jellyreco.log'; Get-Content $log | Write-Host
  Write-Host '::notice::The app draws its page, comes back after its web view dies (3 of 3), and stops with a message when that goes on'
} finally {
  if (Test-Path $log) { Copy-Item $log (Join-Path $Out 'jellyreco.log') }
  Get-Process jellyreco -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
  $back.Close()
}
