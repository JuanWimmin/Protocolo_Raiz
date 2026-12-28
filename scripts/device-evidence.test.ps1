<#
  Tests de scripts/device-evidence.ps1 con un adb y un apksigner de mentira. Corren en Windows
  PowerShell 5.1 y en PowerShell 7 (.github/workflows/device-evidence.yml). No necesitan teléfono.

  Uso: powershell -ExecutionPolicy Bypass -File scripts\device-evidence.test.ps1
#>
Set-StrictMode -Version 2.0
$ErrorActionPreference = "Stop"
$PSNativeCommandUseErrorActionPreference = $false

$script = Join-Path $PSScriptRoot "device-evidence.ps1"
$engine = (Get-Process -Id $PID).Path
$root = Join-Path ([System.IO.Path]::GetTempPath()) "raiz-evidencia-test-$([guid]::NewGuid().ToString('N'))"
$null = New-Item -ItemType Directory -Path $root
$SERIAL = "ZY22SERIEPRIVADA"
$CERT = "ab0f" + ("1c" * 30)

# El adb de mentira: lee el teléfono de la carpeta FAKE_PHONE y apunta cada llamada en calls.log.
$fakeAdb = Join-Path $root "adb.ps1"
@'
$phone = $env:FAKE_PHONE
Add-Content -LiteralPath (Join-Path $phone "calls.log") -Value ($args -join " ")
function Read-State([string]$Name) {
  $file = Join-Path $phone $Name
  if (Test-Path -LiteralPath $file) { return (Get-Content -LiteralPath $file) }
}
if ($args[0] -eq "devices") { Read-State "devices.txt"; exit 0 }
if ($args[0] -ne "-s") { exit 90 }
$rest = @($args | Select-Object -Skip 2)
if ($rest[0] -eq "pull") {
  $from = if ($rest[1] -like "*/base.apk") { "installed.apk" } else { Split-Path -Leaf $rest[1] }
  $file = Join-Path $phone $from
  if (-not (Test-Path -LiteralPath $file)) { exit 1 }
  Copy-Item -LiteralPath $file -Destination $rest[2]
  exit 0
}
if ($rest[0] -ne "shell") { exit 91 }
$command = @($rest | Select-Object -Skip 1)
switch ($command[0]) {
  "getprop" { (Read-State "props.txt") | Where-Object { $_ -like "$($command[1])=*" } | ForEach-Object { $_.Split("=")[1] }; exit 0 }
  "pm" {
    if ($command[1] -eq "list" -and $command[2] -eq "features") { Read-State "features.txt"; exit 0 }
    $paths = Read-State "paths.txt"; if (-not $paths) { exit 1 }; $paths; exit 0
  }
  "dumpsys" { Read-State "dumpsys.txt"; exit 0 }
  "settings" {
    $file = Join-Path $phone "heads-up.txt"
    if ($command[1] -eq "get") { Get-Content -LiteralPath $file }
    if ($command[1] -eq "put") { Set-Content -LiteralPath $file -Value $command[4] }
    if ($command[1] -eq "delete") { Set-Content -LiteralPath $file -Value "null" }
    exit 0
  }
  "mkdir" { exit 0 }
  "rm" { Get-ChildItem -LiteralPath $phone -Filter "grabacion-*.mp4" | Remove-Item; exit 0 }
  "ls" { Get-ChildItem -LiteralPath $phone -Filter "grabacion-*.mp4" | ForEach-Object { $_.Name }; exit 0 }
  "pkill" { Set-Content -LiteralPath (Join-Path $phone "sigint") -Value "1"; exit 0 }
  "screenrecord" {
    if (Test-Path -LiteralPath (Join-Path $phone "cannot-record")) { exit 1 }
    $name = Split-Path -Leaf $command[-1]
    Set-Content -LiteralPath (Join-Path $phone $name) -Value ""
    Set-Content -LiteralPath (Join-Path $phone "heads-up-while-recording.txt") -Value (Read-State "heads-up.txt")
    $sigint = Join-Path $phone "sigint"
    # El primer trozo llega a su tope; los demás duran hasta la señal.
    for ($i = 0; $i -lt 300 -and -not (Test-Path -LiteralPath $sigint); $i++) {
      if ($name -eq "grabacion-01.mp4" -and $i -ge 5) { break }
      Start-Sleep -Milliseconds 100
    }
    $index = if (Test-Path -LiteralPath (Join-Path $phone "truncate")) { "" } else { "moov" }
    Set-Content -LiteralPath (Join-Path $phone $name) -Value "....ftypisom $name $index"
    exit 0
  }
}
exit 92
'@ | Set-Content -LiteralPath $fakeAdb -Encoding UTF8

$fakeSigner = Join-Path $root "apksigner.ps1"
@"
if (`$env:FAKE_BAD_SIGNATURE) { exit 1 }
"Signer #1 certificate DN: CN=RAIZ"
"Signer #1 certificate SHA-256 digest: $CERT"
"Signer #1 certificate SHA-1 digest: $("0" * 40)"
exit 0
"@ | Set-Content -LiteralPath $fakeSigner -Encoding UTF8

$script:failures = 0
$script:checks = 0
function Assert-That([bool]$Condition, [string]$What) {
  $script:checks++
  if (-not $Condition) { $script:failures++; Write-Host "  FALLA: $What" }
}

# Un teléfono con la app del Release instalada; cada caso cambia lo que necesita.
function New-Phone([string]$Name) {
  $phone = Join-Path $root "phone-$Name"
  $null = New-Item -ItemType Directory -Path $phone
  Set-Content -LiteralPath (Join-Path $phone "devices.txt") -Value "* daemon started successfully", "List of devices attached", "$SERIAL`tdevice", ""
  Set-Content -LiteralPath (Join-Path $phone "props.txt") -Value "ro.product.manufacturer=motorola", "ro.product.model=moto g04",
    "ro.build.version.release=14", "ro.build.version.sdk=34", "ro.build.version.security_patch=2026-10-01", "ro.build.display.id=ULA34.89-193"
  Set-Content -LiteralPath (Join-Path $phone "features.txt") -Value "feature:reqGlEsVersion=0x30002", "feature:android.hardware.wifi",
    "feature:android.hardware.keystore.app_attest_key", "feature:android.hardware.hardware_keystore=200"
  Set-Content -LiteralPath (Join-Path $phone "paths.txt") -Value "package:/data/app/~~a==/com.raiz.app-b==/base.apk"
  Set-Content -LiteralPath (Join-Path $phone "dumpsys.txt") -Value "Packages:", "    versionCode=50021 minSdk=26 targetSdk=35",
    "    versionName=0.5.0-beta.1", "    flags=[ HAS_CODE ALLOW_CLEAR_USER_DATA ]"
  Set-Content -LiteralPath (Join-Path $phone "installed.apk") -Value "apk de mentira"
  Set-Content -LiteralPath (Join-Path $phone "heads-up.txt") -Value "1"
  return $phone
}

function Invoke-Script([string]$Phone, [string]$Out, [string[]]$Extra = @(), [switch]$Enter, [string]$Adb = $fakeAdb) {
  $env:FAKE_PHONE = $Phone
  $all = @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $script, "-Out", $Out, "-Adb", $Adb, "-ApkSigner", $fakeSigner) + $Extra
  # También lo que salga por el canal de errores, que en la consola se ve igual.
  $ErrorActionPreference = "Continue"
  $lines = @($(if ($Enter) { "" | & $engine @all 2>&1 } else { & $engine @all 2>&1 }) | ForEach-Object { "$_" })
  return [pscustomobject]@{ Code = $LASTEXITCODE; Text = ($lines -join "`n") }
}

function Test-Failure([string]$What, [string]$Phone, [string]$Message, [string[]]$Extra = @()) {
  $out = Join-Path $Phone "out/device"
  $run = Invoke-Script $Phone $out $Extra
  Assert-That ($run.Code -eq 1) "${What}: sale con 1 (salió con $($run.Code): $($run.Text))"
  Assert-That ($run.Text -match $Message) "${What}: dice '$Message' (dijo: $($run.Text))"
  Assert-That (-not (Test-Path -LiteralPath $out)) "${What}: no deja carpeta de evidencia"
  $partial = @(Get-ChildItem -LiteralPath (Join-Path $Phone "out") -Force -ErrorAction SilentlyContinue)
  Assert-That ($partial.Count -eq 0) "${What}: no deja restos"
}

try {
  Write-Host "1. Sin grabación: los datos del teléfono y de la app"
  $phone = New-Phone "datos"
  $out = Join-Path $phone "out/device"
  $run = Invoke-Script $phone $out
  Assert-That ($run.Code -eq 0) "sale con 0: $($run.Text)"
  $json = Get-Content -Raw -LiteralPath (Join-Path $out "device.json")
  $evidence = $json | ConvertFrom-Json
  Assert-That ($evidence.schema -eq "raiz-device-evidence/2") "el esquema"
  # ConvertFrom-Json de PowerShell 7 convierte la fecha: se mira el texto.
  Assert-That ($json -match '"capturedAt":\s+"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ"') "la fecha, en UTC"
  Assert-That ($evidence.device.model -eq "moto g04" -and $evidence.device.android -eq "14" -and $evidence.device.sdk -eq 34) "el modelo y el Android"
  Assert-That ($evidence.device.securityPatch -match "2026") "el parche de seguridad"
  Assert-That ((@($evidence.device.keystore) -join " ") -eq "android.hardware.hardware_keystore=200 android.hardware.keystore.app_attest_key") "lo que dice de su Keystore, y nada más"
  Assert-That ($evidence.app.versionName -eq "0.5.0-beta.1" -and $evidence.app.versionCode -eq 50021) "la versión instalada"
  $expected = (Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $phone "installed.apk")).Hash.ToLowerInvariant()
  Assert-That ($evidence.app.apkSha256 -eq $expected) "el SHA-256 del APK instalado"
  Assert-That ($evidence.app.signingCertSha256 -match "^AB:0F(:1C){30}$") "la huella de la firma"
  Assert-That ($evidence.app.debuggable -eq $false -and $null -eq $evidence.app.releaseApk) "no es de depuración y no se comparó con el Release"
  Assert-That (@($evidence.recordings).Count -eq 0) "sin grabaciones"
  Assert-That (@(Get-ChildItem -LiteralPath $out -Force).Count -eq 1) "solo device.json"
  Assert-That (-not ($json + $run.Text).Contains($SERIAL)) "el número de serie no sale"
  $bytes = [System.IO.File]::ReadAllBytes((Join-Path $out "device.json"))
  Assert-That ($bytes[0] -eq 0x7B -and -not ($bytes -contains 13)) "sin BOM y con LF"
  # Uno de antes de Android 12 no anuncia nada, y al que cobra le basta Android 8.
  $phone = New-Phone "sin-keystore"; Set-Content -LiteralPath (Join-Path $phone "features.txt") -Value "feature:android.hardware.wifi"
  $out = Join-Path $phone "out/device"
  $run = Invoke-Script $phone $out
  Assert-That ($run.Code -eq 0) "sin noticias del Keystore: sale con 0: $($run.Text)"
  Assert-That ((Get-Content -Raw -LiteralPath (Join-Path $out "device.json")) -match '"keystore":\s+\[\s*\]') "y lo dice con una lista vacía"

  Write-Host "2. El APK del Release: el mismo, y otro"
  $phone = New-Phone "apk"
  $release = Join-Path $phone "raiz-0.5.0-beta.1.apk"
  Copy-Item -LiteralPath (Join-Path $phone "installed.apk") -Destination $release
  $out = Join-Path $phone "out/device"
  $run = Invoke-Script $phone $out @("-Apk", $release)
  Assert-That ($run.Code -eq 0) "el mismo: sale con 0: $($run.Text)"
  Assert-That ((Get-Content -Raw -LiteralPath (Join-Path $out "device.json") | ConvertFrom-Json).app.releaseApk -eq "raiz-0.5.0-beta.1.apk") "dice con cuál se comparó"
  $phone = New-Phone "otro-apk"
  $release = Join-Path $phone "raiz-0.5.0-beta.1.apk"
  Set-Content -LiteralPath $release -Value "otro"
  Test-Failure "otro APK" $phone "el APK instalado no es raiz-0.5.0-beta.1.apk" @("-Apk", $release)
  Test-Failure "un APK que no existe" (New-Phone "sin-apk") "no existe" @("-Apk", (Join-Path $root "nada.apk"))

  Write-Host "3. Con grabación: dos trozos, y los avisos vuelven a como estaban"
  foreach ($before in "1", "null") {
    $phone = New-Phone "graba-$before"
    Set-Content -LiteralPath (Join-Path $phone "heads-up.txt") -Value $before
    $out = Join-Path $phone "out/device"
    $null = New-Item -ItemType Directory -Force -Path $out
    Set-Content -LiteralPath (Join-Path $out ".gitkeep") -Value ""
    $run = Invoke-Script $phone $out @("-Record", "-RecordSeconds", "6")
    Assert-That ($run.Code -eq 0) "($before) sale con 0: $($run.Text)"
    $recordings = @((Get-Content -Raw -LiteralPath (Join-Path $out "device.json") | ConvertFrom-Json).recordings)
    Assert-That ($recordings.Count -ge 2) "($before) sigue en otro trozo al llegar al tope: $($recordings.Count)"
    foreach ($recording in $recordings) {
      $file = Join-Path $out $recording.file
      Assert-That ((Get-FileHash -Algorithm SHA256 -LiteralPath $file).Hash -eq $recording.sha256) "($before) el SHA-256 de $($recording.file)"
    }
    Assert-That ((Get-Content -LiteralPath (Join-Path $phone "heads-up-while-recording.txt")) -eq "0") "($before) sin avisos emergentes mientras graba"
    Assert-That ((Get-Content -LiteralPath (Join-Path $phone "heads-up.txt")) -eq $before) "($before) los avisos vuelven a como estaban"
    Assert-That (@(Get-ChildItem -LiteralPath $phone -Filter "grabacion-*.mp4").Count -eq 0) "($before) no deja la grabación en el teléfono"
  }

  Write-Host "4. Grabar hasta pulsar Enter"
  $phone = New-Phone "enter"
  $out = Join-Path $phone "out/device"
  $run = Invoke-Script $phone $out @("-Record") -Enter
  Assert-That ($run.Code -eq 0) "sale con 0: $($run.Text)"
  Assert-That (Test-Path -LiteralPath (Join-Path $out "grabacion-01.mp4")) "deja la grabación"

  Write-Host "5. Una grabación a medias falla y no se borra del teléfono"
  $phone = New-Phone "medias"
  Set-Content -LiteralPath (Join-Path $phone "truncate") -Value "1"
  Test-Failure "a medias" $phone "sigue en el teléfono, en /sdcard/raiz-evidencia-" @("-Record", "-RecordSeconds", "3")
  Assert-That (@(Get-ChildItem -LiteralPath $phone -Filter "grabacion-*.mp4").Count -ge 1) "la grabación sigue en el teléfono"
  Assert-That ((Get-Content -LiteralPath (Join-Path $phone "heads-up.txt")) -eq "1") "los avisos vuelven aunque falle"

  $phone = New-Phone "no-graba"
  Set-Content -LiteralPath (Join-Path $phone "cannot-record") -Value "1"
  Test-Failure "no graba" $phone "no empez. a grabar" @("-Record", "-RecordSeconds", "1")
  Assert-That ((Get-Content -LiteralPath (Join-Path $phone "heads-up.txt")) -eq "1") "los avisos vuelven aunque no grabe"

  Write-Host "6. Lo que no puede pasar por bueno"
  $phone = New-Phone "ninguno"; Set-Content -LiteralPath (Join-Path $phone "devices.txt") -Value "List of devices attached", ""
  Test-Failure "sin teléfono" $phone "no hay ning.n tel.fono"
  $phone = New-Phone "dos"; Add-Content -LiteralPath (Join-Path $phone "devices.txt") -Value "OTRO`tdevice"
  Test-Failure "dos teléfonos" $phone "hay 2 tel.fonos"
  $run = Invoke-Script $phone (Join-Path $phone "out/device") @("-Serial", $SERIAL)
  Assert-That ($run.Code -eq 0) "dos teléfonos y uno elegido: sale con 0: $($run.Text)"
  $phone = New-Phone "sin-permiso"; Set-Content -LiteralPath (Join-Path $phone "devices.txt") -Value "List of devices attached", "$SERIAL`tunauthorized"
  Test-Failure "sin autorizar" $phone "no ha aceptado este equipo"
  # Un programa de verdad, no otro script: lo que escribe por el canal de errores va directo a la consola.
  $lostAdb = Join-Path $root "adb-lost.cmd"
  Set-Content -LiteralPath $lostAdb -Encoding ASCII -Value "@echo off", "if ""%1""==""devices"" (type ""%FAKE_PHONE%\devices.txt"" & exit /b 0)",
    "echo adb: device '%2' not found 1>&2", "exit /b 1"
  $phone = New-Phone "perdido"
  $run = Invoke-Script $phone (Join-Path $phone "out/device") -Adb $lostAdb
  Assert-That ($run.Code -eq 1 -and $run.Text -match "sali. con 1") "adb pierde el teléfono: falla: $($run.Text)"
  Assert-That (-not $run.Text.Contains($SERIAL)) "y el número de serie no sale: $($run.Text)"
  $phone = New-Phone "sin-app"; Set-Content -LiteralPath (Join-Path $phone "paths.txt") -Value ""
  Test-Failure "sin la app" $phone "no est. instalada"
  $phone = New-Phone "partida"; Add-Content -LiteralPath (Join-Path $phone "paths.txt") -Value "package:/data/app/~~a==/com.raiz.app-b==/split_config.apk"
  Test-Failure "app en partes" $phone "instalada en 2 partes"
  $phone = New-Phone "firma"
  $env:FAKE_BAD_SIGNATURE = "1"
  try { Test-Failure "firma mala" $phone "no da por buena la firma" } finally { $env:FAKE_BAD_SIGNATURE = $null }

  Write-Host "7. Una app de depuración se guarda como tal"
  $phone = New-Phone "debug"
  Set-Content -LiteralPath (Join-Path $phone "dumpsys.txt") -Value "    versionCode=50000 minSdk=26", "    versionName=0.5.0", "    flags=[ DEBUGGABLE HAS_CODE ]"
  $out = Join-Path $phone "out/device"
  $run = Invoke-Script $phone $out
  Assert-That ($run.Code -eq 0 -and $run.Text -match "es de depuraci.n") "avisa: $($run.Text)"
  Assert-That ((Get-Content -Raw -LiteralPath (Join-Path $out "device.json") | ConvertFrom-Json).app.debuggable -eq $true) "lo guarda"

  Write-Host "8. No pisa la evidencia que ya hay"
  $phone = New-Phone "pisar"
  $out = Join-Path $phone "out/device"
  $null = New-Item -ItemType Directory -Force -Path $out
  Set-Content -LiteralPath (Join-Path $out "device.json") -Value "la de antes"
  $run = Invoke-Script $phone $out
  Assert-That ($run.Code -eq 1 -and $run.Text -match "ya tiene contenido") "falla: $($run.Text)"
  Assert-That ((Get-Content -LiteralPath (Join-Path $out "device.json")) -eq "la de antes") "la de antes sigue igual"

  Write-Host "9. Una grabación tapada después queda marcada"
  $phone = New-Phone "tapar"
  $out = Join-Path $phone "out/device"
  $run = Invoke-Script $phone $out @("-Record", "-RecordSeconds", "4")
  Assert-That ($run.Code -eq 0) "graba: $($run.Text)"
  $file = Join-Path $out "device.json"
  $first = Get-Content -Raw -LiteralPath $file
  $run = Invoke-Script $phone $out @("-Refresh")
  Assert-That ($run.Code -eq 0 -and (Get-Content -Raw -LiteralPath $file) -eq $first) "sin cambios, device.json queda igual: $($run.Text)"
  Set-Content -LiteralPath (Join-Path $out "grabacion-01.mp4") -Value "....ftypisom tapada moov"
  $run = Invoke-Script $phone $out @("-Refresh")
  Assert-That ($run.Code -eq 0) "con cambios, sale con 0: $($run.Text)"
  $text = Get-Content -Raw -LiteralPath $file
  $recordings = @(($text | ConvertFrom-Json).recordings)
  $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $out "grabacion-01.mp4")).Hash
  Assert-That ($recordings[0].edited -eq $true -and $recordings[0].sha256 -eq $hash -and $recordings[0].bytes -eq (Get-Item -LiteralPath (Join-Path $out "grabacion-01.mp4")).Length) "la tapada lleva su SHA-256, su tamaño y la marca"
  Assert-That (@($recordings | Select-Object -Skip 1 | Where-Object { $_.edited }).Count -eq 0) "las demás siguen igual"
  Assert-That (($text -split "`n").Count -eq ($first -split "`n").Count) "no cambia nada más"
  Set-Content -LiteralPath (Join-Path $out "grabacion-01.mp4") -Value "cortada"
  $run = Invoke-Script $phone $out @("-Refresh")
  Assert-That ($run.Code -eq 1 -and (Get-Content -Raw -LiteralPath $file) -eq $text) "una que no se puede ver falla y no cambia nada: $($run.Text)"

  Write-Host "10. Nunca instala, desinstala ni borra datos de la app"
  $calls = @(Get-ChildItem -Path $root -Recurse -Filter "calls.log" | ForEach-Object { Get-Content -LiteralPath $_.FullName })
  Assert-That ($calls.Count -gt 50) "hay llamadas que mirar: $($calls.Count)"
  Assert-That (@($calls | Where-Object { $_ -match "install|pm clear|force-stop|am " }).Count -eq 0) "ninguna toca la app"
} finally {
  $env:FAKE_PHONE = $null
  Remove-Item -LiteralPath $root -Recurse -Force
}

Write-Host "$($script:checks) comprobaciones, $($script:failures) fallos (PowerShell $($PSVersionTable.PSVersion))"
if ($script:failures -gt 0) { exit 1 }
exit 0
