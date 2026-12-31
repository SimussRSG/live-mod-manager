param(
    [switch]$DeployTestMods
)

$ErrorActionPreference = "Stop"

$modRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$workspaceRoot = Split-Path -Parent $modRoot
$desktopJar = Join-Path $workspaceRoot "playground\game\jre\desktop.jar"
$sandboxModsDir = Join-Path $workspaceRoot "playground\data\AppData\Mindustry\mods"

if (-not (Test-Path $desktopJar)) {
    throw "Mindustry desktop.jar not found at $desktopJar. Extract playground first."
}

$buildDir = Join-Path $modRoot "build"
$mainClasses = Join-Path $buildDir "classes\main"
$testClasses = Join-Path $buildDir "classes\test"
$testModsOut = Join-Path $buildDir "test-mods"

if (Test-Path $buildDir) {
    Remove-Item -Recurse -Force $buildDir
}
New-Item -ItemType Directory -Force -Path $mainClasses, $testClasses, $testModsOut, $sandboxModsDir | Out-Null

# 1. Compile HotWire main mod sources (--release 25 matches Mindustry v160.9 bundled JRE 25.0.1)
Write-Host "[Build] Compiling HotWire mod..." -ForegroundColor Cyan
$mainSources = Get-ChildItem -Path (Join-Path $modRoot "src\main\java") -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
& javac --release 25 -encoding UTF-8 -cp $desktopJar -d $mainClasses $mainSources
if ($LASTEXITCODE -ne 0) { throw "javac failed for HotWire main sources" }

Copy-Item -Path (Join-Path $modRoot "mod.hjson") -Destination (Join-Path $mainClasses "mod.hjson")
$iconSrc = Join-Path $modRoot "icon.png"
if (Test-Path $iconSrc) {
    Copy-Item -Path $iconSrc -Destination (Join-Path $mainClasses "icon.png") -Force
}
$bundlesSrc = Join-Path $modRoot "bundles"
if (Test-Path $bundlesSrc) {
    Copy-Item -Path $bundlesSrc -Destination (Join-Path $mainClasses "bundles") -Recurse -Force
}
$hotwireJar = Join-Path $buildDir "hotwire-mindustry.jar"
& jar cf $hotwireJar -C $mainClasses .
if ($LASTEXITCODE -ne 0) { throw "jar packaging failed for hotwire-mindustry.jar" }

# 2. Build sample Java test mods (when present locally)
foreach ($sample in @("dummy-java-mod", "crash-test-mod")) {
    $sampleDir = Join-Path $modRoot "test-mods\$sample"
    if (-not (Test-Path $sampleDir)) { continue }
    Write-Host "[Build] Compiling test mod: $sample..." -ForegroundColor Cyan
    $sampleClasses = Join-Path $buildDir "classes\$sample"
    New-Item -ItemType Directory -Force -Path $sampleClasses | Out-Null
    $srcs = Get-ChildItem -Path (Join-Path $sampleDir "src") -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
    & javac --release 25 -encoding UTF-8 -cp $desktopJar -d $sampleClasses $srcs
    if ($LASTEXITCODE -ne 0) { throw "javac failed for $sample" }
    Copy-Item -Path (Join-Path $sampleDir "mod.hjson") -Destination (Join-Path $sampleClasses "mod.hjson")
    $outJar = Join-Path $testModsOut "$sample.jar"
    & jar cf $outJar -C $sampleClasses .
    if ($LASTEXITCODE -ne 0) { throw "jar packaging failed for $sample" }
}

# 3. Package sample HJSON content test mod as .zip (when present locally)
$contentModDir = Join-Path $modRoot "test-mods\dummy-content-mod"
if (Test-Path $contentModDir) {
    Write-Host "[Build] Packaging test mod: dummy-content-mod..." -ForegroundColor Cyan
    $contentModZip = Join-Path $testModsOut "dummy-content-mod.zip"
    & jar cfM $contentModZip -C $contentModDir .
    if ($LASTEXITCODE -ne 0) { throw "jar packaging failed for dummy-content-mod.zip" }
}

# 4. Compile JVM integration test harness (when present locally)
$testSrcRoot = Join-Path $modRoot "src\test\java"
if (Test-Path $testSrcRoot) {
    Write-Host "[Build] Compiling HotWire integration tests..." -ForegroundColor Cyan
    $testSources = Get-ChildItem -Path $testSrcRoot -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
    & javac --release 25 -encoding UTF-8 -cp "$desktopJar;$hotwireJar" -d $testClasses $testSources
    if ($LASTEXITCODE -ne 0) { throw "javac failed for integration tests" }
}

# 5. Deploy HotWire JAR to isolated playground mods directory
$deployedJar = Join-Path $sandboxModsDir "hotwire-mindustry.jar"
Copy-Item -Path $hotwireJar -Destination $deployedJar -Force
Write-Host "[Deploy] Installed: $deployedJar" -ForegroundColor Green

if ($DeployTestMods) {
    Copy-Item -Path (Join-Path $testModsOut "dummy-java-mod.jar") -Destination (Join-Path $sandboxModsDir "dummy-java-mod.jar") -Force
    Copy-Item -Path (Join-Path $testModsOut "dummy-content-mod.zip") -Destination (Join-Path $sandboxModsDir "dummy-content-mod.zip") -Force
    Write-Host "[Deploy] Also installed sample test mods into playground mods/." -ForegroundColor Yellow
}

Write-Host "[Build] All artifacts built cleanly." -ForegroundColor Green
