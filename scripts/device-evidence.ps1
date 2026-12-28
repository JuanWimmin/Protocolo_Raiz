<#
.SYNOPSIS
  Evidencia de la app en un teléfono de verdad (plan del SOW 2, 9.2 y 10.4).

.DESCRIPTION
  Con el teléfono conectado por USB y la depuración aceptada, lee y guarda en la carpeta -Out:

    - el modelo, la versión de Android y su parche de seguridad;
    - lo que dice de su almacén de llaves, que es donde viven las del pago sin señal;
    - la versión instalada de la app, el SHA-256 del APK instalado y la huella SHA-256 de su firma;
    - con -Record, la pantalla grabada mientras se hace la lista de comprobación.

  Con -Apk (el APK del Release, ya descargado) comprueba además que el instalado es ese mismo
  archivo, byte a byte. Si no lo es, falla.

  Todo o nada: si algo falla, la carpeta -Out no se crea. No escribe en ningún sitio el número de
  serie del teléfono ni otro identificador. No instala, desinstala ni borra nada de la app.

  Al grabar, los avisos emergentes de otras apps quedan apagados y al terminar vuelven a como
  estaban. Las pantallas de la frase semilla salen en negro: la app las protege. El resto del
  teléfono se graba tal cual. La hoja de passkeys del sistema enseña la cuenta de correo, y el
  teclado, sus sugerencias: mira la grabación entera antes de publicarla. Si hay que tapar algo
  (scripts/mask_video_autofill.py, por ejemplo), sustituye el archivo y corre el script otra vez
  con -Refresh.

.PARAMETER Out
  Carpeta de destino, por ejemplo evidence\e3\device. No puede existir con contenido (vale vacía o
  con solo .gitkeep).

.PARAMETER Apk
  El APK del Release. El instalado tiene que ser ese mismo.

.PARAMETER Record
  Graba la pantalla hasta pulsar Enter, en trozos de 3 minutos (el tope de Android por archivo).

.PARAMETER RecordSeconds
  Con -Record, para solo a los segundos indicados en vez de esperar a Enter.

.PARAMETER Refresh
  No usa el teléfono: vuelve a calcular el tamaño y el SHA-256 de las grabaciones que ya están en
  -Out y marca como editadas las que han cambiado.

.PARAMETER Serial
  Qué teléfono, si hay más de uno conectado (adb devices). No se guarda.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\device-evidence.ps1 -Out evidence\e3\device -Apk raiz-0.5.0-beta.1.apk -Record
#>
[CmdletBinding()]
param(
  [Parameter(Mandatory = $true)][string]$Out,
  [string]$Apk = "",
  [switch]$Record,
  [int]$RecordSeconds = 0,
  [switch]$Refresh,
  [int]$BitRate = 1000000,
  [string]$Package = "com.raiz.app",
  [string]$Serial = "",
  [string]$Adb = "",
  [string]$ApkSigner = ""
)

Set-StrictMode -Version 2.0
$ErrorActionPreference = "Stop"
# En PowerShell 7 un programa que sale con error puede detener el script: aquí se mira siempre el código.
$PSNativeCommandUseErrorActionPreference = $false

$SEGMENT_SECONDS = 180

function Find-Adb {
  if ($Adb) { return $Adb }
  $found = Get-Command adb -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($found) { return $found.Source }
  foreach ($name in "adb.exe", "adb") {
    if ($env:ANDROID_HOME -and (Test-Path (Join-Path $env:ANDROID_HOME "platform-tools/$name"))) {
      return Join-Path $env:ANDROID_HOME "platform-tools/$name"
    }
  }
  throw "no encuentro adb: instala las platform-tools de Android o pásalo con -Adb"
}

function Find-ApkSigner {
  if ($ApkSigner) { return $ApkSigner }
  if ($env:ANDROID_HOME) {
    $found = Get-ChildItem (Join-Path $env:ANDROID_HOME "build-tools/*/apksigner*") -ErrorAction SilentlyContinue |
      Where-Object { $_.Name -in "apksigner.bat", "apksigner" } |
      Sort-Object { [version](($_.Directory.Name -split "-")[0]) } | Select-Object -Last 1
    if ($found) { return $found.FullName }
  }
  throw "no encuentro apksigner: define ANDROID_HOME con las build-tools instaladas o pásalo con -ApkSigner"
}

# Lo que adb escribe por el canal de errores no se enseña: cuando pierde un teléfono, ahí pone su número de serie.
function Invoke-AdbQuietly([string[]]$Arguments) {
  # Con "Stop", en PowerShell 5.1 una sola línea por ese canal detiene el script. Aquí se mira el código de salida.
  $ErrorActionPreference = "Continue"
  & $script:adbPath @Arguments 2>$null
}

# Corre adb contra el teléfono elegido y devuelve lo que escribe, línea a línea.
function Invoke-Adb([string[]]$Arguments, [switch]$AllowFailure) {
  $lines = @(Invoke-AdbQuietly (@("-s", $script:phone) + $Arguments))
  if ($LASTEXITCODE -ne 0 -and -not $AllowFailure) {
    throw "adb $($Arguments -join ' ') salió con $LASTEXITCODE"
  }
  return , @($lines | ForEach-Object { "$_".TrimEnd() })
}

function Select-Phone {
  # Cada teléfono es una línea "serie<tabulador>estado"; las demás son avisos de adb.
  $rows = @(Invoke-AdbQuietly @("devices") | Where-Object { "$_" -match "^\S+\t\S" } |
      ForEach-Object { $cells = "$_".Split("`t"); [pscustomobject]@{ Serial = $cells[0]; State = $cells[1].Trim() } })
  if ($Serial) { $rows = @($rows | Where-Object { $_.Serial -eq $Serial }) }
  if ($rows.Count -eq 0) { throw "no hay ningún teléfono: conéctalo por USB con la depuración activada" }
  if ($rows.Count -gt 1) { throw "hay $($rows.Count) teléfonos conectados: elige uno con -Serial" }
  if ($rows[0].State -eq "unauthorized") { throw "el teléfono no ha aceptado este equipo: desbloquéalo y acepta la depuración USB" }
  if ($rows[0].State -ne "device") { throw "el teléfono está en estado '$($rows[0].State)': reconéctalo" }
  return $rows[0].Serial
}

function Get-Prop([string]$Name) {
  $value = ((Invoke-Adb @("shell", "getprop", $Name)) -join "").Trim()
  if (-not $value) { throw "el teléfono no dice $Name" }
  return $value
}

# Lo que anuncia de su Keystore: si está en el hardware y con qué versión, si tiene StrongBox y si limita los usos de una llave.
# Antes de Android 12 lo normal es que no anuncie nada.
function Get-KeystoreFeatures {
  Invoke-Adb @("shell", "pm", "list", "features") | ForEach-Object { $_ } |
    Where-Object { $_ -match "^feature:android\.hardware\.(hardware_keystore|strongbox_keystore|keystore\.)" } |
    ForEach-Object { $_ -replace "^feature:", "" } | Sort-Object
}

function Get-Sha256([string]$Path) {
  return (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
}

# La app instalada: versión, APK y firma. El APK se copia del teléfono a la carpeta temporal y no se guarda.
function Get-InstalledApp([string]$Temp) {
  $paths = @(Invoke-Adb @("shell", "pm", "path", $Package) -AllowFailure | ForEach-Object { $_ } |
      Where-Object { $_ -match "^package:(.+)$" } | ForEach-Object { $_ -replace "^package:", "" })
  if ($paths.Count -eq 0) { throw "$Package no está instalada en el teléfono" }
  if ($paths.Count -gt 1) { throw "$Package está instalada en $($paths.Count) partes: no es el APK del Release" }

  $dump = (Invoke-Adb @("shell", "dumpsys", "package", $Package)) -join "`n"
  if ($dump -notmatch "(?m)^\s*versionName=(\S+)") { throw "dumpsys no dice el versionName de $Package" }
  $versionName = $Matches[1]
  if ($dump -notmatch "(?m)^\s*versionCode=(\d+)") { throw "dumpsys no dice el versionCode de $Package" }
  $versionCode = [int]$Matches[1]
  $debuggable = $dump -match "(?m)^\s*(pkgFlags|flags)=\[[^\]]*\bDEBUGGABLE\b"

  $copy = Join-Path $Temp "instalado.apk"
  $null = Invoke-Adb @("pull", $paths[0], $copy)
  if (-not (Test-Path -LiteralPath $copy)) { throw "no se pudo copiar el APK instalado" }
  $sha256 = Get-Sha256 $copy

  $signature = @(& $script:signerPath verify --print-certs $copy)
  if ($LASTEXITCODE -ne 0) { throw "apksigner no da por buena la firma del APK instalado" }
  $certs = @([regex]::Matches(($signature -join "`n"), "certificate SHA-256 digest: ([0-9a-f]{64})") |
      ForEach-Object { $_.Groups[1].Value } | Sort-Object -Unique)
  if ($certs.Count -ne 1) { throw "se esperaba una sola firma en el APK y hay $($certs.Count)" }
  Remove-Item -LiteralPath $copy

  return [ordered]@{
    package           = $Package
    versionName       = $versionName
    versionCode       = $versionCode
    debuggable        = [bool]$debuggable
    apkSha256         = $sha256
    signingCertSha256 = (($certs[0].ToUpperInvariant() -split "(..)" | Where-Object { $_ }) -join ":")
    releaseApk        = $null
  }
}

# Un MP4 sin su índice (moov) no se puede ver: pasa si la grabación se corta de golpe.
function Test-Mp4([string]$Path) {
  $text = [System.Text.Encoding]::GetEncoding(28591).GetString([System.IO.File]::ReadAllBytes($Path))
  return $text.Contains("ftyp") -and $text.Contains("moov")
}

function Save-Recording([string]$Folder) {
  $remote = "/sdcard/raiz-evidencia-$(Get-Date -Format yyyyMMddHHmmss)"
  $stop = Join-Path $script:work "parar"
  $heads = ((Invoke-Adb @("shell", "settings", "get", "global", "heads_up_notifications_enabled")) -join "").Trim()
  $job = $null
  try {
    $null = Invoke-Adb @("shell", "settings", "put", "global", "heads_up_notifications_enabled", "0")
    $null = Invoke-Adb @("shell", "mkdir", "-p", $remote)
    $job = Start-Job -ArgumentList $script:adbPath, $script:phone, $remote, $stop, $BitRate, $SEGMENT_SECONDS -ScriptBlock {
      param($adb, $phone, $remote, $stop, $bitRate, $seconds)
      $n = 0
      while (-not (Test-Path -LiteralPath $stop)) {
        $n++
        & $adb -s $phone shell screenrecord --bit-rate $bitRate --time-limit $seconds ("{0}/grabacion-{1:d2}.mp4" -f $remote, $n)
        if ($LASTEXITCODE -ne 0) { break }
      }
    }
    $started = $false
    for ($i = 0; -not $started -and $i -lt 30; $i++) {
      Start-Sleep -Milliseconds 500
      $started = @(Invoke-Adb @("shell", "ls", $remote) -AllowFailure | ForEach-Object { $_ } | Where-Object { $_ -match "^grabacion-" }).Count -gt 0
    }
    if (-not $started) { throw "el teléfono no empezó a grabar" }
    if ($RecordSeconds -gt 0) {
      Write-Host "Grabando $RecordSeconds segundos…"
      Start-Sleep -Seconds $RecordSeconds
    } else {
      $null = Read-Host "Grabando. Haz la lista de comprobación y pulsa Enter aquí al terminar"
    }
  } finally {
    Set-Content -LiteralPath $stop -Value "1"
    # SIGINT una sola vez por grabación: con la segunda, screenrecord muere sin escribir el índice.
    for ($i = 0; $job -and $i -lt 4 -and $job.State -eq "Running"; $i++) {
      $null = Invoke-Adb @("shell", "pkill", "-INT", "screenrecord") -AllowFailure
      $null = Wait-Job $job -Timeout 15
    }
    if ($job) { Remove-Job $job -Force }
    if ($heads -eq "" -or $heads -eq "null") {
      $null = Invoke-Adb @("shell", "settings", "delete", "global", "heads_up_notifications_enabled") -AllowFailure
    } else {
      $null = Invoke-Adb @("shell", "settings", "put", "global", "heads_up_notifications_enabled", $heads) -AllowFailure
    }
  }

  $recordings = @()
  $names = @(Invoke-Adb @("shell", "ls", $remote) | ForEach-Object { $_ } | Where-Object { $_ -match "^grabacion-\d+\.mp4$" } | Sort-Object)
  if ($names.Count -eq 0) { throw "el teléfono no grabó nada" }
  foreach ($name in $names) {
    $file = Join-Path $Folder $name
    $null = Invoke-Adb @("pull", "$remote/$name", $file) -AllowFailure
    if (-not (Test-Path -LiteralPath $file) -or -not (Test-Mp4 $file)) {
      throw "$name no se copió o quedó a medias. La grabación sigue en el teléfono, en $remote"
    }
    $bytes = (Get-Item -LiteralPath $file).Length
    if ($bytes -gt 50MB) { Write-Warning "$name pesa $([math]::Round($bytes / 1MB)) MB: GitHub no acepta archivos de más de 100 MB" }
    $recordings += [ordered]@{ file = $name; bytes = $bytes; sha256 = Get-Sha256 $file; edited = $false }
  }
  # Ya copiada y comprobada. La carpeta la creó este script, con la fecha y la hora en el nombre.
  $null = Invoke-Adb @("shell", "rm", "-r", $remote) -AllowFailure
  return , $recordings
}

# Sin BOM y con LF: Set-Content de PowerShell 5.1 no sabe hacerlo.
function Write-Evidence([string]$Path, $Evidence) {
  $json = ((ConvertTo-Json $Evidence -Depth 5) -replace "`r`n", "`n") + "`n"
  [System.IO.File]::WriteAllText($Path, $json, (New-Object System.Text.UTF8Encoding($false)))
}

# Tras tapar un dato personal en una grabación: device.json dice cuál se editó y el SHA-256 nuevo.
function Update-Recordings([string]$Folder) {
  $file = Join-Path $Folder "device.json"
  if (-not (Test-Path -LiteralPath $file)) { throw "no hay device.json en $Out" }
  $text = [System.IO.File]::ReadAllText($file)
  $changed = 0
  foreach ($recording in @(($text | ConvertFrom-Json).recordings)) {
    $video = Join-Path $Folder $recording.file
    if (-not (Test-Path -LiteralPath $video) -or -not (Test-Mp4 $video)) { throw "falta $($recording.file) o no se puede ver" }
    $sha256 = Get-Sha256 $video
    if ($sha256 -eq $recording.sha256) { continue }
    $before = '("file":\s+"{0}",\s+"bytes":\s+)\d+(,\s+"sha256":\s+)"[0-9a-f]{{64}}"(,\s+"edited":\s+)(true|false)' -f [regex]::Escape($recording.file)
    $after = '${{1}}{0}${{2}}"{1}"${{3}}true' -f (Get-Item -LiteralPath $video).Length, $sha256
    $text = [regex]::Replace($text, $before, $after)
    $changed++
  }
  [System.IO.File]::WriteAllText($file, $text, (New-Object System.Text.UTF8Encoding($false)))
  Write-Host "Grabaciones editadas: $changed"
}

$script:work = $null
$partial = $null
try {
  if ($RecordSeconds -lt 0) { throw "-RecordSeconds no puede ser negativo" }
  if ($Apk -and -not (Test-Path -LiteralPath $Apk)) { throw "no existe $Apk" }
  $target = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Out)
  if ($Refresh) {
    Update-Recordings $target
    exit 0
  }
  if ((Test-Path -LiteralPath $target) -and @(Get-ChildItem -LiteralPath $target -Force | Where-Object { $_.Name -ne ".gitkeep" }).Count -gt 0) {
    throw "$Out ya tiene contenido: no se sobrescribe la evidencia"
  }

  $script:adbPath = Find-Adb
  $script:signerPath = Find-ApkSigner
  $script:phone = Select-Phone

  $script:work = Join-Path ([System.IO.Path]::GetTempPath()) "raiz-evidencia-$([guid]::NewGuid().ToString('N'))"
  $null = New-Item -ItemType Directory -Path $script:work
  $parent = Split-Path -Parent $target
  if (-not (Test-Path -LiteralPath $parent)) { $null = New-Item -ItemType Directory -Force -Path $parent }
  $partial = Join-Path $parent ".device-parcial-$([guid]::NewGuid().ToString('N'))"
  $null = New-Item -ItemType Directory -Path $partial

  $capturedAt = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ")
  $device = [ordered]@{
    manufacturer  = Get-Prop "ro.product.manufacturer"
    model         = Get-Prop "ro.product.model"
    android       = Get-Prop "ro.build.version.release"
    sdk           = [int](Get-Prop "ro.build.version.sdk")
    securityPatch = Get-Prop "ro.build.version.security_patch"
    build         = Get-Prop "ro.build.display.id"
    keystore      = @(Get-KeystoreFeatures)
  }
  $app = Get-InstalledApp $script:work
  if ($Apk) {
    $expected = Get-Sha256 $Apk
    if ($expected -ne $app.apkSha256) {
      throw "el APK instalado no es $(Split-Path -Leaf $Apk): el instalado es $($app.apkSha256) y ese archivo, $expected"
    }
    $app.releaseApk = Split-Path -Leaf $Apk
  }
  Write-Host "$($device.manufacturer) $($device.model) · Android $($device.android) · $Package $($app.versionName) ($($app.versionCode))"
  Write-Host "APK   $($app.apkSha256)"
  Write-Host "Firma $($app.signingCertSha256)"
  if ($app.debuggable) { Write-Warning "la app instalada es de depuración: no es un APK de Release" }

  $recordings = @()
  if ($Record) { $recordings = Save-Recording $partial }

  $evidence = [ordered]@{
    schema     = "raiz-device-evidence/2"
    capturedAt = $capturedAt
    device     = $device
    app        = $app
    recordings = @($recordings)
  }
  Write-Evidence (Join-Path $partial "device.json") $evidence

  if (Test-Path -LiteralPath $target) { Remove-Item -LiteralPath $target -Recurse -Force }
  Move-Item -LiteralPath $partial -Destination $target
  $partial = $null
  Write-Host "Evidencia en $Out"
  if ($Record) { Write-Host "Antes de publicarla, mira la grabación entera: no puede salir ningún dato personal." }
  exit 0
} catch {
  Write-Host "ERROR: $($_.Exception.Message)"
  exit 1
} finally {
  foreach ($folder in $partial, $script:work) {
    if ($folder -and (Test-Path -LiteralPath $folder)) { Remove-Item -LiteralPath $folder -Recurse -Force }
  }
}
