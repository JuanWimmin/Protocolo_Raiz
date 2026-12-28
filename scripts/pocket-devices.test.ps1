<#
  Tests de scripts/pocket-devices.ps1 con un adb y un lector de QR de mentira. Corren en Windows
  PowerShell 5.1 y en PowerShell 7 (.github/workflows/device-evidence.yml). No necesitan teléfono.

  Uso: powershell -ExecutionPolicy Bypass -File scripts\pocket-devices.test.ps1
#>
Set-StrictMode -Version 2.0
$ErrorActionPreference = "Stop"
$PSNativeCommandUseErrorActionPreference = $false

$script = Join-Path $PSScriptRoot "pocket-devices.ps1"
$engine = (Get-Process -Id $PID).Path
$root = Join-Path ([System.IO.Path]::GetTempPath()) "raiz-telefonos-test-$([guid]::NewGuid().ToString('N'))"
$null = New-Item -ItemType Directory -Path $root
$PAYER = "ZY22SERIEPRIVADA"
$MERCHANT = "R5SERIEPRIVADA"
$QR = "raiz:sobre:2:" + ("aB3_-x" * 72)

# El adb de mentira: cada teléfono es una carpeta con su serie. Apunta cada llamada en calls.log.
$fakeAdb = Join-Path $root "adb.ps1"
@'
Add-Content -LiteralPath (Join-Path $env:FAKE_PHONES "calls.log") -Value ($args -join " ")
if ($args[0] -eq "devices") { Get-Content -LiteralPath (Join-Path $env:FAKE_PHONES "devices.txt"); exit 0 }
if ($args[0] -ne "-s") { exit 90 }
$phone = Join-Path $env:FAKE_PHONES $args[1]
$rest = @($args | Select-Object -Skip 2)
$command = "$rest"
if ($command -like "shell getprop *") { Get-Content -LiteralPath (Join-Path $phone "props.txt") | Where-Object { $_ -like "$($rest[2])=*" } | ForEach-Object { $_.Split("=")[1] }; exit 0 }
if ($command -eq "shell settings get global airplane_mode_on") { Get-Content -LiteralPath (Join-Path $phone "airplane.txt"); exit 0 }
if ($command -eq "shell settings get global wifi_on") { Get-Content -LiteralPath (Join-Path $phone "wifi.txt"); exit 0 }
if ($command -eq "shell dumpsys connectivity") { Get-Content -LiteralPath (Join-Path $phone "connectivity.txt"); exit 0 }
if ($command -like "shell screencap -p *") { Copy-Item -LiteralPath (Join-Path $phone "screen.txt") -Destination (Join-Path $phone (Split-Path -Leaf $rest[3])); exit 0 }
if ($rest[0] -eq "pull") {
  if (Test-Path -LiteralPath (Join-Path $phone "cannot-pull")) { exit 1 }
  Copy-Item -LiteralPath (Join-Path $phone (Split-Path -Leaf $rest[1])) -Destination $rest[2]
  Add-Content -LiteralPath (Join-Path $env:FAKE_PHONES "pulled.txt") -Value $rest[2]
  exit 0
}
if ($command -like "shell rm -f /sdcard/raiz-qr-*") { if (Test-Path -LiteralPath (Join-Path $phone "cannot-rm")) { exit 1 }; Remove-Item -LiteralPath (Join-Path $phone (Split-Path -Leaf $rest[3])); exit 0 }
exit 92
'@ | Set-Content -LiteralPath $fakeAdb -Encoding UTF8

# El Python de mentira: la pantalla de estos teléfonos es un archivo con lo que diría su QR.
$fakePython = Join-Path $root "python.ps1"
@'
if ((Split-Path -Leaf $args[0]) -ne "read_qr.py") { exit 93 }
$text = Get-Content -Raw -LiteralPath $args[1]
if (-not $text) { exit 1 }
$text
exit 0
'@ | Set-Content -LiteralPath $fakePython -Encoding UTF8

$script:failures = 0
$script:checks = 0
function Assert-That([bool]$Condition, [string]$What) {
  $script:checks++
  if (-not $Condition) { $script:failures++; Write-Host "  FALLA: $What" }
}

# Los dos teléfonos en modo avión, y en la pantalla del que paga, el QR de un pago. Cada caso cambia lo que necesita.
function New-Phones([string]$Name) {
  $phones = Join-Path $root $Name
  $models = @{ $PAYER = "motorola", "moto g04", "14"; $MERCHANT = "samsung", "SM-X520", "16" }
  foreach ($serial in $PAYER, $MERCHANT) {
    $phone = Join-Path $phones $serial
    $null = New-Item -ItemType Directory -Force -Path $phone
    Set-Content -LiteralPath (Join-Path $phone "props.txt") -Value "ro.product.manufacturer=$($models[$serial][0])",
      "ro.product.model=$($models[$serial][1])", "ro.build.version.release=$($models[$serial][2])"
    Set-Content -LiteralPath (Join-Path $phone "airplane.txt") -Value "1"
    Set-Content -LiteralPath (Join-Path $phone "wifi.txt") -Value "3"
    Set-Content -LiteralPath (Join-Path $phone "connectivity.txt") -Value "NetworkProviders for:", "", "Active default network: none", "Current Networks:"
    Set-Content -LiteralPath (Join-Path $phone "screen.txt") -Value $QR
  }
  Set-Content -LiteralPath (Join-Path $phones "devices.txt") -Value "* daemon started successfully", "List of devices attached", "$PAYER`tdevice", "$MERCHANT`tdevice", ""
  return $phones
}

function Invoke-Script([string]$Phones, [string]$Out, [string[]]$Extra, [string]$Adb = $fakeAdb) {
  $env:FAKE_PHONES = $Phones
  $all = @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $script, "-Out", $Out, "-Adb", $Adb) + $Extra
  # También lo que salga por el canal de errores, que en la consola se ve igual.
  $ErrorActionPreference = "Continue"
  $lines = @(& $engine @all 2>&1 | ForEach-Object { "$_" })
  return [pscustomobject]@{ Code = $LASTEXITCODE; Text = ($lines -join "`n") }
}

function Test-Failure([string]$What, [string]$Phones, [string]$Message, [string[]]$Extra, [string]$Adb = $fakeAdb) {
  $out = Join-Path $Phones "salida"
  $run = Invoke-Script $Phones $out $Extra $Adb
  Assert-That ($run.Code -eq 1) "${What}: sale con 1 (salió con $($run.Code): $($run.Text))"
  Assert-That ($run.Text -match $Message) "${What}: dice '$Message' (dijo: $($run.Text))"
  Assert-That (-not (Test-Path -LiteralPath $out)) "${What}: no escribe nada"
  Test-NoTraces $What $Phones $run.Text
}

# Ni las series ni el texto del pago salen por la pantalla, y la captura no se queda en ningún sitio.
function Test-NoTraces([string]$What, [string]$Phones, [string]$Text) {
  foreach ($private in $PAYER, $MERCHANT, $QR.Substring(13, 40)) { Assert-That (-not $Text.Contains($private)) "${What}: enseña $private" }
  Assert-That (@(Get-ChildItem -Path $Phones -Recurse -Filter "raiz-qr-*").Count -eq 0) "${What}: la captura sigue en el teléfono"
  $pulled = Join-Path $Phones "pulled.txt"
  if (Test-Path -LiteralPath $pulled) {
    Assert-That (@(Get-Content -LiteralPath $pulled | Where-Object { Test-Path -LiteralPath $_ }).Count -eq 0) "${What}: la captura sigue en el PC"
  }
}

$read = @("-Envelope", "-Python", $fakePython)
try {
  Write-Host "1. Los dos sin red"
  $phones = New-Phones "sin-red"
  $out = Join-Path $phones "sin-red.json"
  $run = Invoke-Script $phones $out @("-Offline")
  Assert-That ($run.Code -eq 0) "sale con 0: $($run.Text)"
  $json = Get-Content -Raw -LiteralPath $out
  $evidence = $json | ConvertFrom-Json
  Assert-That ($evidence.schema -eq "raiz-offline-check/1") "el esquema"
  # ConvertFrom-Json de PowerShell 7 convierte la fecha: se mira el texto.
  Assert-That ($json -match '"checkedAt":\s+"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ"') "la fecha, en UTC"
  Assert-That ((@($evidence.phones | ForEach-Object { "$($_.manufacturer) $($_.model) $($_.android)" }) -join ", ") -eq "motorola moto g04 14, samsung SM-X520 16") "los dos teléfonos"
  Assert-That (@($evidence.phones | Where-Object { $_.airplaneMode -eq $true -and $_.wifi -eq $false -and $null -eq $_.activeNetwork }).Count -eq 2) "en modo avión, sin wifi y sin red"
  Assert-That (-not ($json.Contains($PAYER) -or $json.Contains($MERCHANT))) "las series no se guardan"
  $bytes = [System.IO.File]::ReadAllBytes($out)
  Assert-That ($bytes[0] -eq 0x7B -and -not ($bytes -contains 13)) "sin BOM y con LF"
  Test-NoTraces "sin red" $phones $run.Text

  Write-Host "2. Uno con red"
  $phones = New-Phones "sin-avion"; Set-Content -LiteralPath (Join-Path $phones "$MERCHANT/airplane.txt") -Value "0"
  Test-Failure "sin modo avión" $phones "SM-X520 no est. en modo avi.n" @("-Offline")
  foreach ($on in "1", "2") {
    $phones = New-Phones "wifi-$on"; Set-Content -LiteralPath (Join-Path $phones "$PAYER/wifi.txt") -Value $on
    Test-Failure "modo avión con el wifi encendido, y todavía sin conectar ($on)" $phones "moto g04 tiene el wifi encendido" @("-Offline")
  }
  $phones = New-Phones "red"; Set-Content -LiteralPath (Join-Path $phones "$PAYER/connectivity.txt") -Value "Active default network: 105"
  Test-Failure "modo avión con otra red" $phones "moto g04 est. en modo avi.n y tiene una red activa" @("-Offline")
  $phones = New-Phones "callado"; Set-Content -LiteralPath (Join-Path $phones "$PAYER/connectivity.txt") -Value "nada"
  Test-Failure "no dice si tiene red" $phones "moto g04 no dice si tiene red" @("-Offline")
  $phones = New-Phones "uno"; Set-Content -LiteralPath (Join-Path $phones "devices.txt") -Value "List of devices attached", "$PAYER`tdevice", ""
  Test-Failure "falta uno" $phones "conectados: 1. Tienen que ser 2" @("-Offline")
  $phones = New-Phones "sin-permiso"; Set-Content -LiteralPath (Join-Path $phones "devices.txt") -Value "$PAYER`tdevice", "$MERCHANT`tunauthorized"
  Test-Failure "uno sin autorizar" $phones "no ha aceptado este equipo" @("-Offline")

  Write-Host "3. El QR del pago"
  $phones = New-Phones "qr"
  $out = Join-Path $phones "sobre.txt"
  $run = Invoke-Script $phones $out ($read + @("-Serial", $PAYER))
  Assert-That ($run.Code -eq 0) "sale con 0: $($run.Text)"
  Assert-That ([System.IO.File]::ReadAllText($out) -ceq $QR) "su texto, tal cual"
  Assert-That ([System.IO.File]::ReadAllBytes($out).Length -eq 445) "y nada más"
  Assert-That ($run.Text -match "moto g04") "dice de qué teléfono: $($run.Text)"
  Test-NoTraces "el QR" $phones $run.Text

  Write-Host "4. Lo que no es el QR de un pago"
  $phones = New-Phones "sin-qr"; Set-Content -LiteralPath (Join-Path $phones "$PAYER/screen.txt") -Value "" -NoNewline
  Test-Failure "sin QR" $phones "no se pudo leer ning.n QR" ($read + @("-Serial", $PAYER))
  foreach ($other in @{ Name = "otro-qr"; Text = "web+stellar:pay?destination=GD" }, @{ Name = "version"; Text = $QR.Replace(":2:", ":3:") }, @{ Name = "cortado"; Text = $QR.Substring(0, 444) }) {
    $phones = New-Phones $other.Name; Set-Content -LiteralPath (Join-Path $phones "$PAYER/screen.txt") -Value $other.Text
    Test-Failure $other.Name $phones "no es el de un pago sin se.al" ($read + @("-Serial", $PAYER))
  }
  $phones = New-Phones "no-copia"; Set-Content -LiteralPath (Join-Path $phones "$PAYER/cannot-pull") -Value "1"
  Test-Failure "la captura no se copia" $phones "sali. con 1" ($read + @("-Serial", $PAYER))
  $phones = New-Phones "no-borra"; Set-Content -LiteralPath (Join-Path $phones "$PAYER/cannot-rm") -Value "1"
  $run = Invoke-Script $phones (Join-Path $phones "salida") ($read + @("-Serial", $PAYER))
  Assert-That ($run.Code -eq 1 -and $run.Text -match "puede seguir en el tel.fono, en /sdcard/raiz-qr-\d+\.png") "la captura no se borra: dice dónde está: $($run.Text)"
  Assert-That (-not (Test-Path -LiteralPath (Join-Path $phones "salida"))) "la captura no se borra: no escribe nada"
  Assert-That (@(Get-Content -LiteralPath (Join-Path $phones "pulled.txt") | Where-Object { Test-Path -LiteralPath $_ }).Count -eq 0) "la captura no se borra: la del PC, sí"
  # Un programa de verdad, no otro script: lo que escribe por el canal de errores va directo a la consola.
  $lostAdb = Join-Path $root "adb-lost.cmd"
  Set-Content -LiteralPath $lostAdb -Encoding ASCII -Value "@echo off", "if ""%1""==""devices"" (type ""%FAKE_PHONES%\devices.txt"" & exit /b 0)",
    "echo adb: device '%2' not found 1>&2", "exit /b 1"
  Test-Failure "adb pierde el teléfono al leer el QR" (New-Phones "perdido-qr") "sali. con 1" ($read + @("-Serial", $PAYER)) $lostAdb
  Test-Failure "adb pierde el teléfono al mirar la red" (New-Phones "perdido-red") "sali. con 1" @("-Offline") $lostAdb
  $phones = New-Phones "cual"
  Test-Failure "dos teléfonos y ninguno elegido" $phones "elige uno con -Serial" $read
  Test-Failure "uno que no está" $phones "no hay ning.n tel.fono" ($read + @("-Serial", "NADIE"))

  Write-Host "5. No pisa lo que ya hay"
  $phones = New-Phones "pisar"
  $out = Join-Path $phones "sobre.txt"
  Set-Content -LiteralPath $out -Value "el de antes"
  $run = Invoke-Script $phones $out ($read + @("-Serial", $PAYER))
  Assert-That ($run.Code -eq 1 -and $run.Text -match "ya existe") "falla: $($run.Text)"
  Assert-That ((Get-Content -LiteralPath $out) -eq "el de antes") "el de antes sigue igual"

  Write-Host "6. No toca la app ni los ajustes del teléfono"
  $calls = @(Get-ChildItem -Path $root -Recurse -Filter "calls.log" | ForEach-Object { Get-Content -LiteralPath $_.FullName })
  Assert-That ($calls.Count -gt 30) "hay llamadas que mirar: $($calls.Count)"
  Assert-That (@($calls | Where-Object { $_ -match "install| pm | am |settings put|input " }).Count -eq 0) "ninguna cambia nada"
} finally {
  $env:FAKE_PHONES = $null
  Remove-Item -LiteralPath $root -Recurse -Force
}

Write-Host "$($script:checks) comprobaciones, $($script:failures) fallos (PowerShell $($PSVersionTable.PSVersion))"
if ($script:failures -gt 0) { exit 1 }
exit 0
