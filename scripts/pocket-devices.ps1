<#
.SYNOPSIS
  Lo que se hace desde el PC en el guion de los dos teléfonos sin señal (docs/checklist-offline.md).

.DESCRIPTION
  Con los teléfonos conectados por USB y la depuración aceptada, hace una de estas dos cosas y deja
  el resultado en -Out:

    -Offline    comprueba que ninguno tiene red. No basta con el modo avión, porque con él puesto se
                puede encender el wifi: mira también que esté apagado y que no haya ninguna red activa.
    -Envelope   lee el QR del pago que enseña un teléfono. Con ese texto se cobra desde otra cuenta
                y sin la app: raiz-relayer redeem --envelope <archivo>.

  Si algo falla, no escribe nada. No guarda ni enseña el número de serie de los teléfonos, ni enseña
  el texto del pago, porque con él se puede buscar en la red quién lo hizo. La captura de la pantalla
  se borra del teléfono y del PC; si no se puede, dice dónde quedó. No toca la app.

.PARAMETER Out
  El archivo que escribe. No puede existir.

.PARAMETER Phones
  Con -Offline, cuántos teléfonos tiene que haber conectados.

.PARAMETER Serial
  Con -Envelope, qué teléfono, si hay más de uno conectado (adb devices).

.PARAMETER Python
  Con -Envelope, un Python con OpenCV 4.8 o posterior (pip install opencv-python-headless), que es quien
  lee el QR.

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\pocket-devices.ps1 -Offline -Out sin-red.json

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File scripts\pocket-devices.ps1 -Envelope -Out sobre.txt
#>
[CmdletBinding()]
param(
  [Parameter(Mandatory = $true, ParameterSetName = "Offline")][switch]$Offline,
  [Parameter(Mandatory = $true, ParameterSetName = "Envelope")][switch]$Envelope,
  [Parameter(Mandatory = $true)][string]$Out,
  [Parameter(ParameterSetName = "Offline")][int]$Phones = 2,
  [Parameter(ParameterSetName = "Envelope")][string]$Serial = "",
  [Parameter(ParameterSetName = "Envelope")][string]$Python = "python",
  [string]$Adb = ""
)

Set-StrictMode -Version 2.0
$ErrorActionPreference = "Stop"
# En PowerShell 7 un programa que sale con error puede detener el script: aquí se mira siempre el código.
$PSNativeCommandUseErrorActionPreference = $false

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

# Lo que adb escribe por el canal de errores no se enseña: cuando pierde un teléfono, ahí pone su número de serie.
function Invoke-AdbQuietly([string[]]$Arguments) {
  # Con "Stop", en PowerShell 5.1 una sola línea por ese canal detiene el script. Aquí se mira el código de salida.
  $ErrorActionPreference = "Continue"
  & $script:adbPath @Arguments 2>$null
}

# Los teléfonos conectados. Cada uno es una línea "serie<tabulador>estado"; las demás son avisos de adb.
function Get-Phones {
  $rows = @(Invoke-AdbQuietly @("devices") | Where-Object { "$_" -match "^\S+\t\S" })
  foreach ($row in $rows) {
    $serie, $state = "$row".Split("`t")
    if ($state.Trim() -eq "unauthorized") { throw "un teléfono no ha aceptado este equipo: desbloquéalo y acepta la depuración USB" }
    if ($state.Trim() -ne "device") { throw "un teléfono está en estado '$($state.Trim())': reconéctalo" }
    $serie
  }
}

# Corre adb contra un teléfono y devuelve lo que escribe, línea a línea.
function Invoke-Adb([string]$Phone, [string[]]$Arguments) {
  $lines = @(Invoke-AdbQuietly (@("-s", $Phone) + $Arguments))
  if ($LASTEXITCODE -ne 0) { throw "adb $($Arguments -join ' ') salió con $LASTEXITCODE" }
  $lines | ForEach-Object { "$_".TrimEnd() }
}

function Get-Prop([string]$Phone, [string]$Name) {
  $value = "$(Invoke-Adb $Phone @("shell", "getprop", $Name))".Trim()
  if (-not $value) { throw "un teléfono no dice $Name" }
  return $value
}

function Get-OfflinePhone([string]$Phone) {
  $manufacturer = Get-Prop $Phone "ro.product.manufacturer"
  $model = Get-Prop $Phone "ro.product.model"
  if ("$(Invoke-Adb $Phone @("shell", "settings", "get", "global", "airplane_mode_on"))".Trim() -ne "1") { throw "$model no está en modo avión" }
  # Android recuerda si alguien enciende el wifi en modo avión, y tarda unos segundos en conectarse: mientras, no hay red activa.
  if ("$(Invoke-Adb $Phone @("shell", "settings", "get", "global", "wifi_on"))".Trim() -in "1", "2") { throw "$model tiene el wifi encendido: apágalo" }
  $network = @(Invoke-Adb $Phone @("shell", "dumpsys", "connectivity") | Where-Object { $_ -match "^\s*Active default network: " })
  if ($network.Count -ne 1) { throw "$model no dice si tiene red" }
  if ($network[0].Trim() -ne "Active default network: none") { throw "$model está en modo avión y tiene una red activa" }
  return [ordered]@{
    manufacturer  = $manufacturer
    model         = $model
    android       = Get-Prop $Phone "ro.build.version.release"
    airplaneMode  = $true
    wifi          = $false
    activeNetwork = $null
  }
}

function Read-Envelope([string]$Phone) {
  $remote = "/sdcard/raiz-qr-$(Get-Date -Format yyyyMMddHHmmss).png"
  $local = Join-Path ([System.IO.Path]::GetTempPath()) "raiz-qr-$([guid]::NewGuid().ToString('N')).png"
  $deleted = $false
  try {
    $null = Invoke-Adb $Phone @("shell", "screencap", "-p", $remote)
    $null = Invoke-Adb $Phone @("pull", $remote, $local)
    $text = "$(& $Python (Join-Path $PSScriptRoot "read_qr.py") $local)".Trim()
    if ($LASTEXITCODE -ne 0) { throw "no se pudo leer ningún QR en la pantalla" }
  } finally {
    $null = Invoke-AdbQuietly @("-s", $Phone, "shell", "rm", "-f", $remote)
    $deleted = $LASTEXITCODE -eq 0
    if (-not $deleted) { Write-Host "La captura puede seguir en el teléfono, en ${remote}: bórrala" }
    if (Test-Path -LiteralPath $local) { Remove-Item -LiteralPath $local }
  }
  if (-not $deleted) { throw "no se pudo borrar la captura del teléfono" }
  # Los 324 bytes del contenedor, en base64url (docs/protocol/pocket-envelope-v1.md).
  if ($text -cnotmatch "^raiz:sobre:2:[A-Za-z0-9_-]{432}$") { throw "el QR de la pantalla no es el de un pago sin señal" }
  return $text
}

try {
  $target = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Out)
  if (Test-Path -LiteralPath $target) { throw "$Out ya existe: no se sobrescribe" }
  if (-not (Test-Path -LiteralPath (Split-Path -Parent $target))) { throw "no existe la carpeta de $Out" }
  $script:adbPath = Find-Adb
  $connected = @(Get-Phones)

  if ($Offline) {
    if ($connected.Count -ne $Phones) { throw "teléfonos conectados: $($connected.Count). Tienen que ser $Phones" }
    $checked = @($connected | ForEach-Object { Get-OfflinePhone $_ })
    $evidence = [ordered]@{
      schema    = "raiz-offline-check/1"
      checkedAt = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ")
      phones    = $checked
    }
    # Con LF: ConvertTo-Json escribe los saltos de Windows.
    $text = ((ConvertTo-Json $evidence -Depth 4) -replace "`r`n", "`n") + "`n"
    $done = "Sin red: $(($checked | ForEach-Object { $_.model }) -join ' y ')"
  } else {
    if ($Serial) { $connected = @($connected | Where-Object { $_ -eq $Serial }) }
    if ($connected.Count -eq 0) { throw "no hay ningún teléfono: conéctalo por USB con la depuración activada" }
    if ($connected.Count -gt 1) { throw "hay $($connected.Count) teléfonos conectados: elige uno con -Serial" }
    $text = Read-Envelope $connected[0]
    $done = "Pago leído de la pantalla de $(Get-Prop $connected[0] "ro.product.model")"
  }
  # Sin BOM: Set-Content de PowerShell 5.1 no sabe hacerlo.
  [System.IO.File]::WriteAllText($target, $text, (New-Object System.Text.UTF8Encoding($false)))
  Write-Host "$done. Queda en $Out"
  exit 0
} catch {
  Write-Host "ERROR: $($_.Exception.Message)"
  exit 1
}
