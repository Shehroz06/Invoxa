# Build helper for the Agentic Document Extraction project (Windows PowerShell 5.1+).
#   .\dev.ps1 gen       generate the ANTLR lexer/parser/visitor from grammar\DocPolicy.g4
#   .\dev.ps1 build     gen + compile main code into build\classes
#   .\dev.ps1 test      build + compile tests + run all JUnit tests with assertions on (-ea)
#   .\dev.ps1 samples   build the demo PDFs from samples\source into samples\inbox
#   .\dev.ps1 run  [args]   run the agents (default: samples\inbox, policies\, 4 workers)
#   .\dev.ps1 serve [args]  start the live server: REST upload, folder watch, scheduler, Gmail/Drive, alerts
#   .\dev.ps1 check [files] parse policy files and print diagnostics + AST
#   .\dev.ps1 google-auth   one-time Google sign-in for Gmail / Drive / email alerts (see docs\google.md)
#   .\dev.ps1 google-check  test the Google connection and show what the triggers would see
#   .\dev.ps1 db-migrate    create/upgrade the PostgreSQL tables (docs\database.md)
#   .\dev.ps1 contracts [--today YYYY-MM-DD]  check stored contracts for expiry warnings
#   .\dev.ps1 clean
# Uses the JDK in tools\jdk-* if present, otherwise java/javac from PATH (JDK 21+).
param([Parameter(Position = 0)][string]$Task = 'help',
      [Parameter(Position = 1, ValueFromRemainingArguments = $true)][string[]]$Rest = @())

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$jdk = Get-ChildItem (Join-Path $root 'tools') -Directory -Filter 'jdk-*' -ErrorAction SilentlyContinue | Select-Object -First 1
$java = if ($jdk) { Join-Path $jdk.FullName 'bin\java.exe' } else { 'java' }
$javac = if ($jdk) { Join-Path $jdk.FullName 'bin\javac.exe' } else { 'javac' }
$lib = Join-Path $root 'lib'
$antlr = Join-Path $lib 'antlr4-4.13.2-complete.jar'
$runtimeJars = @('antlr4-4.13.2-complete.jar', 'pdfbox-3.0.3.jar', 'pdfbox-io-3.0.3.jar', 'fontbox-3.0.3.jar', 'commons-logging-1.3.4.jar', 'postgresql-42.7.5.jar') |
    ForEach-Object { Join-Path $lib $_ }
$testJars = @('junit-4.13.2.jar', 'hamcrest-core-1.3.jar') | ForEach-Object { Join-Path $lib $_ }
$build = Join-Path $root 'build'
$classes = Join-Path $build 'classes'
$testClasses = Join-Path $build 'test-classes'
$genDir = Join-Path $build 'gen\docagent\dsl\gen'
$cp = ($runtimeJars -join ';')

function Invoke-Checked([string]$exe, [string[]]$arguments) {
    # Log lines on stderr (e.g. Gemini retry warnings) must not abort the build; the exit code decides.
    $ErrorActionPreference = 'Continue'
    & $exe @arguments
    if ($LASTEXITCODE -ne 0) { throw "$([IO.Path]::GetFileName($exe)) failed with exit code $LASTEXITCODE" }
}

function Invoke-Gen {
    New-Item -ItemType Directory -Force $genDir | Out-Null
    Invoke-Checked $java @('-jar', $antlr, '-Dlanguage=Java', '-visitor', '-no-listener', '-package', 'docagent.dsl.gen',
        '-Xexact-output-dir', '-o', $genDir, (Join-Path $root 'grammar\DocPolicy.g4'))
}

function Invoke-Compile([string]$outDir, [string]$classpath, [string[]]$srcDirs) {
    if (Test-Path $outDir) { Remove-Item -Recurse -Force $outDir }
    New-Item -ItemType Directory -Force $outDir | Out-Null
    $files = $srcDirs | ForEach-Object { Get-ChildItem $_ -Recurse -Filter *.java } | ForEach-Object { '"' + ($_.FullName -replace '\\', '/') + '"' }
    $argFile = Join-Path $build ("sources-" + [IO.Path]::GetFileName($outDir) + ".txt")
    [IO.File]::WriteAllLines($argFile, [string[]]$files)
    Invoke-Checked $javac @('-encoding', 'UTF-8', '-d', $outDir, '-cp', $classpath, "@$argFile")
}

function Invoke-Build {
    Invoke-Gen
    Invoke-Compile $classes $cp @((Join-Path $root 'src\main\java'), (Join-Path $build 'gen'))
}

function Invoke-Test {
    Invoke-Build
    $tcp = (@($classes) + $runtimeJars + $testJars) -join ';'
    Invoke-Compile $testClasses $tcp @((Join-Path $root 'src\test\java'))
    $testRoot = Join-Path $root 'src\test\java'
    $names = Get-ChildItem $testRoot -Recurse -Filter '*Test.java' | Sort-Object FullName | ForEach-Object {
        $_.FullName.Substring($testRoot.Length + 1).Replace('.java', '').Replace('\', '.')
    }
    $runCp = (@($testClasses) + $tcp) -join ';'
    Push-Location $root   # tests read policies\ and samples\ relative to the project root
    try { Invoke-Checked $java (@('-ea', '-cp', $runCp, 'org.junit.runner.JUnitCore') + $names) }
    finally { Pop-Location }
}

function Invoke-App([string[]]$appArgs) {
    if (-not (Test-Path (Join-Path $classes 'docagent\Main.class'))) { Invoke-Build }
    $runCp = (@($classes) + $runtimeJars) -join ';'
    Push-Location $root
    try { & $java -ea -cp $runCp docagent.Main @appArgs; $script:code = $LASTEXITCODE }
    finally { Pop-Location }
}

switch ($Task) {
    'gen'     { Invoke-Gen; "generated parser in $genDir" }
    'build'   { Invoke-Build; "compiled into $classes" }
    'test'    { Invoke-Test }
    'samples' { Invoke-App (@('samples') + $Rest) }
    'run'     { Invoke-App (@('run') + $Rest) }
    'serve'   { Invoke-App (@('serve') + $Rest) }
    'google-auth'  { Invoke-App (@('google-auth') + $Rest) }
    'google-check' { Invoke-App (@('google-check') + $Rest) }
    'db-migrate'   { Invoke-App (@('db-migrate') + $Rest) }
    'contracts'    { Invoke-App (@('contracts') + $Rest) }
    'check'   { if ($Rest.Count -eq 0) { $Rest = @('policies\invoice.policy', 'policies\contract.policy') }; Invoke-App (@('check') + $Rest) }
    'clean'   { if (Test-Path $build) { Remove-Item -Recurse -Force $build }; 'cleaned' }
    default   { Get-Content $PSCommandPath -TotalCount 14 | Select-Object -Skip 1 }
}
if ($script:code) { exit $script:code }
