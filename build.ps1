param(
    [switch]$Deploy
)

$srcDir = $PSScriptRoot
$outDir = Join-Path $srcDir "build"
$distDir = Join-Path $srcDir "dist"
$distJar = Join-Path $distDir "RedGG.jar"
$velocityJar = "E:\red-network\red-velocity\velocity.jar"
$paperLibsDir = "E:\red-network\red-lobby-01\libraries"
$targets = @(
    "E:\red-network\red-velocity\plugins\RedGG.jar",
    "E:\red-network\red-lobby-01\plugins\RedGG.jar",
    "E:\red-network\red-lobby-02\plugins\RedGG.jar"
)

if (Test-Path $outDir) { Remove-Item $outDir -Recurse -Force }
New-Item -ItemType Directory -Path $outDir | Out-Null
if (-not (Test-Path $distDir)) { New-Item -ItemType Directory -Path $distDir | Out-Null }

$allJava = Get-ChildItem -Path (Join-Path $srcDir "java") -Recurse -Filter "*.java"
$paperJava = @($allJava | Where-Object { $_.FullName -match '\\paper\\' } | ForEach-Object { $_.FullName })
$velocityJava = @($allJava | Where-Object { $_.FullName -notmatch '\\paper\\' } | ForEach-Object { $_.FullName })

javac --release 21 -encoding UTF-8 -cp $velocityJar -d $outDir @velocityJava
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$paperClasspath = ($outDir) + ";" + ((Get-ChildItem -Path $paperLibsDir -Recurse -Filter "*.jar" | ForEach-Object { $_.FullName }) -join ";")
javac --release 21 -encoding UTF-8 -cp $paperClasspath -d $outDir @paperJava
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Copy-Item (Join-Path $srcDir "resources\velocity-plugin.json") (Join-Path $outDir "velocity-plugin.json") -Force
Copy-Item (Join-Path $srcDir "resources\plugin.yml") (Join-Path $outDir "plugin.yml") -Force

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

if (Test-Path $distJar) { Remove-Item $distJar -Force }

$zip = [System.IO.Compression.ZipFile]::Open($distJar, [System.IO.Compression.ZipArchiveMode]::Create)
try {
    $baseLen = $outDir.Length + 1
    Get-ChildItem -Path $outDir -Recurse -File | ForEach-Object {
        $entryName = $_.FullName.Substring($baseLen).Replace('\', '/')
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $_.FullName, $entryName) | Out-Null
    }
} finally {
    $zip.Dispose()
}

Write-Host "RedGG universal compilado com sucesso em: $distJar"

if ($Deploy) {
    foreach ($t in $targets) {
        Copy-Item $distJar $t -Force
        Write-Host " - Instalado em: $t"
    }
}
